package com.example.ptt.textprocessing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Отчёт о локальной обработке документа для диагностической панели.
 * По каждому шагу фиксируются: длина входа/выхода, лимит токенов,
 * время и флаг аномалии. Аномалия — ответ, сильно отличающийся по длине
 * от входа: для исправления ошибок OCR длина должна быть близка к источнику.
 */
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

    /**
     * Vision-энкодер отделён от основного: текст и изображения обрабатываются
     * разными частями модели, бэкенды могут различаться.
     */
    public void setVisionBackend(String visionBackend) {
        this.visionBackend = visionBackend == null ? "" : visionBackend;
    }

    /**
     * Краткое описание плана обработки: какие страницы отобраны.
     * См. {@code ProcessingPlan.describe()}.
     */
    public void setPlanSummary(String planSummary) {
        this.planSummary = planSummary == null ? "" : planSummary;
    }

    /**
     * Режим входа: text / images / text_and_images — что уходит в модель.
     * Полезен при разборе расхождений в результатах.
     */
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

    /**
     * Похож ли ответ модели на исправление, а не на обрыв или свободную
     * генерацию. Для правки ошибок отношение длина ответа/вход лежит
     * в 0.7–1.4; выход за пределы — обрыв (слишком коротко) либо дописывание.
     */
    public static boolean isLengthSuspicious(int inputLength, int outputLength) {
        if (inputLength <= 0) {
            return false;
        }
        double ratio = (double) outputLength / inputLength;
        return ratio < 0.7 || ratio > 1.4;
    }

    /**
     * Верхняя граница отношения длина ответа/вход: выше — ответ не исправлен,
     * а сочинён. На реальных прогонах модель выдавала 2302 → 4566 (ratio 1.98)
     * и 1947 → 3839 (ratio 1.97), дублируя и дописывая текст.
     *
     * <p><b>Почему 1.20, а не 1.5:</b> прогон дал 1129 → 1474 (ratio 1.31) на
     * странице с врезками — два абзаца рассуждений модели, которые порог 1.5
     * пропустил. Исправление OCR-опечаток меняет длину на единицы процентов;
     * прирост 20 % — уже признак вставки.
     */
    public static final double MAX_ACCEPTABLE_LENGTH_RATIO = 1.20;

    /**
     * Нижняя граница: ниже — модель потеряла текст, а не убрала мусор.
     *
     * <p><b>Почему 0.65, а не 0.5:</b> прогон на 45 страницах показал, что модель
     * иногда вырезает половину страницы и проходит порог 0.5: стр. 29 —
     * 2251 → 1109 (ratio 0.49), стр. 47 — 2097 → 775 (0.37), стр. 51 —
     * 2365 → 524 (0.22). Настоящая очистка от обрывков колонок давала
     * ratio 0.65–0.7 — граница 0.65 отделяет одно от другого.
     */
    public static final double MIN_ACCEPTABLE_LENGTH_RATIO = 0.65;

    /**
     * Вход короче этого — «плохая страница», верхняя граница ослабляется.
     * На BAD-странице OCR даёт 776 символов из 2466, а vision восстанавливает
     * 2296 (ratio 2.96): замерено CER 68.3 % → 52.9 %. Обычный порог 1.20
     * отклонял этот ответ — единственный полезный сценарий vision убивался
     * фильтром. Для коротких входов прирост длины ожидаем: модель дочитывает
     * то, что OCR потерял.
     */
    public static final int SHORT_INPUT_LENGTH = 1200;

    /** Верхняя граница для коротких входов ({@link #SHORT_INPUT_LENGTH}). */
    public static final double MAX_ACCEPTABLE_LENGTH_RATIO_SHORT_INPUT = 3.0;

    /**
     * Вход короче этого не проверяется по верхней границе вовсе.
     * На почти пустом входе отношение неустойчиво: мем, OCR дал 3 символа,
     * vision прочитал надпись и вернул 11 (ratio 3.67) — любой полезный ответ
     * здесь «дописывание» по формуле. Защита от рассуждений модели
     * и нижняя граница остаются.
     */
    public static final int MIN_INPUT_FOR_RATIO_CHECK = 50;

    /**
     * Признаки вставки моделью собственных рассуждений. Промпт требует
     * «вернуть ТОЛЬКО текст», но модель иногда нарушает — и не в начале,
     * а в середине ответа, поэтому {@code stripPreamble()} такие вставки
     * не ловит. Сравнение по нижнему регистру; фразы подобраны по реальной
     * выдаче Gemma 4 E2B на странице с врезками.
     */
    private static final String[] MODEL_COMMENTARY_MARKERS = {
            "предполагаемая замена",
            "вероятно, опечатка",
            "вероятно опечатка",
            "сохранено как есть",
            "если бы требовалось исправление",
            "ошибка распознавания в оригинале",
            "вот исправленный текст"
    };

    /**
     * Содержит ли ответ модели служебные пояснения вместо чистого текста.
     *
     * @param text ответ модели после постобработки
     */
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

    /**
     * Проверяются обе границы: выше {@link #MAX_ACCEPTABLE_LENGTH_RATIO} —
     * модель дописала (для коротких входов граница
     * {@link #MAX_ACCEPTABLE_LENGTH_RATIO_SHORT_INPUT}, а входы короче
     * {@link #MIN_INPUT_FOR_RATIO_CHECK} по верхней границе не проверяются);
     * ниже {@link #MIN_ACCEPTABLE_LENGTH_RATIO} — модель потеряла текст.
     */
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
