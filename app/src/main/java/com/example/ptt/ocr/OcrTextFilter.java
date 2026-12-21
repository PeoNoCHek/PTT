package com.example.ptt.ocr;

/** Фильтр «мусорных» строк в результате OCR: на сложном макете PaddleOCR даёт. */
public interface OcrTextFilter {

    /**
     * @param pageText исходный текст после OCR; может быть {@code null}
     * @return отфильтрованный текст либо пустая строка
     */
    String filter(String pageText);

    /** Фильтр, который ничего не удаляет. */
    OcrTextFilter NONE = pageText -> pageText == null ? "" : pageText;
}
