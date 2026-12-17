package com.example.ptt.cache;

public final class PageResult {

    public enum Status {
        PENDING,
        PROCESSING,
        COMPLETED,
        FAILED
    }

    private final int pageIndex;
    private final String sourceUri;
    private final String text;
    private final long processingTimeMs;
    private final Status status;
    private final String errorMessage;
    private final float averageConfidence;
    private final int recognizedLineCount;
    private final float minimumConfidence;
    private final int lowConfidenceLineCount;
    private final boolean fromCache;

    public PageResult(
            int pageIndex,
            String sourceUri,
            String text,
            long processingTimeMs,
            Status status,
            String errorMessage
    ) {
        this(
                pageIndex,
                sourceUri,
                text,
                processingTimeMs,
                status,
                errorMessage,
                0f,
                0,
                0f,
                0,
                false
        );
    }

    public PageResult(
            int pageIndex,
            String sourceUri,
            String text,
            long processingTimeMs,
            Status status,
            String errorMessage,
            float averageConfidence,
            int recognizedLineCount,
            float minimumConfidence,
            int lowConfidenceLineCount,
            boolean fromCache
    ) {
        this.pageIndex = pageIndex;
        this.sourceUri = sourceUri == null ? "" : sourceUri;
        this.text = text == null ? "" : text;
        this.processingTimeMs = Math.max(0, processingTimeMs);
        this.status = status == null ? Status.PENDING : status;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.averageConfidence = Math.max(
                0f,
                Math.min(1f, averageConfidence)
        );
        this.recognizedLineCount = Math.max(0, recognizedLineCount);
        this.minimumConfidence = Math.max(
                0f,
                Math.min(1f, minimumConfidence)
        );
        this.lowConfidenceLineCount = Math.max(0, lowConfidenceLineCount);
        this.fromCache = fromCache;
    }

    public static PageResult pending(int pageIndex, String sourceUri) {
        return new PageResult(
                pageIndex,
                sourceUri,
                "",
                0,
                Status.PENDING,
                ""
        );
    }

    public int getPageIndex() {
        return pageIndex;
    }

    public String getSourceUri() {
        return sourceUri;
    }

    public String getText() {
        return text;
    }

    public long getProcessingTimeMs() {
        return processingTimeMs;
    }

    public Status getStatus() {
        return status;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public float getAverageConfidence() {
        return averageConfidence;
    }

    public int getRecognizedLineCount() {
        return recognizedLineCount;
    }

    public float getMinimumConfidence() {
        return minimumConfidence;
    }

    public int getLowConfidenceLineCount() {
        return lowConfidenceLineCount;
    }

    public boolean isFromCache() {
        return fromCache;
    }

    public boolean isCompleted() {
        return status == Status.COMPLETED;
    }
}
