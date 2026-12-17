package com.example.ptt.ocr;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

/**
 * Превращает ошибку загрузки OCR в короткий отчёт с кодом причины.
 *
 * <p>Зачем: на удалённом устройстве нет доступа к logcat, а сообщения
 * {@code OCRError.ModelLoadFailed} несут только имя модели.
 *
 * <p>Отчёт собирается из цепочки {@code getCause()} и начинается с кода:
 * {@code [OCR-E03]} — не хватило памяти, {@code [OCR-E01]} — модель
 * не прочиталась из APK. Код можно продиктовать по телефону.
 *
 * <p>Память замеряется только после сбоя: отчёт не должен сам усугублять
 * нехватку памяти.
 */
public final class OcrErrorReport {

    private static final String TAG = "OcrErrorReport";

    /** Модели нет в assets или файл повреждён. */
    public static final String CODE_ASSET = "OCR-E01";
    /** OpenCV не загрузился: нет .so под эту ABI. */
    public static final String CODE_OPENCV = "OCR-E02";
    /** Не хватило памяти на модель или активации. */
    public static final String CODE_MEMORY = "OCR-E03";
    /** ONNX Runtime отклонил модель. */
    public static final String CODE_ORT = "OCR-E04";
    /** Модель открылась пустой: нет входов или выходов. */
    public static final String CODE_EMPTY = "OCR-E05";
    /** Не загрузилась нативная библиотека. */
    public static final String CODE_NATIVE = "OCR-E06";
    /** Причина не распознана. */
    public static final String CODE_UNKNOWN = "OCR-E99";

    private OcrErrorReport() {
    }

    /**
     * Собирает отчёт о причине сбоя загрузки.
     *
     * @param error ошибка из {@code OcrEngine.ReadyCallback.onError}
     * @param ctx   контекст для проверки свободного места; допустим {@code null}
     * @return многострочный отчёт: код, причина, цепочка, окружение
     */
    public static String describe(Throwable error, Context ctx) {
        String code = classify(error);
        StringBuilder report = new StringBuilder();

        report.append('[').append(code).append("] ");
        report.append(headline(code)).append('\n');
        report.append('\n');

        report.append("Сообщение: ").append(messageOf(error)).append('\n');
        report.append("Цепочка причин:\n");
        report.append(causesOf(error)).append('\n');

        report.append("Устройство: ")
                .append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        report.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        report.append("ABI: ").append(abiList()).append('\n');
        report.append("Лимит heap: ").append(maxHeapMb()).append(" МБ\n");

        if (ctx != null) {
            report.append("Свободно в кэше: ").append(freeCacheMb(ctx)).append(" МБ\n");
        }

        String full = report.toString();
        Log.e(TAG, "Сбой OCR:\n" + full);
        return full;
    }

    /**
     * Проверка по тексту нужна потому, что ONNX Runtime и загрузчик нативных
     * библиотек бросают разные исключения с говорящими сообщениями,
     * а общего типа у них нет.
     */
    public static String classify(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof OutOfMemoryError) {
                return CODE_MEMORY;
            }

            String name = current.getClass().getSimpleName();
            String text = String.valueOf(current.getMessage()).toLowerCase(Locale.ROOT);

            boolean nativeMissing = name.contains("UnsatisfiedLinkError")
                    || name.contains("NoClassDefFoundError")
                    || text.contains("couldn't find")
                    || text.contains("dlopen")
                    || text.contains("libonnxruntime")
                    || text.contains("libopencv")
                    || text.contains("libc++_shared");
            if (nativeMissing) {
                return CODE_NATIVE;
            }

            if (name.contains("OrtException") || text.contains("ortexception")) {
                return CODE_ORT;
            }

            if (current instanceof FileNotFoundException
                    || current instanceof IOException) {
                return CODE_ASSET;
            }

            if (text.contains("opencv")) {
                return CODE_OPENCV;
            }

            if (text.contains("без входов") || text.contains("без выходов")) {
                return CODE_EMPTY;
            }
        }
        return CODE_UNKNOWN;
    }

    /** Объяснение кода и что делать. */
    public static String headline(String code) {
        switch (code) {
            case CODE_ASSET:
                return "Не читается файл модели из APK. Установка повреждена "
                        + "или assets вырезаны при сборке.";
            case CODE_OPENCV:
                return "OpenCV не инициализировался. Для этой ABI нет "
                        + "нативной библиотеки libopencv_java4.so.";
            case CODE_MEMORY:
                return "Не хватило памяти на модель или её активации. "
                        + "Освободите память или переключите детектор на Paddle.";
            case CODE_ORT:
                return "ONNX Runtime отклонил модель: несовместимая версия "
                        + "операторов или повреждённый файл.";
            case CODE_EMPTY:
                return "Модель открылась, но не содержит входов или выходов — "
                        + "файл повреждён.";
            case CODE_NATIVE:
                return "Не загрузилась нативная библиотека. Обычно значит, "
                        + "что в APK нет .so под эту архитектуру процессора.";
            default:
                return "Причина не распознана. Нужен полный стектрейс.";
        }
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "(нет)";
        }
        String message = error.getMessage();
        return message == null || message.trim().isEmpty()
                ? error.getClass().getName()
                : error.getClass().getSimpleName() + ": " + message;
    }

    private static String causesOf(Throwable error) {
        if (error == null) {
            return "  (нет)";
        }
        StringBuilder chain = new StringBuilder();
        int depth = 0;
        for (Throwable current = error; current != null; current = current.getCause()) {
            chain.append("  ");
            for (int i = 0; i < depth; i++) {
                chain.append("<- ");
            }
            chain.append(current.getClass().getSimpleName());
            String message = current.getMessage();
            if (message != null && !message.trim().isEmpty()) {
                chain.append(": ").append(limit(message, 300));
            }
            chain.append('\n');
            depth++;
            if (depth > 8) {
                chain.append("  ... цепочка обрезана\n");
                break;
            }
        }
        return chain.toString().trim();
    }

    private static String limit(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String abiList() {
        String[] abis = Build.SUPPORTED_ABIS;
        StringBuilder text = new StringBuilder();
        for (String abi : abis) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(abi);
        }
        return text.toString();
    }

    public static long maxHeapMb() {
        return Runtime.getRuntime().maxMemory() / (1024L * 1024L);
    }

    private static long freeCacheMb(Context ctx) {
        try {
            File cacheDir = ctx.getCacheDir();
            return cacheDir.getUsableSpace() / (1024L * 1024L);
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
