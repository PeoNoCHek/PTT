// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.paddle.ocr.engine

import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.paddle.ocr.EngineConfig
import com.paddle.ocr.PaddleOCRConfig
import com.paddle.ocr.model.ModelConfig
import com.paddle.ocr.model.OCRError
import com.paddle.ocr.model.OCRResult
import com.paddle.ocr.postprocess.BoxSorter
import com.paddle.ocr.postprocess.ColumnReadingOrder
import com.paddle.ocr.postprocess.QuadTextCrop
import com.paddle.ocr.util.BitmapUtils
import org.opencv.core.Mat

class OCREngine(
    context: Context,
    private val config: PaddleOCRConfig,
    engineConfig: EngineConfig,
    detModelAsset: String = "models/det/inference.onnx",
    recModelAsset: String = "models/rec/inference.onnx",
    recConfigAsset: String = "models/rec/inference.yml",
) {
    private val ortManager = ORTSessionManager(context, engineConfig)
    private val detectionEngine: DetectionEngine

    private companion object {
        const val TAG = "OCREngine"

        /**
         * На учебнике с плотным текстом отношение было 0.53–1.18,
         * на задачнике с формулами — 1.15–4.43. Порог 1.5 не отправил
         * в Paddle ни одной страницы учебника.
         */
        const val HYBRID_RATIO_THRESHOLD = 1.5f
    }
    private val suryaDetector: SuryaDetector?
    private val recognitionEngine: RecognitionEngine
    val coldLoadTimeMs: Long get() = ortManager.coldLoadTimeMs

    init {
        val configured = try {
            ortManager.loadModels(detModelAsset, recModelAsset)
            ModelConfig.parse(context, recConfigAsset)
        } catch (t: Throwable) {
            ortManager.release()
            throw t
        }
        detectionEngine = DetectionEngine(ortManager, config)
        suryaDetector = if (config.detector.loadsSurya()) {
            try {
                SuryaDetector(
                    context,
                    OrtSession.SessionOptions().apply {
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        setIntraOpNumThreads(engineConfig.numThreads)
                    },
                )
            } catch (t: Throwable) {
                ortManager.release()
                throw t
            }
        } else {
            null
        }
        recognitionEngine = RecognitionEngine(ortManager, configured.characterList)
    }


    fun run(bitmap: Bitmap): OCREngineResult {
        val srcMat = BitmapUtils.bitmapToBGRMat(bitmap)
        return runWithOwnedMat(srcMat)
    }

    fun run(imageBytes: ByteArray): OCREngineResult {
        val srcMat = BitmapUtils.imdecodeBGR(imageBytes)
        if (srcMat.empty()) {
            srcMat.release()
            throw OCRError.InvalidImage()
        }
        return runWithOwnedMat(srcMat)
    }

    /**
     * Surya возвращает только боксы — остальные поля отчёта — из его таймингов,
     * а `inputShape` пуст: у Surya переменное число полос.
     */
    private fun detectBoxes(srcMat: Mat): DetectionEngine.DetectionResult {
        val detector = suryaDetector ?: return detectionEngine.detect(srcMat)

        if (config.detector == PaddleOCRConfig.Detector.HYBRID) {
            return detectHybrid(srcMat, detector)
        }

        val started = System.currentTimeMillis()
        val result = detector.detect(srcMat)
        if (result.boxes.isNotEmpty()) {
            return DetectionEngine.DetectionResult(
                boxes = result.boxes,
                preprocessMs = result.preprocessMs,
                inferenceMs = result.inferenceMs,
                postprocessMs = result.postprocessMs,
                timeMs = System.currentTimeMillis() - started,
                inputShape = emptyList<Int>(),
            )
        }

        // Surya не нашёл ни одного региона: на декоративных надписях
        // и мелких кадрах его карта тепла бывает пустой, хотя текст
        // на изображении есть (мем с субтитрами: устройство 0 боксов,
        // ПК-порт 1). Без fallback страница уходит в «текст не найден».
        val fallback = detectionEngine.detect(srcMat)
        return DetectionEngine.DetectionResult(
            boxes = fallback.boxes,
            preprocessMs = result.preprocessMs + fallback.preprocessMs,
            inferenceMs = result.inferenceMs + fallback.inferenceMs,
            postprocessMs = result.postprocessMs + fallback.postprocessMs,
            timeMs = System.currentTimeMillis() - started,
            inputShape = fallback.inputShape,
        )
    }

    /**
     * Признак — во сколько раз Paddle нарезал больше регионов, чем Surya:
     * Paddle работает по пиксельной карте и находит каждый символ формулы
     * отдельно, Surya ищет блоки текста.
     *
     * <p>Замерено на 55 страницах: учебник — отношение 0.53–1.18 (медиана 0.95),
     * задачник с формулами — 1.15–4.43 (медиана 2.72). Порог
     * [HYBRID_RATIO_THRESHOLD] = 1.5 на учебнике не отправил в Paddle ни одной
     * страницы, на задачнике оставил Surya только там, где он не хуже.
     */
    private fun detectHybrid(
        srcMat: Mat,
        surya: SuryaDetector,
    ): DetectionEngine.DetectionResult {
        val started = System.currentTimeMillis()
        val suryaResult = surya.detect(srcMat)
        val suryaMs = System.currentTimeMillis() - started

        val paddleResult = detectionEngine.detect(srcMat)
        // Пустая карта Surya: отношение не считается, берём Paddle
        // (иначе hybrid вернул бы ноль регионов при живом тексте).
        if (suryaResult.boxes.isEmpty()) {
            return paddleResult
        }
        val ratio = paddleResult.boxes.size.toFloat() /
            suryaResult.boxes.size.coerceAtLeast(1)

        val useSurya = ratio <= HYBRID_RATIO_THRESHOLD
        if (useSurya) {
            return DetectionEngine.DetectionResult(
                boxes = suryaResult.boxes,
                preprocessMs = suryaResult.preprocessMs,
                inferenceMs = suryaResult.inferenceMs,
                postprocessMs = suryaResult.postprocessMs,
                timeMs = suryaMs + paddleResult.timeMs,
                inputShape = emptyList<Int>(),
            )
        }

        Log.i(
            TAG,
            "Гибрид: Paddle ${paddleResult.boxes.size} регионов, "
                + "Surya ${suryaResult.boxes.size}, "
                + "отношение ${String.format("%.2f", ratio)} > "
                + "$HYBRID_RATIO_THRESHOLD — страница похожа "
                + "на формулы, берём Paddle",
        )
        return paddleResult
    }

    private fun runWithOwnedMat(srcMat: org.opencv.core.Mat): OCREngineResult {
        return try {
            run(srcMat)
        } finally {
            srcMat.release()
        }
    }

    private fun run(srcMat: org.opencv.core.Mat): OCREngineResult {
        val totalStart = System.currentTimeMillis()
        val detResult = detectBoxes(srcMat)
        val boxes = detResult.boxes

        if (boxes.isEmpty()) {
            val elapsed = System.currentTimeMillis() - totalStart
            return OCREngineResult(
                results = emptyList(),
                detectionTimeMs = detResult.timeMs,
                recognitionTimeMs = 0,
                totalTimeMs = elapsed,
                lineCount = 0,
                detPreprocessMs = detResult.preprocessMs,
                detInferenceMs = detResult.inferenceMs,
                detPostprocessMs = detResult.postprocessMs,
                detInputShape = detResult.inputShape,
                coldLoadTimeMs = ortManager.coldLoadTimeMs,
            )
        }

        // 2. Порядок чтения.
        val sortedBoxes = when (config.readingOrder) {
            PaddleOCRConfig.ReadingOrder.CENTRE ->
                ColumnReadingOrder.sort(boxes)
            PaddleOCRConfig.ReadingOrder.BOX_SORTER ->
                BoxSorter.sortInReadingOrder(boxes)
        }

        // 3. Crop and recognize text regions
        var totalRecPreMs = 0L
        var totalRecInfMs = 0L
        var totalRecPostMs = 0L
        var totalRecMs = 0L
        val allResults = mutableListOf<OCRResult>()
        val recInputShapes = mutableListOf<List<Int>>()
        val perLineRecMs = mutableListOf<Long>()
        val batchSize = config.recBatchSize.coerceAtLeast(1)

        var i = 0
        while (i < sortedBoxes.size) {
            val batchCrops = mutableListOf<org.opencv.core.Mat>()
            val batchBoxIndices = mutableListOf<Int>()
            var next = i
            while (next < sortedBoxes.size && batchCrops.size < batchSize) {
                val crop = QuadTextCrop.crop(srcMat, sortedBoxes[next])
                if (crop.rows() > 0 && crop.cols() > 0) {
                    batchCrops.add(crop)
                    batchBoxIndices.add(next)
                } else {
                    crop.release()
                }
                next++
            }

            try {
                if (batchCrops.isNotEmpty()) {
                    val batchResult = recognitionEngine.recognize(batchCrops)
                    totalRecPreMs += batchResult.preprocessMs
                    totalRecInfMs += batchResult.inferenceMs
                    totalRecPostMs += batchResult.postprocessMs
                    totalRecMs += batchResult.timeMs
                    recInputShapes.add(batchResult.inputShape)
                    if (batchSize == 1) {
                        perLineRecMs.add(batchResult.timeMs)
                    }

                    for (j in batchResult.texts.indices) {
                        val boxIdx = batchBoxIndices[j]
                        val (text, confidence) = batchResult.texts[j]
                        if (confidence >= config.recScoreThresh) {
                            allResults.add(
                                OCRResult(
                                    box = sortedBoxes[boxIdx],
                                    text = text,
                                    confidence = confidence,
                                )
                            )
                        }
                    }
                }
            } finally {
                batchCrops.forEach { it.release() }
            }
            i = next
        }

        val totalElapsed = System.currentTimeMillis() - totalStart
        val pipelineOverhead = totalElapsed - detResult.timeMs - totalRecMs

        return OCREngineResult(
            results = allResults,
            detectionTimeMs = detResult.timeMs,
            recognitionTimeMs = totalRecMs,
            totalTimeMs = totalElapsed,
            lineCount = allResults.size,
            detPreprocessMs = detResult.preprocessMs,
            detInferenceMs = detResult.inferenceMs,
            detPostprocessMs = detResult.postprocessMs,
            recPreprocessMs = totalRecPreMs,
            recInferenceMs = totalRecInfMs,
            recPostprocessMs = totalRecPostMs,
            pipelineOverheadMs = pipelineOverhead,
            coldLoadTimeMs = ortManager.coldLoadTimeMs,
            detInputShape = detResult.inputShape,
            recInputShapes = recInputShapes,
            perLineRecMs = perLineRecMs,
        )
    }

    fun release() {
        suryaDetector?.release()
        ortManager.release()
    }
}
