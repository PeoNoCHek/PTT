package com.example.ptt.ocr

import android.content.Context
import android.graphics.Bitmap
import com.example.ptt.settings.SettingsActivity
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import com.paddle.ocr.util.OpenCVUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ошибка загрузки OCR с готовым для чтения отчётом: код причины
 * ({@code [OCR-E03]} и т.п.), цепочка исключений и параметры устройства.
 *
 * @param report текст отчёта из {@link OcrErrorReport}
 * @param cause  исходное исключение
 */
class OcrLoadException(
    val report: String,
    cause: Throwable,
) : Exception(report, cause)

class PaddleOcrBridge(
    context: Context
) : OcrEngine {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var paddleOcr: PaddleOCR? = null
    private var released = false

    /**
     * Детектор берётся из настроек. На 45 страницах учебника Surya даёт
     * CER 10.74 % против 26.15 % у Paddle, но на сканах с формулами
     * теряет до 75 % строк — поэтому выбор за пользователем.
     *
     * <p>Порядок чтения по центру: 10.85 % против 10.92 % у BoxSorter,
     * не зависит от масштаба страницы. Замер сделан до исправления формы
     * боксов и не сопоставим с итоговыми 10.74 %.
     */
    private val ocrConfig = PaddleOCRConfig(
        detector = detectorFromSettings(),
        readingOrder = PaddleOCRConfig.ReadingOrder.CENTRE,
    )

    /**
     * Настройки читаются при создании моста, до загрузки модели:
     * от режима зависит, грузить ли 147 МБ весов Surya вообще.
     */
    private fun detectorFromSettings(): PaddleOCRConfig.Detector {
        return when (SettingsActivity.readDetector(appContext)) {
            SettingsActivity.DETECTOR_PADDLE -> PaddleOCRConfig.Detector.PADDLE
            SettingsActivity.DETECTOR_HYBRID -> PaddleOCRConfig.Detector.HYBRID
            else -> PaddleOCRConfig.Detector.SURYA
        }
    }

    override fun initialize(callback: OcrEngine.ReadyCallback) {
        if (paddleOcr != null) {
            callback.onReady()
            return
        }

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (!OpenCVUtils.init(appContext)) {
                        throw IllegalStateException("Не удалось инициализировать OpenCV")
                    }
                }

                paddleOcr = PaddleOCR.create(appContext, ocrConfig)
                callback.onReady()
            } catch (error: Throwable) {
                // На удалённом устройстве нет logcat: собираем причину
                // в строку с кодом, который можно продиктовать.
                callback.onError(
                    OcrLoadException(
                        OcrErrorReport.describe(error, appContext),
                        error,
                    ),
                )
            }
        }
    }

    override fun recognize(bitmap: Bitmap, callback: OcrEngine.ResultCallback) {
        val engine = paddleOcr
        if (engine == null) {
            callback.onError(IllegalStateException("OCR-модель еще не загружена"))
            return
        }

        if (released) {
            callback.onError(IllegalStateException("OCR-модуль уже освобожден"))
            return
        }

        scope.launch {
            try {
                val sdkResult = engine.recognize(bitmap)
                val lines = sdkResult.results.map { item ->
                    OcrLine(
                        item.text,
                        item.confidence,
                        item.box.points
                    )
                }

                callback.onSuccess(
                    OcrPageResult(lines, sdkResult.totalTimeMs)
                )
            } catch (error: Throwable) {
                callback.onError(error)
            }
        }
    }

    override fun release() {
        if (released) {
            return
        }
        released = true

        val engine = paddleOcr
        paddleOcr = null

        if (engine != null) {
            scope.launch {
                try {
                    engine.release()
                } finally {
                    scope.cancel()
                }
            }
        } else {
            scope.cancel()
        }
    }
}
