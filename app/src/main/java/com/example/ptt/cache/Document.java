package com.example.ptt.cache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public final class Document {

    public enum TextProcessingStatus {
        NOT_REQUESTED,
        PENDING,
        COMPLETED,
        PARTIALLY_COMPLETED,
        FAILED
    }

    public enum Status {
        PROCESSING,
        COMPLETED,
        PARTIALLY_COMPLETED,
        FAILED
    }

    private final String id;
    private final String title;
    private final long createdAtMillis;
    private final long updatedAtMillis;
    private final Status status;
    private final List<PageResult> pages;
    private final String rawText;
    private final String processedText;
    private final TextProcessingStatus textProcessingStatus;
    private final String textProcessingProvider;
    private final String textProcessingError;

    public Document(
            String id,
            String title,
            long createdAtMillis,
            long updatedAtMillis,
            Status status,
            List<PageResult> pages
    ) {
        this(
                id,
                title,
                createdAtMillis,
                updatedAtMillis,
                status,
                pages,
                "",
                "",
                TextProcessingStatus.NOT_REQUESTED,
                "",
                ""
        );
    }

    public Document(
            String id,
            String title,
            long createdAtMillis,
            long updatedAtMillis,
            Status status,
            List<PageResult> pages,
            String rawText,
            String processedText,
            TextProcessingStatus textProcessingStatus,
            String textProcessingProvider,
            String textProcessingError
    ) {
        this.id = id == null || id.isEmpty()
                ? UUID.randomUUID().toString()
                : id;
        this.title = title == null || title.isEmpty()
                ? "Без названия"
                : title;
        this.createdAtMillis = createdAtMillis;
        this.updatedAtMillis = updatedAtMillis;
        this.status = status == null ? Status.PROCESSING : status;

        if (pages == null) {
            this.pages = Collections.emptyList();
        } else {
            this.pages = Collections.unmodifiableList(new ArrayList<>(pages));
        }
        this.rawText = rawText == null ? "" : rawText;
        this.processedText = processedText == null ? "" : processedText;
        this.textProcessingStatus = textProcessingStatus == null
                ? TextProcessingStatus.NOT_REQUESTED
                : textProcessingStatus;
        this.textProcessingProvider = textProcessingProvider == null
                ? ""
                : textProcessingProvider;
        this.textProcessingError = textProcessingError == null
                ? ""
                : textProcessingError;
    }

    public static Document create(String title) {
        long now = System.currentTimeMillis();
        return new Document(null, title, now, now, Status.PROCESSING, null);
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

    public long getUpdatedAtMillis() {
        return updatedAtMillis;
    }

    public Status getStatus() {
        return status;
    }

    public List<PageResult> getPages() {
        return pages;
    }

    public int getPageCount() {
        return pages.size();
    }

    public String getPlainText() {
        StringBuilder text = new StringBuilder();

        for (PageResult page : pages) {
            String pageText = page.getText();
            if (pageText == null || pageText.isEmpty()) {
                continue;
            }

            if (text.length() > 0) {
                text.append("\n\n");
            }
            text.append(pageText);
        }

        return text.toString();
    }

    public float getAverageConfidence() {
        if (pages.isEmpty()) {
            return 0f;
        }

        float sum = 0f;
        int count = 0;
        for (PageResult page : pages) {
            if (page.isCompleted()) {
                sum += page.getAverageConfidence();
                count++;
            }
        }

        return count == 0 ? 0f : sum / count;
    }

    public int getRecognizedLineCount() {
        int count = 0;
        for (PageResult page : pages) {
            count += page.getRecognizedLineCount();
        }
        return count;
    }

    public int getLowConfidenceLineCount() {
        int count = 0;
        for (PageResult page : pages) {
            count += page.getLowConfidenceLineCount();
        }
        return count;
    }

    public int getCachedPageCount() {
        int count = 0;
        for (PageResult page : pages) {
            if (page.isFromCache()) {
                count++;
            }
        }
        return count;
    }

    public String getRawText() {
        return rawText.isEmpty() ? getPlainText() : rawText;
    }

    public String getProcessedText() {
        return processedText;
    }

    public TextProcessingStatus getTextProcessingStatus() {
        return textProcessingStatus;
    }

    public String getTextProcessingProvider() {
        return textProcessingProvider;
    }

    public String getTextProcessingError() {
        return textProcessingError;
    }

    public Document copyWith(
            long updatedAtMillis,
            Status status,
            List<PageResult> pages
    ) {
        return new Document(
                id,
                title,
                createdAtMillis,
                updatedAtMillis,
                status,
                pages
        );
    }

    public Document copyWithTextProcessing(
            long updatedAtMillis,
            String rawText,
            String processedText,
            TextProcessingStatus textProcessingStatus,
            String textProcessingProvider,
            String textProcessingError,
            List<PageResult> pages
    ) {
        return new Document(
                id,
                title,
                createdAtMillis,
                updatedAtMillis,
                status,
                pages,
                rawText,
                processedText,
                textProcessingStatus,
                textProcessingProvider,
                textProcessingError
        );
    }
}
