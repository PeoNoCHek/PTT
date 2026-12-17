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

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.PointF
import android.util.Log
import com.paddle.ocr.model.OCRBox
import com.paddle.ocr.model.OCRError
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Детектор текстовых областей Surya 2 (`line_det_2.20`, EfficientViT).
 * Замена DBNet-детектора из [DetectionEngine]: замерено на 45 страницах книги
 * CER по странице 10.74 % против 26.15 % у Paddle-детектора при одинаковом
 * распознавателе; выигрыш за счёт того, что Surya находит в 2 раза больше
 * строк на плотной вёрстке.
 *
 * <p>Пайплайн повторяет `surya.detection`: страница выше [CHUNK_HEIGHT]
 * режется на полосы по [MODEL_SIZE] (последняя дополняется белым); каждая
 * полоса дважды масштабируется до [MODEL_SIZE] (`thumbnail`, затем `resize` —
 * двойной проход снят с оригинала как необходимый по точности); ONNX отдаёт
 * карты [TEXT_OUTPUT_CHANNEL] и линии; карты склеиваются по вертикали;
 * [boxesFromHeatmap] переводит карту в прямоугольники.
 *
 * <p>Проверено на ПК: боксы совпадают с эталонными на 100 % (IoU > 0.5).
 */
class SuryaDetector(
    context: Context,
    private val sessionOptions: OrtSession.SessionOptions,
    assetPath: String = DEFAULT_ASSET,
) {
    private val environment: OrtEnvironment
    private val session: OrtSession
    private val inputName: String
    private val outputName: String

    init {
        environment = OrtEnvironment.getEnvironment()
        val modelFile = materializeModel(context, assetPath)
        try {
            session = environment.createSession(modelFile.absolutePath, sessionOptions)
        } catch (t: Throwable) {
            throw OCRError.ModelLoadFailed("surya-detection", t)
        }
        val input = session.inputNames.firstOrNull()
            ?: throw OCRError.ModelLoadFailed(
                "surya-detection",
                IllegalStateException("Модель без входов"),
            )
        val output = session.outputNames.firstOrNull()
            ?: throw OCRError.ModelLoadFailed(
                "surya-detection",
                IllegalStateException("Модель без выходов"),
            )
        inputName = input
        outputName = output
    }

    /** Результат детекции вместе с разбивкой времени по этапам. */
    data class Result(
        val boxes: List<OCRBox>,
        val preprocessMs: Long,
        val inferenceMs: Long,
        val postprocessMs: Long,
        val chunks: Int,
    )

    /**
     * @param srcMat изображение в BGR — как его отдаёт [BitmapUtils]
     */
    fun detect(srcMat: Mat): Result {
        val preprocessStart = System.currentTimeMillis()
        val strips = splitIntoStrips(srcMat)
        val tensors = mutableListOf<Preprocessed>()
        try {
            for ((strip, _) in strips) {
                try {
                    tensors.add(prepareTensor(strip))
                } finally {
                    strip.release()
                }
            }
        } catch (t: Throwable) {
            tensors.forEach { it.close() }
            throw t
        }
        val stripHeights = strips.map { it.second }
        val preprocessMs = System.currentTimeMillis() - preprocessStart

        val inferenceStart = System.currentTimeMillis()
        val heatmap = try {
            runModel(tensors, stripHeights)
        } finally {
            tensors.forEach { it.close() }
        }
        val inferenceMs = System.currentTimeMillis() - inferenceStart

        // Размер карты фиксируем до постобработки: boxesFromHeatmap
        // освобождает Mat, после него cols()/rows() всегда 0.
        val mapDims = "${heatmap.cols()}x${heatmap.rows()}"
        val postprocessStart = System.currentTimeMillis()
        val boxes = boxesFromHeatmap(heatmap, srcMat.cols(), srcMat.rows())
        val postprocessMs = System.currentTimeMillis() - postprocessStart

        Log.i(
            TAG,
            "Surya: ${srcMat.cols()}x${srcMat.rows()}, "
                + "полос ${strips.size} ${stripHeights}, "
                + "карта $mapDims, "
                + "боксов ${boxes.size}",
        )
        heatmap.release()

        return Result(
            boxes = boxes,
            preprocessMs = preprocessMs,
            inferenceMs = inferenceMs,
            postprocessMs = postprocessMs,
            chunks = strips.size,
        )
    }

    /** Повторный вызов безопасен. */
    fun release() {
        try {
            session.close()
        } catch (_: Throwable) {
            // Сессия уже закрыта — освобождать нечего.
        }
    }

    // ------------------------------------------------------------------
    // 1. Нарезка на полосы
    // ------------------------------------------------------------------
    /**
     * @return пары «полоса — её реальная высота»; высота нужна при склейке
     *         карт: модель всегда возвращает [MODEL_SIZE] строк,
     *         а последняя полоса короче
     */
    private fun splitIntoStrips(srcMat: Mat): List<Pair<Mat, Int>> {
        val height = srcMat.rows()
        val width = srcMat.cols()

        if (height <= CHUNK_HEIGHT) {
            return listOf(srcMat.clone() to height)
        }

        val strips = mutableListOf<Pair<Mat, Int>>()
        val count = ceil(height.toDouble() / MODEL_SIZE).toInt()
        for (index in 0 until count) {
            val top = index * MODEL_SIZE
            val bottom = min((index + 1) * MODEL_SIZE, height)
            val strip = srcMat.submat(top, bottom, 0, width).clone()
            val stripHeight = bottom - top

            if (stripHeight < MODEL_SIZE) {
                // Последняя полоса короче — дополняем белым снизу.
                val padded = Mat(MODEL_SIZE, width, CvType.CV_8UC3, Scalar.all(255.0))
                val roi = padded.submat(0, stripHeight, 0, width)
                strip.copyTo(roi)
                roi.release()
                strip.release()
                strips.add(padded to stripHeight)
            } else {
                strips.add(strip to stripHeight)
            }
        }
        return strips
    }

    // ------------------------------------------------------------------
    // 2. Подготовка входа
    // ------------------------------------------------------------------
    private fun prepareTensor(stripBgr: Mat): Preprocessed {
        // Двойной ресайз: thumbnail сохраняет пропорции, затем resize
        // растягивает до квадрата. Порядок и интерполяция — как в
        // surya.detection.prepare_image.
        val thumbnail = Mat()
        val smaller = min(stripBgr.cols(), stripBgr.rows())
        if (smaller > MODEL_SIZE) {
            val scale = MODEL_SIZE.toDouble() / smaller
            val thumbWidth = max(1, Math.round(stripBgr.cols() * scale).toInt())
            val thumbHeight = max(1, Math.round(stripBgr.rows() * scale).toInt())
            Imgproc.resize(
                stripBgr,
                thumbnail,
                Size(thumbWidth.toDouble(), thumbHeight.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_AREA,
            )
        } else {
            stripBgr.copyTo(thumbnail)
        }

        val squared = Mat()
        Imgproc.resize(
            thumbnail,
            squared,
            Size(MODEL_SIZE.toDouble(), MODEL_SIZE.toDouble()),
            0.0,
            0.0,
            Imgproc.INTER_AREA,
        )
        thumbnail.release()

        val rgb = Mat()
        Imgproc.cvtColor(squared, rgb, Imgproc.COLOR_BGR2RGB)
        squared.release()

        val floatMat = Mat()
        rgb.convertTo(floatMat, CvType.CV_32FC3, 1.0 / 255.0)
        rgb.release()

        // ImageNet-нормализация по каналам.
        val channels = mutableListOf<Mat>()
        Core.split(floatMat, channels)
        floatMat.release()
        for (index in 0..2) {
            Core.subtract(
                channels[index],
                Scalar.all(MEAN[index].toDouble()),
                channels[index],
            )
            Core.divide(
                channels[index],
                Scalar.all(STD[index].toDouble()),
                channels[index],
            )
        }

        val channelSize = MODEL_SIZE * MODEL_SIZE
        val data = FloatArray(3 * channelSize)
        for (index in 0..2) {
            val buffer = FloatArray(channelSize)
            channels[index].get(0, 0, buffer)
            System.arraycopy(buffer, 0, data, index * channelSize, channelSize)
            channels[index].release()
        }

        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(data),
            longArrayOf(1, 3, MODEL_SIZE.toLong(), MODEL_SIZE.toLong()),
        )
        return Preprocessed(tensor)
    }

    private class Preprocessed(val tensor: OnnxTensor) : AutoCloseable {
        override fun close() {
            tensor.close()
        }
    }

    // ------------------------------------------------------------------
    // 3. Инференс и склейка карт
    // ------------------------------------------------------------------
    /**
     * @param tensors подготовленные входы
     * @param stripHeights реальная высота каждой полосы в пикселях
     *        исходной страницы; последняя может быть меньше [MODEL_SIZE]
     */
    private fun runModel(
        tensors: List<Preprocessed>,
        stripHeights: List<Int>,
    ): Mat {
        val pieces = mutableListOf<Mat>()
        try {
            for (index in tensors.indices) {
                val output = session.run(mapOf(inputName to tensors[index].tensor))
                val heatmap = try {
                    toHeatmap(output[0].value)
                } finally {
                    output.close()
                }

                // Карту НЕ обрезаем до реальной высоты полосы: белое
                // дополнение должно участвовать в dynamicThresholds
                // (как в ПК-порте). Без него среднее top-10% выше,
                // пороги остаются 0.6/0.35 и слабые строки (скриншоты
                // чатов, субтитры) не проходят — устройство давало
                // 0–3 бокса там, где ПК-порт даёт 6. Ложных строк
                // дополнение не даёт: на белом карта тепла низкая.
                // Масштаб боксов считается по полной высоте карты.
                pieces.add(heatmap)
            }

            if (pieces.isEmpty()) {
                return Mat()
            }
            if (pieces.size == 1) {
                return pieces.removeAt(0)
            }

            val merged = Mat()
            Core.vconcat(pieces, merged)
            return merged
        } finally {
            pieces.forEach { it.release() }
        }
    }

    private fun toHeatmap(value: Any?): Mat {
        // Ожидаемый выход: [1, 2, H, W] во float.
        val tensor = value as? Array<*>
            ?: throw OCRError.InferenceFailed(
                "surya-detection",
                IllegalStateException("Неожиданный тип выхода Surya"),
            )
        val batch = tensor[0] as? Array<*>
            ?: throw OCRError.InferenceFailed(
                "surya-detection",
                IllegalStateException("Нет размерности батча"),
            )
        val channels = batch[TEXT_OUTPUT_CHANNEL] as? Array<*>
            ?: throw OCRError.InferenceFailed(
                "surya-detection",
                IllegalStateException("Нет канала текста"),
            )

        val rows = channels.size
        val cols = (channels[0] as? FloatArray)?.size
            ?: throw OCRError.InferenceFailed(
                "surya-detection",
                IllegalStateException("Пустая карта текста"),
            )

        val flat = FloatArray(rows * cols)
        for (row in 0 until rows) {
            val line = channels[row] as? FloatArray ?: continue
            System.arraycopy(line, 0, flat, row * cols, min(line.size, cols))
        }

        val small = Mat(rows, cols, CvType.CV_32FC1)
        small.put(0, 0, flat)

        val resized = Mat()
        Imgproc.resize(
            small,
            resized,
            Size(MODEL_SIZE.toDouble(), MODEL_SIZE.toDouble()),
            0.0,
            0.0,
            Imgproc.INTER_LINEAR,
        )
        small.release()
        return resized
    }

    // ------------------------------------------------------------------
    // 4. Карта вероятностей -> прямоугольники
    // ------------------------------------------------------------------
    private fun boxesFromHeatmap(
        heatmap: Mat,
        originalWidth: Int,
        originalHeight: Int,
    ): List<OCRBox> {
        val mapHeight = heatmap.rows()
        val mapWidth = heatmap.cols()
        if (mapHeight == 0 || mapWidth == 0) {
            return emptyList()
        }

        val thresholds = dynamicThresholds(heatmap, TEXT_THRESHOLD, BLANK_THRESHOLD)

        // connectedComponentsWithStats требует CV_8U. Карта Surya —
        // CV_32F, и на OpenCV 4.5.3 (нативный билд для Android)
        // проверка типа жёсткая: без приведения падает с
        // "iDepth == CV_8U || iDepth == CV_8S". На десктопном OpenCV
        // 4.10 та же ошибка не возникает — отсюда расхождение
        // между прогоном на ПК и на устройстве.
        val binary = Mat()
        Imgproc.threshold(
            heatmap,
            binary,
            thresholds.second.toDouble(),
            1.0,
            Imgproc.THRESH_BINARY,
        )
        val binary8u = Mat()
        binary.convertTo(binary8u, CvType.CV_8UC1)

        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        val count = try {
            Imgproc.connectedComponentsWithStats(
                binary8u,
                labels,
                stats,
                centroids,
                4,
                CvType.CV_32S,
            )
        } finally {
            centroids.release()
            binary8u.release()
        }

        val pixels = FloatArray(mapHeight * mapWidth)
        heatmap.get(0, 0, pixels)

        val result = mutableListOf<OCRBox>()
        for (label in 1 until count) {
            val area = stats.get(label, CC_STAT_AREA)[0].toInt()
            if (area < MIN_AREA) {
                continue
            }
            val box = componentToBox(
                label, stats, labels, pixels,
                mapWidth, mapHeight, mapWidth, mapHeight, thresholds.first,
            ) ?: continue

            val scaled = scaleBox(
                box,
                mapWidth.toFloat(), mapHeight.toFloat(),
                originalWidth.toFloat(), originalHeight.toFloat(),
            )
            result.add(scaled)
        }

        labels.release()
        stats.release()
        binary.release()
        heatmap.release()
        return deduplicate(result)
    }

    private fun componentToBox(
        label: Int,
        stats: Mat,
        labels: Mat,
        pixels: FloatArray,
        labelWidth: Int,
        labelHeight: Int,
        mapWidth: Int,
        mapHeight: Int,
        textThreshold: Float,
    ): FloatArray? {
        val left = stats.get(label, CC_STAT_LEFT)[0].toInt()
        val top = stats.get(label, CC_STAT_TOP)[0].toInt()
        val width = stats.get(label, CC_STAT_WIDTH)[0].toInt()
        val height = stats.get(label, CC_STAT_HEIGHT)[0].toInt()

        val iterations = sqrt(min(width, height).toDouble()).toInt()
        val buffer = 1
        val startX = max(0, left - iterations - buffer)
        val startY = max(0, top - iterations - buffer)
        val endX = min(labelWidth, left + width + iterations + buffer)
        val endY = min(labelHeight, top + height + iterations + buffer)

        var componentMax = 0f
        for (row in startY until endY) {
            val rowOffset = row * mapWidth
            for (col in startX until endX) {
                if (labels.get(row, col)[0].toInt() != label) {
                    continue
                }
                val value = pixels[rowOffset + col]
                if (value > componentMax) {
                    componentMax = value
                }
            }
        }
        if (componentMax < textThreshold) {
            return null
        }

        val kernelSize = buffer + iterations
        val regionWidth = endX - startX
        val regionHeight = endY - startY
        if (regionWidth <= 0 || regionHeight <= 0) {
            return null
        }

        val mask = Mat(regionHeight, regionWidth, CvType.CV_8UC1, Scalar.all(0.0))
        for (row in startY until endY) {
            for (col in startX until endX) {
                if (labels.get(row, col)[0].toInt() == label) {
                    mask.put(row - startY, col - startX, 255.0)
                }
            }
        }

        if (kernelSize > 1) {
            val kernel = Imgproc.getStructuringElement(
                Imgproc.MORPH_RECT,
                Size(kernelSize.toDouble(), kernelSize.toDouble()),
            )
            try {
                Imgproc.dilate(mask, mask, kernel)
            } finally {
                kernel.release()
            }
        }

        val nonZero = Mat()
        Core.findNonZero(mask, nonZero)
        mask.release()
        if (nonZero.empty()) {
            nonZero.release()
            return null
        }

        val points2f = MatOfPoint2f()
        val contour = MatOfPoint()
        nonZero.copyTo(contour)
        nonZero.release()
        contour.convertTo(points2f, CvType.CV_32F)
        contour.release()

        val rect = Imgproc.minAreaRect(points2f)
        points2f.release()

        // boxPoints возвращает четыре угла повёрнутого прямоугольника
        // в порядке [низ-лево, верх-лево, верх-право, низ-право];
        // окончательный порядок задаёт alignAndOrder.
        val cornersMat = MatOfPoint2f()
        Imgproc.boxPoints(rect, cornersMat)
        val cornersRaw = cornersMat.toArray()
        cornersMat.release()

        if (cornersRaw.size < 4) {
            return null
        }

        val corners = FloatArray(8)
        for (index in 0 until 4) {
            corners[index * 2] = cornersRaw[index].x.toFloat()
            corners[index * 2 + 1] = cornersRaw[index].y.toFloat()
        }

        // Смещение области обратно в координаты карты.
        for (index in 0 until 4) {
            corners[index * 2] += startX
            corners[index * 2 + 1] += startY
        }

        return alignAndOrder(corners)
    }

    /**
     * Длины сторон берутся по соседним углам ([0]→[1] и [1]→[2]), как
     * в оригинале Surya (`norm(box[0]-box[1])`). Диагонали брать нельзя:
     * у любого прямоугольника они равны, отношение всегда 1, и выравнивание
     * сработает на всех строках — включая наклонённые, что на съёмке с руки
     * даёт bbox, захватывающий соседние строки.
     */
    private fun alignAndOrder(corners: FloatArray): FloatArray {
        val sideA = hypot(
            (corners[0] - corners[2]).toDouble(),
            (corners[1] - corners[3]).toDouble(),
        )
        val sideB = hypot(
            (corners[2] - corners[4]).toDouble(),
            (corners[3] - corners[5]).toDouble(),
        )
        val ratio = max(sideA, sideB) / (min(sideA, sideB) + 1e-5)

        val box = if (abs(1 - ratio) <= 0.1) {
            // Почти квадрат — стороны уже выровнены, ромб не нужен.
            var left = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (index in 0 until 4) {
                val x = corners[index * 2]
                val y = corners[index * 2 + 1]
                left = min(left, x)
                right = max(right, x)
                top = min(top, y)
                bottom = max(bottom, y)
            }
            floatArrayOf(left, top, right, top, right, bottom, left, bottom)
        } else {
            corners
        }

        // По часовой стрелке от левого верхнего угла.
        var startIndex = 0
        var bestSum = Float.MAX_VALUE
        for (index in 0 until 4) {
            val sum = box[index * 2] + box[index * 2 + 1]
            if (sum < bestSum) {
                bestSum = sum
                startIndex = index
            }
        }
        val ordered = FloatArray(8)
        for (index in 0 until 4) {
            val source = (index + startIndex) % 4
            ordered[index * 2] = box[source * 2]
            ordered[index * 2 + 1] = box[source * 2 + 1]
        }
        return ordered
    }

    private fun scaleBox(
        corners: FloatArray,
        mapWidth: Float,
        mapHeight: Float,
        width: Float,
        height: Float,
    ): OCRBox {
        val scaleX = if (mapWidth > 0) width / mapWidth else 1f
        val scaleY = if (mapHeight > 0) height / mapHeight else 1f

        val points = mutableListOf<PointF>()
        for (index in 0 until 4) {
            val x = (corners[index * 2] * scaleX).coerceIn(0f, width)
            val y = (corners[index * 2 + 1] * scaleY).coerceIn(0f, height)
            points.add(PointF(x, y))
        }

        // Дополнительный вертикальный запас НЕ добавляется. Замерено на
        // 8 страницах: без расширения CER 4.24 %, с расширением вдоль
        // оси квада 4.36 %, а вдоль оси страницы — 29.56 %. Детектор
        // Surya уже отдаёт полные регионы, лишние пиксели только мешают.
        // Расширение по оси страницы нельзя оставлять ни в коем случае:
        // на наклонённых строках оно захватывает соседние.

        return OCRBox(points)
    }

    private fun deduplicate(boxes: List<OCRBox>): List<OCRBox> {
        val result = mutableListOf<OCRBox>()
        for (box in boxes) {
            var duplicate = false
            for (kept in result) {
                if (intersectionOverUnion(box, kept) > 0.9) {
                    duplicate = true
                    break
                }
            }
            if (!duplicate) {
                result.add(box)
            }
        }
        return result
    }

    private fun intersectionOverUnion(first: OCRBox, second: OCRBox): Float {
        val a = bounds(first)
        val b = bounds(second)
        val left = max(a[0], b[0])
        val top = max(a[1], b[1])
        val right = min(a[2], b[2])
        val bottom = min(a[3], b[3])
        if (left >= right || top >= bottom) {
            return 0f
        }
        val intersection = (right - left) * (bottom - top)
        val areaA = (a[2] - a[0]) * (a[3] - a[1])
        val areaB = (b[2] - b[0]) * (b[3] - b[1])
        val union = areaA + areaB - intersection
        return if (union > 0f) intersection / union else 0f
    }

    private fun bounds(box: OCRBox): FloatArray {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (point in box.points) {
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }
        return floatArrayOf(left, top, right, bottom)
    }

    /**
     * Бледная страница даёт низкие вероятности по всей карте, и жёсткий
     * порог выбросил бы весь текст. Порог масштабируется средней яркостью
     * верхних 10 % карты — так же, как в оригинальном Surya.
     *
     * @return `{порог текста, порог фона}`
     */
    private fun dynamicThresholds(
        heatmap: Mat,
        textThreshold: Float,
        lowText: Float,
        typicalTop10Average: Float = 0.7f,
    ): Pair<Float, Float> {
        val rows = heatmap.rows()
        val cols = heatmap.cols()
        val flat = FloatArray(rows * cols)
        if (flat.isEmpty()) {
            return textThreshold to lowText
        }
        heatmap.get(0, 0, flat)
        flat.sort()

        val topStart = (flat.size * 0.9f).toInt().coerceIn(0, flat.size - 1)
        var sum = 0.0
        for (index in topStart until flat.size) {
            sum += flat[index]
        }
        val average = (sum / (flat.size - topStart)).toFloat()

        val scaling = (average / typicalTop10Average).coerceIn(0f, 1f)
        val factor = sqrt(scaling.toDouble()).toFloat()

        val scaledLow = (lowText * factor).coerceIn(0.1f, 0.6f)
        val scaledText = (textThreshold * factor).coerceIn(0.15f, 0.8f)
        return scaledText to scaledLow
    }

    /**
     * <b>Почему не через {@code ByteArray}.</b> Модель весит 146.7 МБ,
     * а лимит Java heap на телефоне бывает 256 МБ. На Samsung SM-M526B
     * чтение в массив падало: {@code OutOfMemoryError: Failed to allocate
     * a 153834928 byte allocation ... 105MB until OOM, growth limit
     * 268435456}. Через файл в heap остаётся только буфер копирования,
     * а модель ONNX Runtime читает нативно по пути. Файл копируется один
     * раз; размер проверяется, чтобы не остаться с огрызком после обрыва.
     *
     * @return файл в {@code cacheDir}, пригодный для {@code createSession}
     */
    private fun materializeModel(context: Context, assetPath: String): File {
        val expectedSize = try {
            context.assets.openFd(assetPath).use { it.length }
        } catch (t: Throwable) {
            throw OCRError.ModelLoadFailed(assetPath, t)
        }

        val modelsDir = File(context.cacheDir, MODELS_CACHE_DIR)
        val target = File(modelsDir, assetPath.substringAfterLast('/'))

        if (target.exists() && target.length() == expectedSize) {
            return target
        }

        if (!modelsDir.exists() && !modelsDir.mkdirs()) {
            throw OCRError.ModelLoadFailed(
                assetPath,
                IOException("Не удалось создать каталог " + modelsDir.absolutePath),
            )
        }

        val temp = File(modelsDir, target.name + ".part")
        try {
            context.assets.open(assetPath).use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (!temp.renameTo(target)) {
                throw IOException("Не удалось переименовать " + temp.name)
            }
        } catch (t: Throwable) {
            temp.delete()
            throw OCRError.ModelLoadFailed(assetPath, t)
        }

        return target
    }

    private companion object {
        const val TAG = "SuryaDetector"
        const val DEFAULT_ASSET = "models/det/surya_det.onnx"

        const val MODELS_CACHE_DIR = "ocr-models"

        /** Буфер копирования: 1 МБ, чтобы не поднимать heap целиком. */
        const val COPY_BUFFER_BYTES = 1 * 1024 * 1024

        const val MODEL_SIZE = 1200

        /**
         * Снято с оригинала: страница 1920x2560 режется на две полосы.
         * Прямое растяжение такой страницы в квадрат исказило бы пропорции
         * в 1.3 раза и склеило бы соседние строки.
         */
        const val CHUNK_HEIGHT = 1400

        /** Канал карты текста; второй канал — линии. */
        const val TEXT_OUTPUT_CHANNEL = 0

        const val MIN_AREA = 10
        const val TEXT_THRESHOLD = 0.6f
        const val BLANK_THRESHOLD = 0.35f

        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        const val CC_STAT_LEFT = 0
        const val CC_STAT_TOP = 1
        const val CC_STAT_WIDTH = 2
        const val CC_STAT_HEIGHT = 3
        const val CC_STAT_AREA = 4
    }
}
