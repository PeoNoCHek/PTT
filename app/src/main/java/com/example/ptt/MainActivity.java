package com.example.ptt;

import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import com.example.ptt.cache.Document;
import com.example.ptt.cache.LlmResponseCache;
import com.example.ptt.cache.OcrCacheManager;
import com.example.ptt.cache.PageResult;
import com.example.ptt.cache.StorageManager;
import com.example.ptt.history.DiagnosticsActivity;
import com.example.ptt.history.RecentDocumentsActivity;
import com.example.ptt.ocr.OcrEngine;
import com.example.ptt.ocr.OcrErrorReport;
import com.example.ptt.ocr.OcrLoadException;
import com.example.ptt.ocr.OcrPageResult;
import com.example.ptt.ocr.OcrPipeline;
import com.example.ptt.ocr.PaddleOcrBridge;
import com.example.ptt.settings.SettingsActivity;
import com.example.ptt.settings.SecureApiKeyStore;
import com.example.ptt.textprocessing.ApiTextProcessor;
import com.example.ptt.textprocessing.BackendLabel;
import com.example.ptt.textprocessing.LiteRtLmInferenceEngine;
import com.example.ptt.textprocessing.LocalModelStorage;
import com.example.ptt.textprocessing.LocalProcessingReport;
import com.example.ptt.textprocessing.LocalTextProcessingRunner;
import com.example.ptt.textprocessing.PageJoinFilter;
import com.example.ptt.textprocessing.ProcessingPlan;
import com.example.ptt.textprocessing.TextProcessingRequest;
import com.example.ptt.textprocessing.TextProcessingResult;
import com.example.ptt.textprocessing.TextProcessingImage;
import com.example.ptt.util.SystemBars;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import android.util.Base64;

