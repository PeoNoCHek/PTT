package com.example.ptt.textprocessing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Запрос на обработку текста одной страницы: текст, инструкция и, опционально,
 * изображения. {@link #getExpectedOutputLength()} нужен, когда на вход идёт
 * только изображение и лимит токенов нельзя вычислить по длине текста.
 */
public final class TextProcessingRequest {

    private final String text;
    private final String systemPrompt;
    private final List<TextProcessingImage> images;
    private final int expectedOutputLength;

    public TextProcessingRequest(String text) {
        this(text, "");
    }

    public TextProcessingRequest(String text, String systemPrompt) {
        this(text, systemPrompt, Collections.emptyList());
    }

    public TextProcessingRequest(
            String text,
            String systemPrompt,
            List<TextProcessingImage> images
    ) {
        this(text, systemPrompt, images, 0);
    }

    public TextProcessingRequest(
            String text,
            String systemPrompt,
            List<TextProcessingImage> images,
            int expectedOutputLength
    ) {
        this.text = text == null ? "" : text;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.images = images == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(images));
        this.expectedOutputLength = Math.max(0, expectedOutputLength);
    }

    public String getText() {
        return text;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public boolean hasText() {
        return !text.trim().isEmpty();
    }

    public boolean hasImages() {
        return !images.isEmpty();
    }

    public List<TextProcessingImage> getImages() {
        return images;
    }

    /**
     * {@code 0} означает «не задано»: движок рассчитает лимит по длине текста
     * входа или применит значение по умолчанию.
     */
    public int getExpectedOutputLength() {
        return expectedOutputLength;
    }
}
