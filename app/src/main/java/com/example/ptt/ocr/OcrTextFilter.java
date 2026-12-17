package com.example.ptt.ocr;

/**
 * Фильтр «мусорных» строк в результате OCR: на сложном макете PaddleOCR даёт
 * короткие обрывки («ИЯМ», «YT TO», «MOM»), которые мешают и чтению,
 * и языковой модели.
 *
 * <p>Интерфейс узкий: одна операция — отфильтровать текст. Сейчас реализация
 * эвристическая ({@link HeuristicTextFilter}), но замена на структурный
 * анализ layout не потребует изменений в вызывающем коде.
 */
public interface OcrTextFilter {

    /**
     * @param pageText исходный текст после OCR; может быть {@code null}
     * @return отфильтрованный текст либо пустая строка
     */
    String filter(String pageText);

    /** Фильтр, который ничего не удаляет. */
    OcrTextFilter NONE = pageText -> pageText == null ? "" : pageText;
}