import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "OCR";

    private ActivityResultLauncher<String[]> imagePicker;
    private OcrEngine ocrEngine;
    private Button uniteButton;
    private TextView statusText;
    private TextView resultText;
    private View resultScroll;
    private Button recentButton;
    private Button settingsButton;
    private Button diagnosticsButton;
    private ExecutorService imageExecutor;
    private ExecutorService textProcessingExecutor;
    private ExecutorService storageExecutor;
    private StorageManager storageManager;
    private OcrCacheManager ocrCacheManager;
    private LlmResponseCache llmResponseCache;
    private Document currentDocument;
    private List<PageResult> pageResults;
    private boolean ready;
    private boolean processing;
    private long processingGeneration;
    private final Map<String, String> imageSHA256 = new ConcurrentHashMap<>();
    private BackendLabel currentBackend = BackendLabel.NONE;
    private String lastOcrErrorReport = "";
    private String lastDiagnosticsReport = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        SystemBars.apply(this);

        uniteButton = findViewById(R.id.uniteButton);
        statusText = findViewById(R.id.statusText);
        resultText = findViewById(R.id.resultText);
        resultScroll = findViewById(R.id.resultScroll);
        recentButton = findViewById(R.id.recentButton);
        settingsButton = findViewById(R.id.settingsButton);
        diagnosticsButton = findViewById(R.id.diagnosticsButton);

        imageExecutor = Executors.newSingleThreadExecutor();
        textProcessingExecutor = Executors.newCachedThreadPool();
        // Очередь записи в БД: страницы пишутся по одной, без гонки за одни и те же строки.
        storageExecutor = Executors.newSingleThreadExecutor();
        storageManager = new StorageManager(this);
        ocrCacheManager = new OcrCacheManager(this);
        llmResponseCache = new LlmResponseCache(this);
        uniteButton.setEnabled(false);

        imagePicker = registerForActivityResult(
                new ActivityResultContracts.OpenMultipleDocuments(),
                uris -> {
                    if (uris == null || uris.isEmpty()) {
                        return;
                    }
                    processPages(uris);
                }
        );

        uniteButton.setOnClickListener(v -> imagePicker.launch(new String[]{"image/*"}));
        recentButton.setOnClickListener(v ->
                startActivity(new Intent(this, RecentDocumentsActivity.class))
        );
        settingsButton.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class))
        );
        diagnosticsButton.setOnClickListener(v -> openDiagnostics());

        ocrEngine = new PaddleOcrBridge(this);
        ocrEngine.initialize(new OcrEngine.ReadyCallback() {
            @Override
            public void onReady() {
                ready = true;
                uniteButton.setEnabled(true);
                statusText.setText("OCR-модель готова");
            }

            @Override
            public void onError(Throwable error) {
                ready = false;
                uniteButton.setEnabled(false);
                showOcrError(error);
                Log.e(TAG, "OCR initialization failed", error);
            }
        });
    }

    private void showOcrError(Throwable error) {
        String report = error instanceof OcrLoadException
                ? ((OcrLoadException) error).getReport()
                : OcrErrorReport.describe(error, this);

        Throwable cause = error instanceof OcrLoadException && error.getCause() != null
                ? error.getCause()
                : error;
        String code = OcrErrorReport.classify(cause);

        statusText.setText("Ошибка OCR " + code + ". Подробности ниже");
        resultText.setText(report);
        resultText.setTextIsSelectable(true);
        resultScroll.setVisibility(View.VISIBLE);

        diagnosticsButton.setVisibility(View.VISIBLE);

        lastOcrErrorReport = report;
    }

    private void openDiagnostics() {
        Intent intent = new Intent(this, DiagnosticsActivity.class);
        intent.putExtra(DiagnosticsActivity.EXTRA_REPORT, buildDiagnosticsReport());
        startActivity(intent);
    }

    private String buildDiagnosticsReport() {
        if (lastOcrErrorReport.isEmpty()) {
            return lastDiagnosticsReport;
        }

        StringBuilder report = new StringBuilder()
                .append("Сбой загрузки OCR\n\n")
                .append(lastOcrErrorReport);
        if (!lastDiagnosticsReport.isEmpty()) {
            report.append("\n\nПоследний прогон LLM \n\n")
                    .append(lastDiagnosticsReport);
        }
        return report.toString();
    }

    private void processPages(List<Uri> uris) {
        if (!ready || processing) {
            return;
        }

        processing = true;
        processingGeneration++;
        long generation = processingGeneration;
        uniteButton.setEnabled(false);
        resultScroll.setVisibility(View.GONE);
        statusText.setText("Распознавание страниц...");

        String title = "Документ " + new SimpleDateFormat(
                "dd.MM.yyyy HH:mm",
                Locale.getDefault()
        ).format(new Date());
        currentDocument = Document.create(title);
        storageManager.insertDocument(currentDocument);

        pageResults = new ArrayList<>();
        for (int i = 0; i < uris.size(); i++) {
            PageResult pendingPage = PageResult.pending(i, uris.get(i).toString());
            pageResults.add(pendingPage);
            storageManager.savePageResult(currentDocument.getId(), pendingPage);
        }

        OcrPipeline pipeline = new OcrPipeline(
                this,
                ocrEngine,
                ocrCacheManager,
                imageExecutor,
                createPipelineStorage()
        );
        pipeline.start(uris, pageResults, createPipelineListener(generation));
    }

    // Сохраняет документ и кэш OCR в фоне, не блокируя главный поток.
    private OcrPipeline.Storage createPipelineStorage() {
        return new OcrPipeline.Storage() {
            @Override
            public void savePage(PageResult page) {
                savePageInBackground(page);
            }

            @Override
            public void saveCache(
                    String imageHash,
                    String sourceUri,
                    OcrPageResult source,
                    String text
            ) {
                saveCacheInBackground(
                        imageHash,
                        sourceUri,
                        text,
                        source.getAverageConfidence(),
                        source.getRecognizedLineCount(),
                        source.getProcessingTimeMs(),
                        source.getMinimumConfidence(),
                        source.getLowConfidenceLineCount()
                );
            }

            @Override
            public void noteImageHash(String sourceUri, String imageHash) {
                if (sourceUri != null && imageHash != null) {
                    imageSHA256.put(sourceUri, imageHash);
                }
            }
        };
    }

     //Переводит события конвейера OCR в статусную строку и по завершении
     //запускает обработку текста.

    private OcrPipeline.Listener createPipelineListener(long generation) {
        return new OcrPipeline.Listener() {
            @Override
            public void onPageStarted(int pageIndex, int totalPages) {
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Распознавание страницы "
                                + (pageIndex + 1) + " из " + totalPages);
                    }
                });
            }

            @Override
            public void onPageFromCache(int pageIndex, int totalPages) {
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Страница " + (pageIndex + 1)
                                + " из " + totalPages
                                + ": результат из кэша");
                    }
                });
            }

            @Override
            public void onPageRecognized(int pageIndex, int totalPages) {
            }

            @Override
            public void onPageFailed(
                    int pageIndex,
                    int totalPages,
                    String error
            ) {
                Log.w(TAG, "Страница " + (pageIndex + 1)
                        + " не распознана: " + error);
            }

            @Override
            public void onCompleted(List<PageResult> pages) {
                runOnUiThread(() -> {
                    if (!isProcessingGenerationValid(generation)) {
                        return;
                    }
                    List<String> documentText = new ArrayList<>();
                    for (PageResult page : pages) {
                        if (page.isCompleted()
                                && !page.getText().isEmpty()) {
                            documentText.add(page.getText());
                        }
                    }
                    finishProcessing(documentText, pages, generation);
                });
            }

            @Override
            public boolean isActive() {
                return isProcessingGenerationValid(generation);
            }
        };
    }


    // Сохраняет страницу через очередь записи в БД.
    private void savePageInBackground(PageResult page) {
        String documentId = currentDocument == null
                ? null
                : currentDocument.getId();
        if (documentId == null) {
            return;
        }
        storageExecutor.execute(() -> {
            try {
                storageManager.savePageResult(documentId, page);
            } catch (Exception error) {
                Log.e(TAG, "Не удалось сохранить страницу "
                        + (page.getPageIndex() + 1), error);
            }
        });
    }

    //Сохраняет результат OCR в кэш через очередь записи в БД.
    private void saveCacheInBackground(
            String imageHash,
            String sourceUri,
            String text,
            float averageConfidence,
            int recognizedLineCount,
            long processingTimeMs,
            float minimumConfidence,
            int lowConfidenceLineCount
    ) {
        String detector = SettingsActivity.readDetector(this);
        storageExecutor.execute(() -> {
            try {
                ocrCacheManager.saveCachedResult(
                        imageHash,
                        sourceUri,
                        text,
                        averageConfidence,
                        recognizedLineCount,
                        processingTimeMs,
                        minimumConfidence,
                        lowConfidenceLineCount,
                        detector
                );
            } catch (Exception error) {
                Log.e(TAG, "Не удалось сохранить OCR-кэш", error);
            }
        });
    }

    private String calculateImageHash(Uri uri) {
        String known = imageSHA256.get(uri.toString());
        if (known != null) {
            return known;
        }
        try (InputStream stream =
                     getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                return null;
            }

            MessageDigest digest =
                    MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = stream.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }

            byte[] hash = digest.digest();
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                result.append(String.format(Locale.US, "%02x", value & 0xff));
            }
            String value = result.toString();
            imageSHA256.put(uri.toString(), value);
            return value;
        } catch (Exception error) {
            Log.w(TAG, "Не удалось вычислить хеш изображения", error);
            return null;
        }
    }

    private List<TextProcessingImage> buildBase64Images(
            List<PageResult> pages
    ) {
        List<TextProcessingImage> images = new ArrayList<>();

        OcrPipeline imageDecoder = new OcrPipeline(
                this,
                ocrEngine,
                ocrCacheManager,
                imageExecutor,
                createPipelineStorage()
        );

        for (PageResult page : pages) {
            if (page.getSourceUri().isEmpty()) {
                continue;
            }

            Uri uri = Uri.parse(page.getSourceUri());
            Bitmap bitmap = imageDecoder.decodeBitmap(uri);
            if (bitmap == null) {
                continue;
            }

            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output);
                String base64 = Base64.encodeToString(
                        output.toByteArray(),
                        Base64.NO_WRAP
                );
                images.add(new TextProcessingImage(
                        page.getPageIndex(),
                        "image/jpeg",
                        base64
                ));
            } finally {
                bitmap.recycle();
            }
        }

        return images;
    }

    private boolean isProcessingGenerationValid(long generation) {
        return !isDestroyed()
                && !isFinishing()
                && processing
                && processingGeneration == generation;
    }

    private void finishProcessing(
            List<String> documentText,
            List<PageResult> savedPages,
            long generation
    ) {
        uniteButton.setEnabled(ready);

        int completedCount = 0;
        for (PageResult page : savedPages) {
            if (page.isCompleted()) {
                completedCount++;
            }
        }

        Document.Status documentStatus;
        if (completedCount == 0) {
            documentStatus = Document.Status.FAILED;
        } else if (completedCount == savedPages.size()) {
            documentStatus = Document.Status.COMPLETED;
        } else {
            documentStatus = Document.Status.PARTIALLY_COMPLETED;
        }

        currentDocument = currentDocument.copyWith(
                System.currentTimeMillis(),
                documentStatus,
                savedPages
        );

        if (documentText.isEmpty()) {
            currentDocument = currentDocument.copyWithTextProcessing(
                    System.currentTimeMillis(),
                    "",
                    "",
                    Document.TextProcessingStatus.NOT_REQUESTED,
                    "",
                    "Текст OCR пуст",
                    savedPages
            );
            storageManager.saveDocument(currentDocument);
            processing = false;
            statusText.setText("Текст на выбранных страницах не найден");
            resultText.setText("");
            resultScroll.setVisibility(View.GONE);
            return;
        }

        // Связываем страницы до сохранения rawText: без этого в базе
        // остаются технические разрывы (недописанные слова, номера
        // страниц), а просмотрщик показывает несвязанный текст.
        String rawText = PageJoinFilter.join(documentText);
        processDocumentText(rawText, savedPages, generation);
    }

    private void processDocumentText(
            String rawText,
            List<PageResult> savedPages,
            long generation
    ) {
        SharedPreferences preferences = getSharedPreferences(
                SettingsActivity.PREFS_NAME,
                MODE_PRIVATE
        );
        String mode = preferences.getString(
                SettingsActivity.KEY_TEXT_PROCESSING_MODE,
                SettingsActivity.MODE_SUSPICIOUS
        );


        ProcessingPlan plan = ProcessingPlan.create(savedPages, mode);
        Log.i(TAG, "План обработки: " + plan.describe());
        if (!plan.hasWork()) {
            finishWithoutProcessing(
                    rawText,
                    savedPages,
                    plan.describe()
            );
            return;
        }

        String provider = preferences.getString(
                SettingsActivity.KEY_PROVIDER,
                SettingsActivity.PROVIDER_LOCAL
        );
        if (!SettingsActivity.PROVIDER_API.equals(provider)) {
            processWithLocalModel(rawText, savedPages, generation, plan);
            return;
        }

        currentDocument = currentDocument.copyWithTextProcessing(
                System.currentTimeMillis(),
                rawText,
                "",
                Document.TextProcessingStatus.PENDING,
                "",
                "",
                savedPages
        );
        storageManager.saveDocument(currentDocument);

        statusText.setText("Обработка текста: " + plan.describe());
        String endpoint = preferences.getString(SettingsActivity.KEY_API_ENDPOINT, "");
        String model = preferences.getString(SettingsActivity.KEY_API_MODEL, "");
        String standardPrompt = preferences.getString(
                SettingsActivity.KEY_STANDARD_PROMPT,
                SettingsActivity.DEFAULT_STANDARD_PROMPT
        );
        String extraPrompt = preferences.getString(SettingsActivity.KEY_EXTRA_PROMPT, "");
        String inputMode = preferences.getString(
                SettingsActivity.KEY_INPUT_MODE,
                SettingsActivity.INPUT_TEXT
        );
        String systemPrompt = standardPrompt;
        if (!extraPrompt.isEmpty()) {
            systemPrompt += "\nДополнительные требования: " + extraPrompt;
        }

        final String finalSystemPrompt = systemPrompt;
        textProcessingExecutor.execute(() -> {
            try {
                SecureApiKeyStore keyStore = new SecureApiKeyStore(this);
                String apiKey = keyStore.load();
                ApiTextProcessor baseProcessor = new ApiTextProcessor(
                        endpoint,
                        apiKey,
                        model
                );
                processPagesInParallel(
                        baseProcessor,
                        savedPages,
                        finalSystemPrompt,
                        inputMode,
                        rawText,
                        generation,
                        plan
                );

            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isProcessingGenerationValid(generation)) {
                        return;
                    }
                    String message = error.getMessage() == null
                            ? error.getClass().getSimpleName()
                            : error.getMessage();
                    currentDocument = currentDocument.copyWithTextProcessing(
                            System.currentTimeMillis(),
                            rawText,
                            "",
                            Document.TextProcessingStatus.FAILED,
                            "api:" + model,
                            message,
                            savedPages
                    );
                    storageManager.saveDocument(currentDocument);
                    processing = false;
                    uniteButton.setEnabled(ready);
                    statusText.setText("Ошибка обработки текста. Показан исходный OCR-текст");
                    resultText.setText(rawText);
                    resultScroll.setVisibility(View.VISIBLE);
                });
            }
        });
    }


    private void finishWithoutProcessing(
            String rawText,
            List<PageResult> savedPages,
            String reason
    ) {
        currentDocument = currentDocument.copyWithTextProcessing(
                System.currentTimeMillis(),
                rawText,
                "",
                Document.TextProcessingStatus.NOT_REQUESTED,
                "",
                "",
                savedPages
        );
        storageManager.saveDocument(currentDocument);
        processing = false;
        uniteButton.setEnabled(ready);
        statusText.setText("Распознавание завершено: " + reason);
        resultText.setText(rawText);
        resultScroll.setVisibility(View.VISIBLE);
    }

    private static LiteRtLmInferenceEngine.BackendPreference resolveBackendPreference(
            String setting
    ) {
        if (SettingsActivity.LOCAL_BACKEND_GPU.equals(setting)) {
            return LiteRtLmInferenceEngine.BackendPreference.GPU;
        }
        if (SettingsActivity.LOCAL_BACKEND_CPU.equals(setting)) {
            return LiteRtLmInferenceEngine.BackendPreference.CPU;
        }
        return LiteRtLmInferenceEngine.BackendPreference.AUTO;
    }

    private static LiteRtLmInferenceEngine.VisionBackendPreference
    resolveVisionBackendPreference(String setting) {
        if (SettingsActivity.VISION_BACKEND_FOLLOW_MAIN.equals(setting)) {
            return LiteRtLmInferenceEngine.VisionBackendPreference.FOLLOW_MAIN;
        }
        return LiteRtLmInferenceEngine.VisionBackendPreference.CPU;
    }

    private void processWithLocalModel(
            String rawText,
            List<PageResult> savedPages,
            long generation,
            ProcessingPlan plan
    ) {
        currentDocument = currentDocument.copyWithTextProcessing(
                System.currentTimeMillis(),
                rawText,
                "",
                Document.TextProcessingStatus.PENDING,
                "local_llm",
                "",
                savedPages
        );
        storageManager.saveDocument(currentDocument);

        // Новый прогон: данные прошлого в статусах больше не нужны.
        currentBackend = BackendLabel.NONE;

        statusText.setText("Подготовка локальной модели...");

        LocalTextProcessingRunner.Settings parameters =
                readLocalProcessingSettings();

        LocalTextProcessingRunner runner = new LocalTextProcessingRunner(
                textProcessingExecutor,
                new LocalModelStorage(this),
                new LocalTextProcessingRunner.ImageProvider() {
                    @Override
                    public List<TextProcessingImage> imagesFor(PageResult page) {
                        return buildBase64Images(Collections.singletonList(page));
                    }

                    @Override
                    public String imageHashFor(PageResult page) {
                        return calculateImageHash(Uri.parse(page.getSourceUri()));
                    }
                },
                llmResponseCache,
                createLocalProcessingCallback(savedPages, generation)
        );
        runner.start(rawText, savedPages, plan, parameters);
    }

    private LocalTextProcessingRunner.Settings readLocalProcessingSettings() {
        SharedPreferences preferences = getSharedPreferences(
                SettingsActivity.PREFS_NAME,
                MODE_PRIVATE
        );
        String standardPrompt = preferences.getString(
                SettingsActivity.KEY_STANDARD_PROMPT,
                SettingsActivity.DEFAULT_STANDARD_PROMPT
        );
        String mergePrompt = preferences.getString(
                SettingsActivity.KEY_MERGE_PROMPT,
                SettingsActivity.DEFAULT_MERGE_PROMPT
        );
        String extraPrompt = preferences.getString(SettingsActivity.KEY_EXTRA_PROMPT, "");
        String inputMode = preferences.getString(
                SettingsActivity.KEY_INPUT_MODE,
                SettingsActivity.INPUT_TEXT
        );
        boolean autoVisionForBad = preferences.getBoolean(
                SettingsActivity.KEY_AUTO_VISION_FOR_BAD,
                SettingsActivity.DEFAULT_AUTO_VISION_FOR_BAD
        );
        String backendSetting = preferences.getString(
                SettingsActivity.KEY_LOCAL_BACKEND,
                SettingsActivity.DEFAULT_LOCAL_BACKEND
        );
        String visionBackendSetting = preferences.getString(
                SettingsActivity.KEY_VISION_BACKEND,
                SettingsActivity.DEFAULT_VISION_BACKEND
        );

        String systemPrompt = standardPrompt;
        if (!extraPrompt.isEmpty()) {
            systemPrompt += "\nДополнительные требования: " + extraPrompt;
        }

        return new LocalTextProcessingRunner.Settings(
                systemPrompt,
                mergePrompt,
                inputMode,
                resolveBackendPreference(backendSetting),
                resolveVisionBackendPreference(visionBackendSetting),
                modelName(),
                autoVisionForBad
        );
    }


     //Имя модели входит в ключ LLM-кэша: E2B и E4B дают разные ответы,
     //их результаты не должны смешиваться.
    private String modelName() {
        File model = new LocalModelStorage(this).findModel();
        return model == null ? "" : model.getName();
    }

    private LocalTextProcessingRunner.Callback createLocalProcessingCallback(
            List<PageResult> savedPages,
            long generation
    ) {
        return new LocalTextProcessingRunner.Callback() {
            @Override
            public void onBeforeModelLoad() {
                // OCR-модель мешает: освобождаем память под 2.5 ГБ LLM.
                // После release() экземпляр PaddleOcrBridge непригоден
                // (его корутина-скоуп отменён навсегда), поэтому ссылку
                // обнуляем — restoreOcrEngine() создаст новый.
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation) && ocrEngine != null) {
                        ocrEngine.release();
                        ocrEngine = null;
                        ready = false;
                    }
                });
            }

            @Override
            public void onModelLoading() {
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Загрузка модели в память...");
                    }
                });
            }

            @Override
            public void onModelLoaded(BackendLabel backend) {
                currentBackend = backend;
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Модель готова" + currentBackend.brackets());
                    }
                });
            }

            @Override
            public void onPageStarted(int pageNumber, int stepNumber, int totalSteps) {
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Обработка страницы "
                                + pageNumber + " (" + stepNumber + " из "
                                + totalSteps + currentBackend.commaSeparated() + ")");
                    }
                });
            }

            @Override
            public void onMerging() {
                runOnUiThread(() -> {
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Объединение страниц..."
                                + currentBackend.brackets());
                    }
                });
            }

            @Override
            public void onFinished(LocalTextProcessingRunner.LocalProcessingResult result) {
                runOnUiThread(() -> {
                    if (!isProcessingGenerationValid(generation)) {
                        return;
                    }
                    applyLocalProcessingResult(result, savedPages);
                });
                restoreOcrEngine(generation);
            }

            @Override
            public boolean isActive() {
                return isProcessingGenerationValid(generation);
            }
        };
    }

    private void applyLocalProcessingResult(
            LocalTextProcessingRunner.LocalProcessingResult result,
            List<PageResult> savedPages
    ) {
        if (result.getReport() != null) {
            lastDiagnosticsReport = result.getReport().describeAll();
            diagnosticsButton.setVisibility(View.VISIBLE);
        }

        boolean failed = result.isFailed();
        currentDocument = currentDocument.copyWithTextProcessing(
                System.currentTimeMillis(),
                result.getRawText(),
                failed ? "" : result.getProcessedText(),
                failed
                        ? Document.TextProcessingStatus.FAILED
                        : Document.TextProcessingStatus.COMPLETED,
                result.getProvider(),
                failed ? result.getError() : "",
                savedPages
        );
        storageManager.saveDocument(currentDocument);

        processing = false;
        uniteButton.setEnabled(ready);

        if (failed) {
            statusText.setText("Ошибка локальной модели. Показан исходный OCR-текст");
            resultText.setText(result.getRawText());
        } else {
            statusText.setText("OCR и обработка текста завершены");
            resultText.setText(result.getProcessedText());
        }
        resultScroll.setVisibility(View.VISIBLE);
    }

    private void restoreOcrEngine(long generation) {
        if (!isProcessingGenerationValid(generation)) {
            return;
        }

        if (ready && ocrEngine != null) {
            return;
        }

        runOnUiThread(() -> statusText.setText("Перезагрузка OCR-модели..."));

        if (ocrEngine == null) {
            ocrEngine = new PaddleOcrBridge(this);
        }

        final OcrEngine engineToInitialize = ocrEngine;
        engineToInitialize.initialize(new OcrEngine.ReadyCallback() {
            @Override
            public void onReady() {
                runOnUiThread(() -> {
                    ready = true;
                    uniteButton.setEnabled(true);
                    if (isProcessingGenerationValid(generation)) {
                        statusText.setText("Готово. Можно выбрать новые изображения");
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                Log.e(TAG, "Не удалось перезагрузить OCR", error);
                runOnUiThread(() -> {
                    // Сбрасываем ссылку, чтобы следующая попытка создала новый экземпляр.
                    if (ocrEngine == engineToInitialize) {
                        ocrEngine = null;
                    }
                    ready = false;
                    uniteButton.setEnabled(false);
                    showOcrError(error);
                });
            }
        });
    }

    /** Обрабатывает страницы через API параллельно и показывает итог. */
    private void processPagesInParallel(
            ApiTextProcessor processor,
            List<PageResult> pages,
            String systemPrompt,
            String inputMode,
            String rawText,
            long generation,
            ProcessingPlan plan
    ) {
        if (pages.isEmpty()) {
            return;
        }

        SharedPreferences preferences = getSharedPreferences(
                SettingsActivity.PREFS_NAME,
                MODE_PRIVATE
        );
        int concurrentRequests = preferences.getInt(
                SettingsActivity.KEY_API_CONCURRENT_REQUESTS,
                SettingsActivity.DEFAULT_API_CONCURRENT_REQUESTS
        );
        concurrentRequests = Math.max(1, Math.min(6, concurrentRequests));
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(concurrentRequests, plan.getProcessCount())
        );

        // null у пропущенной страницы: при склейке подставится исходный OCR-текст.
        String[] processedText = new String[pages.size()];
        List<Integer> toProcess = plan.getPagesToProcess();
        AtomicInteger failedCount = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(toProcess.size());

        for (int pageIndex : toProcess) {
            PageResult page = pages.get(pageIndex);
            pool.execute(() -> {
                try {
                    if (!isProcessingGenerationValid(generation)) {
                        return;
                    }

                    List<TextProcessingImage> images =
                            SettingsActivity.INPUT_TEXT.equals(inputMode)
                                    ? Collections.emptyList()
                                    : buildBase64Images(Collections.singletonList(page));
                    String textForProcessing = SettingsActivity.INPUT_IMAGES.equals(inputMode)
                            ? ""
                            : page.getText();

                    TextProcessingResult result = processor.process(
                            new TextProcessingRequest(textForProcessing, systemPrompt, images)
                    );
                    processedText[page.getPageIndex()] = result.getText();
                } catch (Exception error) {
                    failedCount.incrementAndGet();
                    Log.w(TAG, "API: страница "
                            + (page.getPageIndex() + 1) + " не обработана", error);
                } finally {
                    latch.countDown();
                }
            });
        }

        pool.shutdown();
        try {
            latch.await();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            failedCount.incrementAndGet();
        }

        List<String> rawPages = new ArrayList<>(pages.size());
        for (PageResult page : pages) {
            rawPages.add(page.getText());
        }
        String combined = ProcessingPlan.merge(
                rawPages,
                new ArrayList<>(Arrays.asList(processedText))
        );

        runOnUiThread(() -> {
            if (!isProcessingGenerationValid(generation)) {
                return;
            }

            int attempted = plan.getProcessCount();
            Document.TextProcessingStatus status =
                    failedCount.get() == 0
                            ? Document.TextProcessingStatus.COMPLETED
                            : (failedCount.get() >= attempted
                                    ? Document.TextProcessingStatus.FAILED
                                    : Document.TextProcessingStatus.PARTIALLY_COMPLETED);

            currentDocument = currentDocument.copyWithTextProcessing(
                    System.currentTimeMillis(),
                    rawText,
                    combined,
                    status,
                    "api",
                    failedCount.get() == 0
                            ? ""
                            : "Не обработано страниц: " + failedCount.get(),
                    pages
            );
            storageManager.saveDocument(currentDocument);
            processing = false;
            uniteButton.setEnabled(ready);
            statusText.setText(
                    "OCR и обработка текста завершены"
                            + (failedCount.get() > 0
                            ? " с ошибками на " + failedCount.get() + " стр."
                            : "")
            );
            resultText.setText(combined);
            resultScroll.setVisibility(View.VISIBLE);
        });
    }

    @Override
    protected void onDestroy() {
        processingGeneration++;
        if (processing && currentDocument != null && storageManager != null) {
            storageManager.updateDocumentStatus(
                    currentDocument.getId(),
                    Document.Status.FAILED,
                    System.currentTimeMillis()
            );
        }
        processing = false;

        if (ocrEngine != null) {
            ocrEngine.release();
        }
        if (storageManager != null) {
            storageManager.close();
        }
        if (ocrCacheManager != null) {
            ocrCacheManager.close();
        }
        if (imageExecutor != null) {
            imageExecutor.shutdownNow();
        }
        if (textProcessingExecutor != null) {
            textProcessingExecutor.shutdownNow();
        }
        if (storageExecutor != null) {
            // Не прерываем запись: shutdown() дописывает очередь,
            // shutdownNow() мог бы испортить сохраняемую страницу.
            storageExecutor.shutdown();
        }
        super.onDestroy();
    }
}
