package com.example.ptt.ocr;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * Предобработка изображения страницы перед OCR. PaddleOCR лучше распознаёт
 * контрастный текст на светлом фоне, а фото страниц дают неравномерное
 * освещение, низкий контраст и цветовой оттенок. Две дешёвые операции
 * без OpenCV: перевод в оттенки серого и автоконтраст по гистограмме
 * (растяжение от 2-го до 98-го перцентиля).
 *
 * <p>Бинаризация не применяется намеренно: при неравномерном освещении
 * глобальный порог часто делает хуже, а адаптивный требует OpenCV,
 * который уже занят OCR-движком.
 */
public final class ImagePreprocessor {

    /** Нижний перцентиль яркости, который растягивается в чёрный. */
    private static final int LOW_PERCENTILE = 2;

    /** Верхний перцентиль яркости, который растягивается в белый. */
    private static final int HIGH_PERCENTILE = 98;

    /** Минимальный диапазон, чтобы не усиливать шум на однородных снимках. */
    private static final int MIN_SPREAD = 32;

    private ImagePreprocessor() {
    }

    /**
     * @param source исходный Bitmap; не изменяется
     * @return новый Bitmap в оттенках серого с растянутым контрастом,
     *         либо {@code source}, если обработка не требуется
     */
    public static Bitmap prepare(Bitmap source) {
        if (source == null || source.isRecycled()) {
            return source;
        }

        int width = source.getWidth();
        int height = source.getHeight();
        if (width <= 0 || height <= 0) {
            return source;
        }

        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);

        // Шаг 1: оттенки серого и гистограмма.
        int[] histogram = new int[256];
        int[] gray = new int[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            int color = pixels[i];
            int luminance = (int) (
                    0.299 * Color.red(color)
                            + 0.587 * Color.green(color)
                            + 0.114 * Color.blue(color)
            );
            gray[i] = luminance;
            histogram[luminance]++;
        }

        // Шаг 2: границы растяжения по перцентилям.
        int total = pixels.length;
        int lowTarget = total * LOW_PERCENTILE / 100;
        int highTarget = total * HIGH_PERCENTILE / 100;

        int low = 0;
        int accumulated = 0;
        for (int i = 0; i < 256; i++) {
            accumulated += histogram[i];
            if (accumulated >= lowTarget) {
                low = i;
                break;
            }
        }

        int high = 255;
        accumulated = 0;
        for (int i = 255; i >= 0; i--) {
            accumulated += histogram[i];
            if (accumulated >= total - highTarget) {
                high = i;
                break;
            }
        }

        // Почти однородное изображение — растягивать нечего.
        if (high - low < MIN_SPREAD) {
            return source;
        }

        // Шаг 3: линейное растяжение диапазона.
        double scale = 255.0 / (high - low);
        for (int i = 0; i < gray.length; i++) {
            int value = (int) ((gray[i] - low) * scale);
            if (value < 0) {
                value = 0;
            } else if (value > 255) {
                value = 255;
            }
            pixels[i] = Color.rgb(value, value, value);
        }

        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        result.setPixels(pixels, 0, width, 0, 0, width, height);
        return result;
    }

    /**
     * Готовит изображение и освобождает исходное, если обработка
     * создала новый Bitmap.
     *
     * @param source исходный Bitmap; после вызова может быть освобождён
     * @return подготовленный Bitmap
     */
    public static Bitmap prepareAndRecycleSource(Bitmap source) {
        Bitmap prepared = prepare(source);
        if (prepared != source && source != null && !source.isRecycled()) {
            source.recycle();
        }
        return prepared;
    }
}
