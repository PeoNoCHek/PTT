package com.example.ptt.textprocessing;

import android.util.Log;

import com.example.ptt.cache.LlmResponseCache;
import com.example.ptt.cache.PageResult;
import com.example.ptt.settings.SettingsActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Конвейер локальной обработки: загрузка модели, постраничная генерация,
 * объединение страниц. UI и хранение документа — в {@link Callback},
 * чтобы конвейер тестировался без Activity.
 *
 * <p>Схема «n + 1 вызовов»: модель грузится один раз, каждая страница —
 * отдельным вызовом со свежим контекстом, финальный вызов объединяет страницы.
 *
 * <p>Память: перед загрузкой модели {@link Callback#onBeforeModelLoad()},
 * чтобы освободить OCR-движок (2.5 ГБ модели + OCR не помещаются).
 * После работы — {@link Callback#onFinished}, можно вернуть OCR.
 */
public final class LocalTextProcessingRunner {

    private static final String TAG = "LocalLlmRunner";

    /**
     * Сколько сырых ответов держать в кэше. Документ на 45 страниц —
     * 45 записей за прогон; запас на несколько прогонов есть,
     * а бесконечно кэш не растёт.
     */
    private static final int MAX_CACHED_RESPONSES = 200;

    /**
     * Параметры прогона, прочитанные из настроек.
     */
    public static final class Settings {
        public final String systemPrompt;
        public final String mergePrompt;
        public final String inputMode;
        public final LiteRtLmInferenceEngine.BackendPreference backendPreference;
        public final LiteRtLmInferenceEngine.VisionBackendPreference visionBackendPreference;
        /**
         * Имя файла модели — часть ключа LLM-кэша: E2B и E4B дают разные
         * ответы, их кэши не должны пересекаться.
         */
        public final String modelName;

        /**
         * Такие страницы нельзя просто пропускать: OCR оставляет
         * 50–200 символов вместо страницы на 2000, и содержание теряется
         * целиком. Vision читает страницу по картинке и восстанавливает текст.
         */
        public final boolean autoVisionForBad;

        public Settings(
                String systemPrompt,
                String mergePrompt,
                String inputMode,
                LiteRtLmInferenceEngine.BackendPreference backendPreference,
                LiteRtLmInferenceEngine.VisionBackendPreference visionBackendPreference,
                String modelName,
                boolean autoVisionForBad
        ) {
            this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
            this.mergePrompt = mergePrompt == null ? "" : mergePrompt;
            this.inputMode = inputMode == null ? "" : inputMode;
            this.backendPreference = backendPreference == null
                    ? LiteRtLmInferenceEngine.BackendPreference.AUTO
                    : backendPreference;
            this.visionBackendPreference = visionBackendPreference == null
                    ? LiteRtLmInferenceEngine.VisionBackendPreference.CPU
                    : visionBackendPreference;
            this.modelName = modelName == null ? "" : modelName;
            this.autoVisionForBad = autoVisionForBad;
        }

        public Settings(
                String systemPrompt,
                String mergePrompt,
                String inputMode,
                LiteRtLmInferenceEngine.BackendPreference backendPreference,
                LiteRtLmInferenceEngine.VisionBackendPreference visionBackendPreference,
                String modelName
        ) {
            this(
                    systemPrompt,
                    mergePrompt,
                    inputMode,
                    backendPreference,
                    visionBackendPreference,
                    modelName,
                    true
            );
        }
    }

    /**
     * Обратные вызовы в UI-слой. Вызываются с фонового потока;
     * переключение на главный — ответственность реализации.
     */
    public interface Callback {

        void onBeforeModelLoad();

        void onModelLoading();

        void onModelLoaded(BackendLabel backendLabel);

        void onPageStarted(int pageNumber, int stepNumber, int totalSteps);

        void onMerging();

        void onFinished(LocalProcessingResult result);

        /**
         * Проверка актуальности прогона. Если вернуть {@code false},
         * конвейер прекращает работу и не вызывает {@link #onFinished}.
         */
        boolean isActive();
    }

    /**
     * Результат прогона: итоговый текст, отчёт и описание ошибки.
     */
    public static final class LocalProcessingResult {
        private final String rawText;
        private final String processedText;
        private final String error;
        private final String provider;
        private final String backend;
        private final LocalProcessingReport report;

        public LocalProcessingResult(
                String rawText,
                String processedText,
                String error,
                String provider,
                String backend,
                LocalProcessingReport report
        ) {
            this.rawText = rawText == null ? "" : rawText;
            this.processedText = processedText == null ? "" : processedText;
            this.error = error == null ? "" : error;
            this.provider = provider == null ? "" : provider;
            this.backend = backend == null ? "" : backend;
            this.report = report;
        }

        public String getRawText() {
            return rawText;
        }

        public String getProcessedText() {
            return processedText;
        }

        public String getError() {
            return error;
        }

        public boolean isFailed() {
            return !error.isEmpty();
        }

        public String getProvider() {
            return provider;
        }

        public String getBackend() {
            return backend;
        }

        public LocalProcessingReport getReport() {
            return report;
        }
    }

    /**
     * Поставщик изображений страницы в Base64 для vision-режима.
     */
    public interface ImageProvider {
        List<TextProcessingImage> imagesFor(PageResult page);

        /**
         * SHA-256 содержимого страницы — часть ключа LLM-кэша.
         * Если вернуть {@code null}, кэш для страницы не используется.
         */
        default String imageHashFor(PageResult page) {
            return null;
        }
    }

    private final ExecutorService executor;
    private final LocalModelStorage modelStorage;
    private final ImageProvider imageProvider;
    private final LlmResponseCache responseCache;
    private final Callback callback;

    public LocalTextProcessingRunner(
            ExecutorService executor,
            LocalModelStorage modelStorage,
            ImageProvider imageProvider,
            LlmResponseCache responseCache,
            Callback callback
    ) {
        this.executor = executor;
        this.modelStorage = modelStorage;
        this.imageProvider = imageProvider;
        this.responseCache = responseCache;
        this.callback = callback;
    }

    /**
     * Запускает обработку. Метод возвращает управление сразу;
     * работа идёт в переданном executor.
     *
     * @param rawText    исходный OCR-текст документа (для сохранения)
     * @param pages      все страницы документа
     * @param plan       какие страницы обрабатывать
     * @param parameters настройки прогона
     */
    public void start(
            String rawText,
            List<PageResult> pages,
            ProcessingPlan plan,
            Settings parameters
    ) {
        executor.execute(() -> run(rawText, pages, plan, parameters));
    }

    private void run(
            String rawText,
            List<PageResult> pages,
            ProcessingPlan plan,
            Settings parameters
    ) {
        LiteRtLmInferenceEngine engine = null;
        LocalLlmTextProcessor processor = null;
        LocalProcessingReport report = new LocalProcessingReport();
        String backend = "";
        long runStartedAt = System.currentTimeMillis();

        try {
            callback.onBeforeModelLoad();
            if (!callback.isActive()) {
                return;
            }

            engine = new LiteRtLmInferenceEngine(
                    modelStorage,
                    parameters.backendPreference,
                    parameters.visionBackendPreference
            );

            callback.onModelLoading();
            long loadStartedAt = System.currentTimeMillis();
            engine.initialize();
            long modelLoadMs = System.currentTimeMillis() - loadStartedAt;

            processor = new LocalLlmTextProcessor(engine);

            backend = engine.getBackendName();
            BackendLabel backendLabel = BackendLabel.of(
                    backend,
                    engine.getLastBackendError()
            );

            report.setBackend(backend);
            report.setVisionBackend(engine.getVisionBackendName());
            report.setModelLoadMs(modelLoadMs);
            report.setPrompt(parameters.systemPrompt);
            report.setInputMode(parameters.inputMode);
            report.setPlanSummary(plan.describe());

            callback.onModelLoaded(backendLabel);

            List<String> processedPages = processPages(
                    processor,
                    pages,
                    plan,
                    parameters,
                    report,
                    parameters.modelName
            );
            if (!callback.isActive()) {
                return;
            }

            String merged = mergeDocuments(
                    engine,
                    pages,
                    processedPages,
                    parameters.mergePrompt,
                    report
            );

            report.setTotalMs(System.currentTimeMillis() - runStartedAt);
            report.setRawModelOutput(merged);
            Log.i(TAG, "Локальная обработка: " + report.summarize());

            callback.onFinished(new LocalProcessingResult(
                    rawText,
                    merged,
                    "",
                    "local_llm:" + backend,
                    backend,
                    report
            ));
        } catch (Throwable error) {
            Log.e(TAG, "Локальная обработка не удалась", error);
            String message = error.getMessage() == null
                    ? error.getClass().getSimpleName()
                    : error.getMessage();
            report.setTotalMs(System.currentTimeMillis() - runStartedAt);
            report.setBackend(backend);
            callback.onFinished(new LocalProcessingResult(
                    rawText,
                    "",
                    message,
                    "local_llm",
                    backend,
                    report
            ));
        } finally {
            if (responseCache != null) {
                try {
                    responseCache.trim(MAX_CACHED_RESPONSES);
                } catch (Exception error) {
                    Log.w(TAG, "Не удалось ограничить кэш ответов", error);
                }
            }
            if (processor != null) {
                processor.release();
            } else if (engine != null) {
                engine.release();
            }
        }
    }

    private List<String> processPages(
            LocalLlmTextProcessor processor,
            List<PageResult> pages,
            ProcessingPlan plan,
            Settings parameters,
            LocalProcessingReport report,
            String modelName
    ) {
        List<String> processedPages = new ArrayList<>(
                Collections.nCopies(pages.size(), (String) null)
        );
        List<Integer> toProcess = plan.getPagesToProcess();
        int total = toProcess.size();

        for (int position = 0; position < total; position++) {
            if (!callback.isActive()) {
                return processedPages;
            }

            int pageIndex = toProcess.get(position);
            PageResult page = pages.get(pageIndex);
            String pageText = page.getText() == null ? "" : page.getText();
            int pageNumber = pageIndex + 1;

            callback.onPageStarted(pageNumber, position + 1, total);

            long stepStartedAt = System.currentTimeMillis();
            String processedPage = null;
            String stepError = "";

            // Оценка качества OCR: если текст разорван на обрывки
            // колонок, модель не исправит его по тексту — но страница
            // читаема по изображению.
            OcrQualityAssessor quality = OcrQualityAssessor.assess(pageText);
            boolean ocrFailed = !quality.shouldProcessWithModel();

            // Раньше BAD-страница пропускалась целиком, и пользователь
            // получал 50–200 символов вместо страницы на 2000.
            // Теперь она уходит в модель с изображением — либо
            // пропускается, если авто-подстановка отключена.
            if (ocrFailed && !parameters.autoVisionForBad) {
                Log.w(TAG, "Страница " + pageNumber
                        + ": OCR не справился, модель не запускается — "
                        + quality.describe());
                stepError = "страница пропущена: " + quality.getReason();
                report.addStep(new LocalProcessingReport.Step(
                        "Страница " + pageNumber,
                        pageText.length(),
                        pageText.length(),
                        LiteRtLmInferenceEngine.maxOutputTokensFor(pageText.length()),
                        System.currentTimeMillis() - stepStartedAt,
                        false,
                        stepError
                ));
                continue;
            }

            // Режим выбирается по странице, а не по документу.
            String pageInputMode = resolveInputMode(
                    parameters.inputMode,
                    ocrFailed
            );
            if (ocrFailed) {
                Log.i(TAG, "Страница " + pageNumber
                        + ": OCR не справился, отправляем с изображением");
            }

            try {
                String textForRequest = SettingsActivity.INPUT_IMAGES
                        .equals(pageInputMode)
                        ? ""
                        : pageText;
                List<TextProcessingImage> images =
                        SettingsActivity.INPUT_TEXT.equals(pageInputMode)
                                ? Collections.<TextProcessingImage>emptyList()
                                : imageProvider.imagesFor(page);

                if (SettingsActivity.INPUT_IMAGES.equals(pageInputMode)
                        && images.isEmpty()) {
                    throw new IllegalStateException(
                            "Не удалось подготовить изображение страницы"
                    );
                }

                // BAD-страница должна уйти с фото: без него нечего править.
                if (ocrFailed && images.isEmpty()) {
                    throw new IllegalStateException(
                            "Не удалось подготовить изображение страницы "
                                    + "с плохим OCR"
                    );
                }

                // Кэш сырых ответов модели: ключ включает только то,
                // что влияет на сам ответ (содержимое, промпт, режим, модель).
                // Фильтры в ключ не входят — они применяются ниже.
                // В ключ идёт ФАКТИЧЕСКИЙ режим страницы, а не
                // пользовательский: иначе кэш вернёт ответ, полученный
                // в другом режиме.
                String imageHash = imageProvider.imageHashFor(page);
                String cacheKey = imageHash == null
                        ? null
                        : LlmResponseCache.buildKey(
                                imageHash,
                                parameters.systemPrompt,
                                pageInputMode,
                                modelName
                        );

                String rawAnswer = null;
                boolean fromCache = false;

                if (cacheKey != null && responseCache != null) {
                    LlmResponseCache.CachedResponse cached =
                            responseCache.get(cacheKey);
                    if (cached != null) {
                        rawAnswer = cached.getRawResponse();
                        fromCache = true;
                        Log.i(TAG, "Страница " + pageNumber
                                + ": сырой ответ из кэша ("
                                + rawAnswer.length() + " символов)");
                    }
                }

                if (rawAnswer == null) {
                    long modelStartedAt = System.currentTimeMillis();
                    TextProcessingResult result = processor.processRaw(
                            new TextProcessingRequest(
                                    textForRequest,
                                    parameters.systemPrompt,
                                    images,
                                    pageText.length()
                            )
                    );
                    rawAnswer = result.getText();
                    long modelDuration = System.currentTimeMillis() - modelStartedAt;

                    if (cacheKey != null && responseCache != null) {
                        responseCache.put(
                                cacheKey,
                                page.getSourceUri(),
                                parameters.systemPrompt,
                                parameters.inputMode,
                                modelName,
                                rawAnswer,
                                modelDuration
                        );
                    }
                }

                // Постобработка применяется всегда — и для свежего ответа,
                // и для ответа из кэша. Поэтому смена фильтров не требует
                // повторного вызова модели.
                processedPage = LiteRtLmInferenceEngine.postProcess(rawAnswer);

                if (processedPage.trim().equals(pageText.trim())) {
                    Log.w(TAG, "Страница " + pageNumber
                            + ": модель вернула текст без изменений");
                }

                String rejectionReason = findRejectionReason(
                        pageText,
                        processedPage
                );

                // Мультимодальный ответ отклонён. На страницах со сложной
                // вёрсткой (врезки, цветные плашки) картинка провоцирует
                // модель комментировать макет вместо исправления текста.
                // Вторая попытка — в режиме «только текст»: там модель
                // не видит вёрстку и правит именно OCR-склейки.
                if (rejectionReason != null
                        && !SettingsActivity.INPUT_TEXT.equals(parameters.inputMode)) {
                    Log.w(TAG, "Страница " + pageNumber
                            + ": " + rejectionReason
                            + ", повтор в текстовом режиме");

                    TextProcessingResult fallback = processor.processRaw(
                            new TextProcessingRequest(
                                    pageText,
                                    parameters.systemPrompt,
                                    Collections.<TextProcessingImage>emptyList(),
                                    pageText.length()
                            )
                    );
                    String fallbackAnswer = fallback.getText();
                    String fallbackPage = LiteRtLmInferenceEngine.postProcess(
                            fallbackAnswer
                    );
                    String fallbackRejection = findRejectionReason(
                            pageText,
                            fallbackPage
                    );

                    if (fallbackRejection == null) {
                        Log.i(TAG, "Страница " + pageNumber
                                + ": текстовый повтор принят ("
                                + fallbackPage.length() + " символов)");
                        processedPage = fallbackPage;
                        stepError = "";
                    } else {
                        Log.w(TAG, "Страница " + pageNumber
                                + ": текстовый повтор тоже отклонён — "
                                + fallbackRejection);
                        stepError = "ответ отклонён: "
                                + (fromCache ? "из кэша, " : "")
                                + rejectionReason;
                        processedPage = null;
                    }
                } else if (rejectionReason != null) {
                    Log.w(TAG, "Страница " + pageNumber + ": " + rejectionReason);
                    stepError = "ответ отклонён: "
                            + (fromCache ? "из кэша, " : "")
                            + rejectionReason;
                    processedPage = null;
                }

                if (processedPage != null) {
                    processedPages.set(pageIndex, processedPage);
                }
            } catch (Exception error) {
                stepError = error.getMessage() == null
                        ? error.getClass().getSimpleName()
                        : error.getMessage();
                Log.w(TAG, "Страница " + pageNumber + " не обработана", error);
            } catch (Throwable fatal) {
                // OutOfMemoryError и прочие Error не ловятся через Exception:
                // без этой ветки страница молча подменялась бы исходным текстом.
                stepError = fatal.getClass().getSimpleName()
                        + (fatal.getMessage() == null ? "" : ": " + fatal.getMessage());
                Log.e(TAG, "Страница " + pageNumber
                        + ": критическая ошибка обработки", fatal);
            }

            int outputLength = processedPage == null
                    ? pageText.length()
                    : processedPage.length();
            report.addStep(new LocalProcessingReport.Step(
                    "Страница " + pageNumber,
                    pageText.length(),
                    outputLength,
                    LiteRtLmInferenceEngine.maxOutputTokensFor(pageText.length()),
                    System.currentTimeMillis() - stepStartedAt,
                    stepError.isEmpty()
                            && LocalProcessingReport.isLengthSuspicious(
                            pageText.length(),
                            outputLength
                    ),
                    stepError,
                    // Пометка в диагностике: страница ушла с изображением.
                    !SettingsActivity.INPUT_TEXT.equals(pageInputMode)
            ));
        }

        return processedPages;
    }

    /**
     * Настройка задаёт режим на весь документ, но страница с плохим OCR —
     * особый случай: текста почти нет, править нечего — уходит с изображением
     * независимо от выбора пользователя. Режим «только изображения» не меняется.
     *
     * @param userMode  режим из настроек
     * @param ocrFailed OCR не справился со страницей
     * @return фактический режим для этой страницы
     */
    public static String resolveInputMode(String userMode, boolean ocrFailed) {
        String mode = userMode == null ? SettingsActivity.INPUT_TEXT : userMode;
        if (!ocrFailed) {
            return mode;
        }
        if (SettingsActivity.INPUT_IMAGES.equals(mode)) {
            return mode;
        }
        return SettingsActivity.INPUT_TEXT_AND_IMAGES;
    }

    /**
     * Две независимые проверки: длина
     * ({@link LocalProcessingReport#shouldRejectAnswer}) и вставки рассуждений
     * ({@link LocalProcessingReport#containsModelCommentary}).
     *
     * @return причина отклонения или {@code null}, если ответ можно принять
     */
    private static String findRejectionReason(
            String pageText,
            String processedPage
    ) {
        if (processedPage == null) {
            return "пустой ответ";
        }
        if (LocalProcessingReport.shouldRejectAnswer(
                pageText.length(),
                processedPage.length()
        )) {
            return "длина " + pageText.length()
                    + " → " + processedPage.length();
        }
        if (LocalProcessingReport.containsModelCommentary(processedPage)) {
            return "модель вставила рассуждения";
        }
        return null;
    }

    /**
     * Финальный вызов (n+1): объединяет страницы отдельным промптом. Если
     * объединение не удалось, вернул неадекватный результат или корпус слишком
     * велик для лимита токенов — используется {@link ProcessingPlan#merge}.
     */
    private String mergeDocuments(
            LiteRtLmInferenceEngine engine,
            List<PageResult> pages,
            List<String> processedPages,
            String mergePrompt,
            LocalProcessingReport report
    ) {
        List<String> rawPages = new ArrayList<>(pages.size());
        for (PageResult page : pages) {
            rawPages.add(page.getText());
        }
        String merged = ProcessingPlan.merge(rawPages, processedPages);

        // Список размечен под все страницы документа, а обработаны
        // могут быть не все: режим «только сомнительные» оставляет
        // на месте пропущенных null. Проверять размер списка нельзя —
        // тогда объединение запустится для одной реально обработанной
        // страницы, получит в корпусе два пустых блока и вернёт текст
        // только одной, потеряв остальные.
        int processedCount = 0;
        for (String page : processedPages) {
            if (page != null && !page.trim().isEmpty()) {
                processedCount++;
            }
        }
        if (processedCount < 2) {
            return merged;
        }

        callback.onMerging();
        if (!callback.isActive()) {
            return merged;
        }

        List<String> pagesForMerge = new ArrayList<>(processedPages.size());
        for (String page : processedPages) {
            pagesForMerge.add(page == null ? "" : page);
        }

        StringBuilder document = new StringBuilder();
        int included = 0;
        for (String page : pagesForMerge) {
            if (page.trim().isEmpty()) {
                continue;
            }
            if (document.length() > 0) {
                document.append("\n\n");
            }
            included++;
            document.append("--- страница ").append(included).append(" ---\n");
            document.append(page.trim());
        }

        if (document.length() == 0) {
            return merged;
        }

        int inputLength = document.length();
        int tokenLimit = LiteRtLmInferenceEngine.maxOutputTokensFor(inputLength);

        // Если корпус заметно больше лимита ответа, объединение обрежет текст.
        if (inputLength > tokenLimit * 3 * 0.8) {
            Log.i(TAG, "Объединение пропущено: текст " + inputLength
                    + " символов больше безопасного порога");
            return merged;
        }

        long startedAt = System.currentTimeMillis();
        String answer = null;
        String mergeError = "";
        try {
            answer = engine.generate(mergePrompt, document.toString());
        } catch (Exception error) {
            mergeError = error.getMessage() == null
                    ? error.getClass().getSimpleName()
                    : error.getMessage();
            Log.w(TAG, "Объединение страниц не удалось", error);
        }

        int outputLength = answer == null ? 0 : answer.length();
        report.addStep(new LocalProcessingReport.Step(
                "Объединение страниц",
                inputLength,
                outputLength,
                tokenLimit,
                System.currentTimeMillis() - startedAt,
                mergeError.isEmpty()
                        && LocalProcessingReport.isLengthSuspicious(
                        inputLength,
                        outputLength
                ),
                mergeError
        ));

        if (answer == null || answer.trim().isEmpty()) {
            return merged;
        }
        if (LocalProcessingReport.isLengthSuspicious(inputLength, outputLength)) {
            Log.w(TAG, "Объединение отклонено: " + inputLength
                    + " → " + outputLength + " символов");
            return merged;
        }

        Log.i(TAG, "Объединение выполнено: " + inputLength
                + " → " + outputLength + " символов");
        return answer;
    }
}
