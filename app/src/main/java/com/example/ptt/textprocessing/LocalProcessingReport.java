package com.example.ptt.textprocessing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Отчёт о локальной обработке документа для диагностической панели. */
public final class LocalProcessingReport {

    public static final class Step {
        private final String label;
        private final int inputLength;
        private final int outputLength;
        private final int outputTokenLimit;
        private final long durationMs;
        private final boolean suspicious;
        private final String error;
        private final boolean usedVision;

        public Step(
                String label,
                int inputLength,
                int outputLength,
                int outputTokenLimit,
                long durationMs,
                boolean suspicious,
                String error
        ) {
            this(
                    label,
                    inputLength,
                    outputLength,
                    outputTokenLimit,
                    durationMs,
                    suspicious,
                    error,
                    false
            );
        }

        public Step(
                String label,
                int inputLength,
                int outputLength,
                int outputTokenLimit,
                long durationMs,
                boolean suspicious,
                String error,
                boolean usedVision
        ) {
            this.label = label == null ? "" : label;
            this.inputLength = inputLength;
            this.outputLength = outputLength;
            this.outputTokenLimit = outputTokenLimit;
            this.durationMs = durationMs;
            this.suspicious = suspicious;
            this.error = error == null ? "" : error;
            this.usedVision = usedVision;
        }

        public boolean isUsedVision() {
            return usedVision;
        }

        public boolean isSuspicious() {
            return suspicious;
        }

        public boolean isFailed() {
            return !error.isEmpty();
        }

        public String getError() {
            return error;
        }

        public String describe() {
            StringBuilder text = new StringBuilder();
            text.append(label)
                    .append(": ")
                    .append(inputLength)
                    .append(" → ")
                    .append(outputLength)
                    .append(" симв., лимит ")
                    .append(outputTokenLimit)
                    .append(" ток., ")
                    .append(durationMs)
                    .append(" мс");
            if (usedVision) {
                text.append(" [фото]");
            }
            if (isFailed()) {
                text.append(" [ОШИБКА: ").append(error).append(']');
            } else if (suspicious) {
                text.append(" [возможно обрезано]");
            }
            return text.toString();
        }
    }

    private final List<Step> steps = new ArrayList<>();
    private String backend = "";
    private String visionBackend = "";
    private long modelLoadMs;
    private long totalMs;
    private String prompt = "";
    private String rawModelOutput = "";
    private String planSummary = "";
    private String inputMode = "";

    public void setBackend(String backend) {
        this.backend = backend == null ? "" : backend;
    }

    /** Бэкенд vision-энкодера: текст и изображения обрабатываются разными частями модели. */
    public void setVisionBackend(String visionBackend) {
        this.visionBackend = visionBackend == null ? "" : visionBackend;
    }

    /** Краткое описание плана обработки: какие страницы отобраны. */
    public void setPlanSummary(String planSummary) {
        this.planSummary = planSummary == null ? "" : planSummary;
    }

    /** Режим входа: text / images / text_and_images — что уходит в модель. */
    public void setInputMode(String inputMode) {
        this.inputMode = inputMode == null ? "" : inputMode;
    }

    public void setModelLoadMs(long modelLoadMs) {
        this.modelLoadMs = modelLoadMs;
    }

    public void setTotalMs(long totalMs) {
        this.totalMs = totalMs;
    }

    public void setPrompt(String prompt) {
        this.prompt = prompt == null ? "" : prompt;
    }

    public void setRawModelOutput(String rawModelOutput) {
        this.rawModelOutput = rawModelOutput == null ? "" : rawModelOutput;
    }

    public void addStep(Step step) {
        if (step != null) {
            steps.add(step);
        }
    }

    /** Похож ли ответ модели на исправление, а не на обрыв или свободную генерацию. */
    public static boolean isLengthSuspicious(int inputLength, int outputLength) {
        if (inputLength <= 0) {
            return false;
        }
        double ratio = (double) outputLength / inputLength;
        return ratio < 0.7 || ratio > 1.4;
    }

    /** Верхняя граница отношения длина ответа/вход: выше — ответ не исправлен. */
    public static final double MAX_ACCEPTABLE_LENGTH_RATIO = 1.20;

