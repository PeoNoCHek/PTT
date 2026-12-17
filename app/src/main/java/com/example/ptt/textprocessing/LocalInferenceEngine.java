package com.example.ptt.textprocessing;

import java.util.List;

/**
 * Локальный движок инференса: текстовый — {@link #generate(String, String)},
 * мультимодальный — {@link #generate(String, String, List)} с JPEG-байтами
 * изображений.
 *
 * <p>Мультимодальный режим необязателен: реализации без поддержки изображений
 * бросают {@link UnsupportedOperationException}. Вызывающий код проверяет
 * {@link #supportsImages()} и при отсутствии переходит на текст.
 */
public interface LocalInferenceEngine {

    /**
     * Включает постобработку: срез вступления и дегенеративного хвоста.
     * Без постобработки — {@link #generateRaw}.
     *
     * @param systemPrompt инструкция для модели
     * @param text         входной текст
     */
    String generate(String systemPrompt, String text) throws Exception;

    /**
     * Сырой ответ модели, без постобработки и проверок. В кэш кладётся именно
     * сырой ответ, фильтры применяются при каждом прогоне — так можно менять
     * фильтры, не вызывая модель повторно.
     *
     * @param expectedOutputLength ожидаемая длина ответа; {@code 0} — по тексту
     */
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

    /**
     * {@code expectedOutputLength} нужен, когда на вход идёт только изображение:
     * по нему вычисляется лимит токенов. Без него лимит считался бы от размера
     * картинки, что даёт слишком маленький бюджет на текст.
     *
     * @param expectedOutputLength ожидаемая длина ответа в символах;
     *                             {@code 0} — рассчитать по тексту входа
     */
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

    /**
     * Поддерживает ли движок передачу изображений.
     * По умолчанию — {@code false}, чтобы старые реализации не ломались.
     */
    default boolean supportsImages() {
        return false;
    }

    void release();
}
