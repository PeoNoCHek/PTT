package com.example.ptt.textprocessing;

import java.util.List;

/** Локальный движок инференса: текстовый — #generate(String, String). */
public interface LocalInferenceEngine {

    /** Генерирует ответ по текстовому запросу; включает постобработку. */
    String generate(String systemPrompt, String text) throws Exception;

    /** Сырой ответ модели, без постобработки и проверок. */
    default String generateRaw(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg,
            int expectedOutputLength
    ) throws Exception {
        throw new UnsupportedOperationException(
                "Движок не поддерживает получение сырого ответа"
        );
    }

    /**
     * @param imagesJpeg изображения в JPEG, каждое — отдельная страница
     * @throws UnsupportedOperationException если движок не поддерживает изображения
     */
    default String generate(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg
    ) throws Exception {
        return generate(systemPrompt, text, imagesJpeg, 0);
    }

    /** Генерирует ответ по изображениям с явным ожидаемым объёмом результата. */
    default String generate(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg,
            int expectedOutputLength
    ) throws Exception {
        throw new UnsupportedOperationException(
                "Движок не поддерживает изображения"
        );
    }

    /** Поддерживает ли движок передачу изображений. */
    default boolean supportsImages() {
        return false;
    }

    void release();
}
