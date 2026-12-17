package com.example.ptt.ocr;

import java.util.Collections;
import java.util.List;

public final class OcrPageResult {

    private final List<OcrLine> lines;
    private final long processingTimeMs;
    private final float averageConfidence;
    private final int recognizedLineCount;
    private final float minimumConfidence;
    private final int lowConfidenceLineCount;

    public OcrPageResult(List<OcrLine> lines, long processingTimeMs) {
        this(lines, processingTimeMs, calculateAverageConfidence(lines));
    }

    public OcrPageResult(
            List<OcrLine> lines,
            long processingTimeMs,
            float averageConfidence
    ) {
        this.lines = lines == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(lines);
        this.processingTimeMs = processingTimeMs;
        this.averageConfidence = Math.max(0f, Math.min(1f, averageConfidence));
        this.recognizedLineCount = this.lines.size();
        this.minimumConfidence = calculateMinimumConfidence(this.lines);
        this.lowConfidenceLineCount = calculateLowConfidenceLineCount(this.lines);
    }

    public List<OcrLine> getLines() {
        return lines;
    }

    public long getProcessingTimeMs() {
        return processingTimeMs;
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

    public String getPlainText() {
        StringBuilder text = new StringBuilder();

        for (OcrLine line : lines) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(line.getText());
        }

        return text.toString();
    }

    private static float calculateAverageConfidence(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return 0f;
        }

        float sum = 0f;
        int count = 0;
        for (OcrLine line : lines) {
            sum += line.getConfidence();
            count++;
        }

        return count == 0 ? 0f : sum / count;
    }

    private static float calculateMinimumConfidence(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return 0f;
        }

        float minimum = 1f;
        for (OcrLine line : lines) {
            minimum = Math.min(minimum, line.getConfidence());
        }
        return Math.max(0f, Math.min(1f, minimum));
    }

    private static int calculateLowConfidenceLineCount(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return 0;
        }

        int count = 0;
        for (OcrLine line : lines) {
            if (line.getConfidence() < 0.75f) {
                count++;
            }
        }
        return count;
    }
}