    /** Нижняя граница: ниже — модель потеряла текст, а не убрала мусор. */
    public static final double MIN_ACCEPTABLE_LENGTH_RATIO = 0.65;

    /** Вход короче этого — «плохая страница», верхняя граница ослабляется. */
    public static final int SHORT_INPUT_LENGTH = 1200;

    /** Верхняя граница для коротких входов ({@link #SHORT_INPUT_LENGTH}). */
    public static final double MAX_ACCEPTABLE_LENGTH_RATIO_SHORT_INPUT = 3.0;

    /** Вход короче этого не проверяется по верхней границе вовсе. */
    public static final int MIN_INPUT_FOR_RATIO_CHECK = 50;

    /** Признаки вставки моделью собственных рассуждений. */
    private static final String[] MODEL_COMMENTARY_MARKERS = {
            "предполагаемая замена",
            "вероятно, опечатка",
            "вероятно опечатка",
            "сохранено как есть",
            "если бы требовалось исправление",
            "ошибка распознавания в оригинале",
            "вот исправленный текст"
    };

    /** Содержит ли ответ модели служебные пояснения вместо чистого текста. */
    public static boolean containsModelCommentary(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : MODEL_COMMENTARY_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** Определяет, надо ли отбросить ответ модели и оставить исходный OCR. */
    public static boolean shouldRejectAnswer(int inputLength, int outputLength) {
        if (inputLength <= 0) {
            return false;
        }
        if (outputLength <= 0) {
            return true;
        }
        double ratio = (double) outputLength / inputLength;
        if (ratio < MIN_ACCEPTABLE_LENGTH_RATIO) {
            return true;
        }
        if (inputLength < MIN_INPUT_FOR_RATIO_CHECK) {
            return false;
        }
        double maxRatio = inputLength < SHORT_INPUT_LENGTH
                ? MAX_ACCEPTABLE_LENGTH_RATIO_SHORT_INPUT
                : MAX_ACCEPTABLE_LENGTH_RATIO;
        return ratio > maxRatio;
    }

    public String summarize() {
        StringBuilder text = new StringBuilder();
        text.append("бэкенд: ").append(backend.isEmpty() ? "—" : backend)
                .append(", загрузка модели: ").append(modelLoadMs).append(" мс")
                .append(", всего: ").append(totalMs).append(" мс");

        int failed = 0;
        int suspicious = 0;
        for (Step step : steps) {
            if (step.isFailed()) {
                failed++;
            } else if (step.isSuspicious()) {
                suspicious++;
            }
        }
        text.append(", шагов: ").append(steps.size());
        if (failed > 0) {
            text.append(", ошибок: ").append(failed);
        }
        if (suspicious > 0) {
            text.append(", подозрительных: ").append(suspicious);
        }
        return text.toString();
    }

    public String describeAll() {
        StringBuilder text = new StringBuilder();
        text.append("Бэкенд: ").append(backend.isEmpty() ? "—" : backend).append('\n');
        if (!visionBackend.isEmpty()) {
            text.append("Бэкенд зрения: ").append(visionBackend).append('\n');
        }
        text.append("Загрузка модели: ").append(modelLoadMs).append(" мс")
                .append(" (").append(seconds(modelLoadMs)).append(")\n");
        text.append("Общее время: ").append(totalMs).append(" мс")
                .append(" (").append(seconds(totalMs)).append(")\n");
        if (!inputMode.isEmpty()) {
            text.append("Режим входа: ").append(inputMode).append('\n');
        }
        if (!planSummary.isEmpty()) {
            text.append("План: ").append(planSummary).append('\n');
        }
        text.append("Шагов: ").append(steps.size()).append("\n\n");

        text.append("Шаги:\n");
        for (Step step : steps) {
            text.append("• ").append(step.describe()).append('\n');
        }

        if (!prompt.isEmpty()) {
            text.append("\nПромпт:\n").append(prompt).append('\n');
        }
        if (!rawModelOutput.isEmpty()) {
            text.append("\nРезультат (первые 3000 символов):\n");
            text.append(rawModelOutput.length() > 3000
                    ? rawModelOutput.substring(0, 3000) + "…"
                    : rawModelOutput);
        }
        return text.toString();
    }

    public static String seconds(long millis) {
        return String.format(Locale.US, "%.1f с", millis / 1000.0);
    }
}
