package com.example.ptt.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.example.ptt.R;
import com.example.ptt.cache.LlmResponseCache;
import com.example.ptt.cache.OcrCacheManager;
import com.example.ptt.textprocessing.LiteRtLmInferenceEngine;
import com.example.ptt.textprocessing.LocalModelStorage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SettingsActivity extends AppCompatActivity {

    public static final String PREFS_NAME = "text_processing_settings";
    public static final String PROVIDER_LOCAL = "local";
    public static final String PROVIDER_API = "api";
    public static final String KEY_PROVIDER = "provider";
    public static final String KEY_API_ENDPOINT = "api_endpoint";
    public static final String KEY_API_KEY = "api_key";
    public static final String KEY_API_MODEL = "api_model";
    private static final String KEY_API_MODELS = "api_models";
    public static final String KEY_TEXT_PROCESSING_MODE = "text_processing_mode";

    /**
     * На плотном тексте учебника Surya даёт CER 10.74 % против 26.15 % у Paddle,
     * но на страницах с формулами теряет до 75 % строк — поэтому выбор за пользователем.
     */
    public static final String KEY_DETECTOR = "ocr_detector";

    public static final String DETECTOR_PADDLE = "paddle";
    public static final String DETECTOR_SURYA = "surya";
    public static final String DETECTOR_HYBRID = "hybrid";

    /**
     * Возвращает одно из значений {@code DETECTOR_*}. По умолчанию Surya:
     * он точнее на обычном тексте, формулы встречаются реже.
     */
    private String selectedDetector() {
        int id = detectorGroup.getCheckedRadioButtonId();
        if (id == R.id.detectorPaddleRadio) {
            return DETECTOR_PADDLE;
        }
        if (id == R.id.detectorHybridRadio) {
            return DETECTOR_HYBRID;
        }
        return DETECTOR_SURYA;
    }

    public static String readDetector(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(
                PREFS_NAME,
                Context.MODE_PRIVATE
        );
        String value = preferences.getString(KEY_DETECTOR, DETECTOR_SURYA);
        if (DETECTOR_PADDLE.equals(value) || DETECTOR_HYBRID.equals(value)) {
            return value;
        }
        return DETECTOR_SURYA;
    }


    public static final String KEY_STANDARD_PROMPT = "standard_prompt";
    public static final String KEY_MERGE_PROMPT = "merge_prompt";
    public static final String KEY_EXTRA_PROMPT = "extra_prompt";
    /** Версия набора промптов по умолчанию; при смене применяется новый текст. */
    public static final String KEY_PROMPTS_VERSION = "prompts_version";
    public static final int PROMPTS_VERSION = 6;
    public static final String KEY_INPUT_MODE = "text_processing_input_mode";

    /**
     * По умолчанию включено: без этого страница с оценкой {@code BAD}
     * пропускается целиком, и пользователь получает 50–200 символов
     * вместо страницы на 2000.
     */
    public static final String KEY_AUTO_VISION_FOR_BAD = "auto_vision_for_bad";
    public static final boolean DEFAULT_AUTO_VISION_FOR_BAD = true;
    public static final String KEY_API_CONCURRENT_REQUESTS = "api_concurrent_requests";
    public static final String KEY_LOCAL_BACKEND = "local_backend";
    public static final String KEY_VISION_BACKEND = "vision_backend";
    public static final String LOCAL_BACKEND_AUTO = "auto";
    public static final String LOCAL_BACKEND_GPU = "gpu";
    public static final String LOCAL_BACKEND_CPU = "cpu";
    public static final String VISION_BACKEND_CPU = "cpu";
    public static final String VISION_BACKEND_FOLLOW_MAIN = "follow_main";
    public static final String DEFAULT_VISION_BACKEND = VISION_BACKEND_CPU;
    public static final String DEFAULT_LOCAL_BACKEND = LOCAL_BACKEND_AUTO;
    public static final int DEFAULT_API_CONCURRENT_REQUESTS = 3;
    public static final String MODE_NONE = "none";
    public static final String MODE_SUSPICIOUS = "suspicious";
    public static final String MODE_ALL = "all";
    public static final String INPUT_TEXT = "text";
    public static final String INPUT_IMAGES = "images";
    public static final String INPUT_TEXT_AND_IMAGES = "text_and_images";
    /**
     * Текст промпта из версии 1. Используется только для миграции:
     * если сохранённое значение совпадает с этим текстом, значит
     * пользователь его не менял и его можно заменить новым.
     */
    private static final String LEGACY_STANDARD_PROMPT_V1 =
            "Исправь очевидные ошибки OCR в русском и английском учебном тексте. "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.";

    /**
     * Промежуточный вариант (версия 2): текст уже начинался с «Ты — корректор»,
     * но без запрета на пояснения. Учтён отдельно, иначе миграция считала его
     * правкой пользователя.
     */
    private static final String LEGACY_STANDARD_PROMPT_V2 =
            "Ты — корректор текста после OCR. Исправь только ошибки распознавания "
                    + "(опечатки, склейки слов, неверные пробелы, перепутанные латиница/кириллица). "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.\n\n"
                    + "Верни ТОЛЬКО исправленный текст. Без вступлений, пояснений, "
                    + "комментариев, списков изменений и оценок. Не начинай ответ фразами "
                    + "вроде «Вот исправленный текст», «Готово», «Исправления:». "
                    + "Если исправлять нечего — верни текст без изменений.";

    /**
     * Промпт версии 4: с правилом про пробелы. От него отказались,
     * поэтому миграция заменяет его на текущий DEFAULT_STANDARD_PROMPT.
     * Совпадение означает, что пользователь текст не правил.
     */
    private static final String LEGACY_STANDARD_PROMPT_V3 =
            "Ты — корректор текста после OCR. Исправь только ошибки распознавания "
                    + "(опечатки, склейки слов, неверные пробелы, перепутанные латиница/кириллица). "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.\n\n"
                    + "Правило про пробелы. Если внутри слова стоит пробел и части "
                    + "не образуют двух самостоятельных слов («государ ство», "
                    + "«товарище ства»), убери пробел. Обратное не делай: "
                    + "не вставляй пробелы в слова, написанные слитно, если не уверен, "
                    + "что там два разных слова.\n\n"
                    + "Верни ТОЛЬКО исправленный текст целиком, от начала до конца. "
                    + "Без вступлений, пояснений, комментариев, списков изменений и оценок. "
                    + "Не начинай ответ фразами вроде «Вот исправленный текст», «Готово», "
                    + "«Исправления:». Не вставляй в текст свои замечания, предположения "
                    + "и уточнения. Если фрагмент нечитаем — оставь его как есть "
                    + "без комментариев. "
                    + "Никогда не используй LaTeX, TeX-команды (\\rho, \\sigma, \\phi и т.п.) "
                    + "и символы $; передавай греческие буквы и символы обычным текстом "
                    + "Юникода или оставляй как в исходнике. "
                    + "Если исправлять нечего — верни текст без изменений.";

    /**
     * Промпт версии 4: без правила про переносы. Добавлен в список нетронутых,
     * чтобы миграция на версию 5 заменила его у тех, кто промпт не правил.
     */
    private static final String LEGACY_STANDARD_PROMPT_V4 =
            "Ты — корректор текста после OCR. Исправь только ошибки распознавания "
                    + "(опечатки, склейки слов, неверные пробелы, перепутанные латиница/кириллица). "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.\n\n"
                    + "Верни ТОЛЬКО исправленный текст. Без вступлений, пояснений, "
                    + "комментариев, списков изменений и оценок. Не начинай ответ фразами "
                    + "вроде «Вот исправленный текст», «Готово», «Исправления:». "
                    + "Не вставляй в текст свои замечания, предположения и уточнения. "
                    + "Если фрагмент нечитаем — оставь его как есть без комментариев. "
                    + "Никогда не используй LaTeX, TeX-команды (\\rho, \\sigma, \\phi и т.п.) "
                    + "и символы $; передавай греческие буквы и символы обычным текстом "
                    + "Юникода или оставляй как в исходнике. "
                    + "Если исправлять нечего — верни текст без изменений.";

    /**
     * Промпт версии 5: с правилом про переносы. Откачен в версии 6:
     * контролируемый прогон показал, что правило не было причиной потери схемы
     * на стр. 14 (нестабильность модели), но пользователь попросил вернуть прежний.
     */
    private static final String LEGACY_STANDARD_PROMPT_V5 =
            "Ты — корректор текста после OCR. Исправь только ошибки распознавания "
                    + "(опечатки, склейки слов, неверные пробелы, перепутанные латиница/кириллица). "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.\n\n"
                    + "Правило про переносы. Если строка заканчивается дефисом, "
                    + "а следующая начинается со строчной буквы, это перенос слова: "
                    + "соедини части без дефиса и без пробела "
                    + "(«человече-\nского» → «человеческого»). "
                    + "Дефисы внутри слов («конфуционно-китайская», «кто-то») сохраняй.\n\n"
                    + "Верни ТОЛЬКО исправленный текст. Без вступлений, пояснений, "
                    + "комментариев, списков изменений и оценок. Не начинай ответ фразами "
                    + "вроде «Вот исправленный текст», «Готово», «Исправления:». "
                    + "Не вставляй в текст свои замечания, предположения и уточнения. "
                    + "Если фрагмент нечитаем — оставь его как есть без комментариев. "
                    + "Никогда не используй LaTeX, TeX-команды (\\rho, \\sigma, \\phi и т.п.) "
                    + "и символы $; передавай греческие буквы и символы обычным текстом "
                    + "Юникода или оставляй как в исходнике. "
                    + "Если исправлять нечего — верни текст без изменений.";

    public static final String DEFAULT_STANDARD_PROMPT =
            "Ты — корректор текста после OCR. Исправь только ошибки распознавания "
                    + "(опечатки, склейки слов, неверные пробелы, перепутанные латиница/кириллица). "
                    + "Сохрани смысл, структуру, заголовки и абзацы. "
                    + "Не дополняй отсутствующие фрагменты и не изменяй содержание.\n\n"
                    + "Верни ТОЛЬКО исправленный текст. Без вступлений, пояснений, "
                    + "комментариев, списков изменений и оценок. Не начинай ответ фразами "
                    + "вроде «Вот исправленный текст», «Готово», «Исправления:». "
                    + "Не вставляй в текст свои замечания, предположения и уточнения. "
                    + "Если фрагмент нечитаем — оставь его как есть без комментариев. "
                    + "Никогда не используй LaTeX, TeX-команды (\\rho, \\sigma, \\phi и т.п.) "
                    + "и символы $; передавай греческие буквы и символы обычным текстом "
                    + "Юникода или оставляй как в исходнике. "
                    + "Если исправлять нечего — верни текст без изменений.";
    public static final String DEFAULT_MERGE_PROMPT =
            "Ты — корректор текста после OCR. Ниже текст документа, собранный из "
                    + "нескольких страниц. Страницы разделены маркером «--- страница N ---».\n\n"
                    + "Задача: привести текст к единому виду после склейки:\n"
                    + "1. Соедини предложения, разорванные на стыке страниц.\n"
                    + "2. Убери повторяющиеся строки (колонтитулы, номера страниц).\n"
                    + "3. Приведи в порядок переносы слов и лишние пробелы.\n"
                    + "4. Не меняй смысл, не переставляй и не удаляй абзацы.\n\n"
                    + "Верни ТОЛЬКО итоговый текст. Без вступлений, пояснений "
                    + "и комментариев. Маркеры страниц из результата убери.";

    private SharedPreferences preferences;
    private RadioGroup providerRadioGroup;
    private LinearLayout apiSettingsContainer;
    private EditText apiEndpointInput;
    private EditText apiKeyInput;
    private Spinner apiModelSpinner;
    private Button loadModelsButton;
    private TextView modelsStatusText;
    private ArrayAdapter<String> modelAdapter;
    private ExecutorService modelsExecutor;
    private SecureApiKeyStore secureApiKeyStore;
    private RadioGroup textProcessingModeGroup;
    private RadioGroup detectorGroup;
    private EditText standardPromptInput;
    private EditText mergePromptInput;
    private EditText extraPromptInput;
    private RadioGroup textInputModeGroup;
    private CheckBox autoVisionForBadCheck;
    private Spinner concurrentRequestsSpinner;
    private LinearLayout localSettingsContainer;
    private TextView localModelStatusText;
    private TextView localModelPathText;
    private Button refreshLocalModelButton;
    private Button pickLocalModelButton;
    private RadioGroup localBackendGroup;
    private RadioGroup visionBackendGroup;
    private LocalModelStorage localModelStorage;
    private ActivityResultLauncher<String[]> modelPicker;
    private String pendingModelName;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.settings);
        com.example.ptt.util.SystemBars.apply(this);

        preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        secureApiKeyStore = new SecureApiKeyStore(this);
        migrateLegacyApiKey();
        migratePrompts();
        providerRadioGroup = findViewById(R.id.providerRadioGroup);
        apiSettingsContainer = findViewById(R.id.apiSettingsContainer);
        apiEndpointInput = findViewById(R.id.apiEndpointInput);
        apiKeyInput = findViewById(R.id.apiKeyInput);
        apiModelSpinner = findViewById(R.id.apiModelSpinner);
        loadModelsButton = findViewById(R.id.loadModelsButton);
        modelsStatusText = findViewById(R.id.modelsStatusText);
        textProcessingModeGroup = findViewById(R.id.textProcessingModeGroup);
        detectorGroup = findViewById(R.id.detectorGroup);
        standardPromptInput = findViewById(R.id.standardPromptInput);
        mergePromptInput = findViewById(R.id.mergePromptInput);
        extraPromptInput = findViewById(R.id.extraPromptInput);
        textInputModeGroup = findViewById(R.id.textInputModeGroup);
        autoVisionForBadCheck = findViewById(R.id.autoVisionForBadCheck);
        concurrentRequestsSpinner = findViewById(R.id.concurrentRequestsSpinner);
        localSettingsContainer = findViewById(R.id.localSettingsContainer);
        localModelStatusText = findViewById(R.id.localModelStatusText);
        localModelPathText = findViewById(R.id.localModelPathText);
        refreshLocalModelButton = findViewById(R.id.refreshLocalModelButton);
        pickLocalModelButton = findViewById(R.id.pickLocalModelButton);
        localBackendGroup = findViewById(R.id.localBackendGroup);
        visionBackendGroup = findViewById(R.id.visionBackendGroup);
        localModelStorage = new LocalModelStorage(this);
        setupLocalModelControls();
        ArrayAdapter<Integer> concurrentAdapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                new Integer[]{1, 2, 3, 4, 5, 6}
        );
        concurrentAdapter.setDropDownViewResource(
                android.R.layout.simple_spinner_dropdown_item
        );
        concurrentRequestsSpinner.setAdapter(concurrentAdapter);
        modelsExecutor = Executors.newSingleThreadExecutor();
        modelAdapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                new ArrayList<>()
        );
        modelAdapter.setDropDownViewResource(
                android.R.layout.simple_spinner_dropdown_item
        );
        apiModelSpinner.setAdapter(modelAdapter);

        loadSettings();

        providerRadioGroup.setOnCheckedChangeListener(
                (group, checkedId) ->
                        updateApiSettingsVisibility(checkedId)
        );
        // Подпись «как основной» зависит от выбранного основного бэкенда,
        // поэтому обновляем её при каждом переключении.
        localBackendGroup.setOnCheckedChangeListener(
                (group, checkedId) -> updateVisionBackendLabels()
        );
        findViewById(R.id.saveSettingsButton).setOnClickListener(
                view -> saveSettings()
        );
        findViewById(R.id.clearCacheButton).setOnClickListener(
                view -> clearCaches()
        );
        findViewById(R.id.backSettingsButton).setOnClickListener(
                view -> finish()
        );
        loadModelsButton.setOnClickListener(view -> loadModels());
    }

    private void loadSettings() {
        String provider = preferences.getString(
                KEY_PROVIDER,
                PROVIDER_LOCAL
        );
        if (PROVIDER_API.equals(provider)) {
            providerRadioGroup.check(R.id.apiProviderRadio);
            updateApiSettingsVisibility(R.id.apiProviderRadio);
        } else {
            providerRadioGroup.check(R.id.localProviderRadio);
            updateApiSettingsVisibility(R.id.localProviderRadio);
        }

        apiEndpointInput.setText(preferences.getString(KEY_API_ENDPOINT, ""));
        standardPromptInput.setText(preferences.getString(
                KEY_STANDARD_PROMPT,
                DEFAULT_STANDARD_PROMPT
        ));
        mergePromptInput.setText(preferences.getString(
                KEY_MERGE_PROMPT,
                DEFAULT_MERGE_PROMPT
        ));
        extraPromptInput.setText(preferences.getString(KEY_EXTRA_PROMPT, ""));
        String inputMode = preferences.getString(
                KEY_INPUT_MODE,
                INPUT_TEXT
        );
        if (INPUT_IMAGES.equals(inputMode)) {
            textInputModeGroup.check(R.id.textInputModeImagesRadio);
        } else if (INPUT_TEXT_AND_IMAGES.equals(inputMode)) {
            textInputModeGroup.check(R.id.textInputModeBothRadio);
        } else {
            textInputModeGroup.check(R.id.textInputModeTextRadio);
        }
        autoVisionForBadCheck.setChecked(preferences.getBoolean(
                KEY_AUTO_VISION_FOR_BAD,
                DEFAULT_AUTO_VISION_FOR_BAD
        ));
        int concurrentRequests = preferences.getInt(
                KEY_API_CONCURRENT_REQUESTS,
                DEFAULT_API_CONCURRENT_REQUESTS
        );
        int concurrentPosition = concurrentRequestsSpinner
                .getAdapter()
                .getCount() == 0
                ? 2
                : Math.max(0, Math.min(6, concurrentRequests) - 1);
        concurrentRequestsSpinner.setSelection(concurrentPosition);
        String processingMode = preferences.getString(
                KEY_TEXT_PROCESSING_MODE,
                MODE_SUSPICIOUS
        );
        if (MODE_ALL.equals(processingMode)) {
            textProcessingModeGroup.check(R.id.textModeAllRadio);
        } else if (MODE_NONE.equals(processingMode)) {
            textProcessingModeGroup.check(R.id.textModeNoneRadio);
        } else {
            textProcessingModeGroup.check(R.id.textModeSuspiciousRadio);
        }

        String detector = preferences.getString(KEY_DETECTOR, DETECTOR_SURYA);
        if (DETECTOR_PADDLE.equals(detector)) {
            detectorGroup.check(R.id.detectorPaddleRadio);
        } else if (DETECTOR_HYBRID.equals(detector)) {
            detectorGroup.check(R.id.detectorHybridRadio);
        } else {
            detectorGroup.check(R.id.detectorSuryaRadio);
        }
        try {
            apiKeyInput.setText(secureApiKeyStore.load());
        } catch (Exception error) {
            apiKeyInput.setText("");
            modelsStatusText.setText(
                    "Не удалось прочитать сохраненный API-ключ"
            );
        }

        List<String> savedModels = readSavedModels();
        modelAdapter.addAll(savedModels);
        String savedModel = preferences.getString(KEY_API_MODEL, "");
        if (savedModel != null && !savedModel.isEmpty()) {
            int position = modelAdapter.getPosition(savedModel);
            if (position >= 0) {
                apiModelSpinner.setSelection(position);
            }
        }
        modelsStatusText.setText(savedModels.isEmpty()
                ? "Сначала укажите URL и ключ, затем загрузите модели."
                : "Загружено моделей: " + savedModels.size());
    }

    private void setupLocalModelControls() {
        localModelPathText.setText(
                "Папка для моделей:\n" + localModelStorage.getModelsDirectoryPath()
        );

        refreshLocalModelButton.setOnClickListener(view -> refreshLocalModelStatus());

        modelPicker = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                uri -> {
                    if (uri == null) {
                        return;
                    }
                    importModel(uri);
                }
        );

        pickLocalModelButton.setOnClickListener(view ->
                modelPicker.launch(new String[]{"*/*"})
        );

        applyBackendPreference(preferences.getString(
                KEY_LOCAL_BACKEND,
                DEFAULT_LOCAL_BACKEND
        ));
        applyVisionBackendPreference(preferences.getString(
                KEY_VISION_BACKEND,
                DEFAULT_VISION_BACKEND
        ));

        updateVisionBackendLabels();

        refreshLocalModelStatus();
    }

    /**
     * Вариант «как основной» подставляет реальное значение основного бэкенда:
     * без этого пользователь не понимает, что именно пойдёт на обработку
     * изображений.
     */
    private void updateVisionBackendLabels() {
        RadioButton followMain = findViewById(R.id.visionBackendFollowMainRadio);
        if (followMain == null) {
            return;
        }
        String mainLabel = describeMainBackend(readBackendPreference());
        followMain.setText("Как основной — " + mainLabel);
    }

    private static String describeMainBackend(String setting) {
        if (LOCAL_BACKEND_GPU.equals(setting)) {
            return "GPU";
        }
        if (LOCAL_BACKEND_CPU.equals(setting)) {
            return "CPU";
        }
        return "авто";
    }

    private void applyVisionBackendPreference(String backend) {
        if (VISION_BACKEND_FOLLOW_MAIN.equals(backend)) {
            visionBackendGroup.check(R.id.visionBackendFollowMainRadio);
        } else {
            visionBackendGroup.check(R.id.visionBackendCpuRadio);
        }
    }

    private String readVisionBackendPreference() {
        int checkedId = visionBackendGroup.getCheckedRadioButtonId();
        if (checkedId == R.id.visionBackendFollowMainRadio) {
            return VISION_BACKEND_FOLLOW_MAIN;
        }
        return VISION_BACKEND_CPU;
    }

    private void applyBackendPreference(String backend) {
        if (LOCAL_BACKEND_GPU.equals(backend)) {
            localBackendGroup.check(R.id.localBackendGpuRadio);
        } else if (LOCAL_BACKEND_CPU.equals(backend)) {
            localBackendGroup.check(R.id.localBackendCpuRadio);
        } else {
            localBackendGroup.check(R.id.localBackendAutoRadio);
        }
    }

    private String readBackendPreference() {
        int checkedId = localBackendGroup.getCheckedRadioButtonId();
        if (checkedId == R.id.localBackendGpuRadio) {
            return LOCAL_BACKEND_GPU;
        }
        if (checkedId == R.id.localBackendCpuRadio) {
            return LOCAL_BACKEND_CPU;
        }
        return LOCAL_BACKEND_AUTO;
    }

    private void refreshLocalModelStatus() {
        localModelStatusText.setText(localModelStorage.describeState());

        String libraryError = LiteRtLmInferenceEngine.checkAvailability();
        if (libraryError != null) {
            modelsStatusText.setText(libraryError);
            modelsStatusText.setTextColor(0xFFFF6B6B);
        }
    }

    private void importModel(Uri uri) {
        pickLocalModelButton.setEnabled(false);
        localModelStatusText.setText("Копирование файла модели...");

        String displayName = queryDisplayName(uri);
        pendingModelName = displayName;

        modelsExecutor.execute(() -> {
            try {
                File imported = localModelStorage.importFromUri(
                        uri,
                        pendingModelName
                );
                runOnUiThread(() -> {
                    pickLocalModelButton.setEnabled(true);
                    refreshLocalModelStatus();
                    Toast.makeText(
                            this,
                            "Модель добавлена: " + imported.getName(),
                            Toast.LENGTH_LONG
                    ).show();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    pickLocalModelButton.setEnabled(true);
                    refreshLocalModelStatus();
                    Toast.makeText(
                            this,
                            error.getMessage() == null
                                    ? "Не удалось скопировать модель"
                                    : error.getMessage(),
                            Toast.LENGTH_LONG
                    ).show();
                });
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        String result = null;
        try (Cursor cursor = getContentResolver().query(
                uri,
                null,
                null,
                null,
                null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME
                );
                if (index >= 0) {
                    result = cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
            // Имя не критично: будет использовано имя по умолчанию.
        }
        return result == null ? "model.litertlm" : result;
    }

    private void updateApiSettingsVisibility(int checkedId) {
        apiSettingsContainer.setVisibility(
                checkedId == R.id.apiProviderRadio
                        ? View.VISIBLE
                        : View.GONE
        );
        localSettingsContainer.setVisibility(
                checkedId == R.id.apiProviderRadio
                        ? View.GONE
                        : View.VISIBLE
        );
    }

    /**
     * Обновляет промпты по умолчанию при смене их версии.
     *
     * <p>Промпт хранится в SharedPreferences, поэтому новый текст из
     * {@code DEFAULT_STANDARD_PROMPT} сам по себе не применяется: ключ
     * уже существует. Версия позволяет отличить «пользователь оставил
     * значение по умолчанию» от «пользователь написал свой текст».
     *
     * <p>Если сохранё1нный промпт совпадает с одним из прошлых значений
     * по умолчанию — он заменяется новым. Если пользователь его менял —
     * не трогаем.
     */
    private void migratePrompts() {
        int currentVersion = preferences.getInt(KEY_PROMPTS_VERSION, 1);
        if (currentVersion >= PROMPTS_VERSION) {
            return;
        }

        String storedStandard = preferences.getString(KEY_STANDARD_PROMPT, "");
        // Заменяем промпт только если пользователь его не правил:
        // сохранённое значение совпадает с одним из прошлых вариантов.
        boolean untouched = storedStandard.isEmpty()
                || storedStandard.equals(LEGACY_STANDARD_PROMPT_V1)
                || storedStandard.equals(LEGACY_STANDARD_PROMPT_V2)
                || storedStandard.equals(LEGACY_STANDARD_PROMPT_V3)
                || storedStandard.equals(LEGACY_STANDARD_PROMPT_V4)
                || storedStandard.equals(LEGACY_STANDARD_PROMPT_V5);
        if (untouched) {
            preferences.edit()
                    .putString(KEY_STANDARD_PROMPT, DEFAULT_STANDARD_PROMPT)
                    .apply();
        }

        // Промпт объединения появился в версии 2: если ключа нет — ставим значение.
        if (!preferences.contains(KEY_MERGE_PROMPT)) {
            preferences.edit()
                    .putString(KEY_MERGE_PROMPT, DEFAULT_MERGE_PROMPT)
                    .apply();
        }

        preferences.edit()
                .putInt(KEY_PROMPTS_VERSION, PROMPTS_VERSION)
                .apply();
    }

    private void migrateLegacyApiKey() {
        String legacyKey = preferences.getString(KEY_API_KEY, "");
        if (!legacyKey.isEmpty()) {
            secureApiKeyStore.migrateLegacyPlainTextKey(legacyKey);
        }
    }

    /**
     * Ключ OCR-кэша не учитывает версию фильтров, поэтому после изменения
     * предобработки или фильтрации старые записи возвращают текст
     * по прежним правилам. Очистка заставляет распознать заново.
     */
    private void clearCaches() {
        final OcrCacheManager ocrCache = new OcrCacheManager(this);
        final LlmResponseCache llmCache = new LlmResponseCache(this);

        new Thread(() -> {
            int ocrCleared = 0;
            int llmCleared = 0;
            String error = "";
            try {
                ocrCleared = ocrCache.clear();
                llmCleared = llmCache.getSize();
                llmCache.clear();
            } catch (Exception failure) {
                error = failure.getMessage() == null
                        ? failure.getClass().getSimpleName()
                        : failure.getMessage();
            }

            final int ocrCount = ocrCleared;
            final int llmCount = llmCleared;
            final String message = error.isEmpty()
                    ? "Кэш очищен: OCR " + ocrCount
                    + ", ответов модели " + llmCount
                    : "Не удалось очистить кэш: " + error;

            runOnUiThread(() -> Toast.makeText(
                    SettingsActivity.this,
                    message,
                    Toast.LENGTH_LONG
            ).show());
        }).start();
    }

    private void saveSettings() {
        boolean apiSelected =
                providerRadioGroup.getCheckedRadioButtonId()
                        == R.id.apiProviderRadio;
        String endpoint = apiEndpointInput.getText().toString().trim();
        String apiKey = apiKeyInput.getText().toString().trim();
        Object selectedModel = apiModelSpinner.getSelectedItem();
        String model = selectedModel == null ? "" : selectedModel.toString();
        int processingModeId = textProcessingModeGroup.getCheckedRadioButtonId();
        String processingMode = MODE_SUSPICIOUS;
        if (processingModeId == R.id.textModeAllRadio) {
            processingMode = MODE_ALL;
        } else if (processingModeId == R.id.textModeNoneRadio) {
            processingMode = MODE_NONE;
        }
        String standardPrompt = standardPromptInput.getText().toString().trim();
        String mergePrompt = mergePromptInput.getText().toString().trim();
        String extraPrompt = extraPromptInput.getText().toString().trim();
        int inputModeId = textInputModeGroup.getCheckedRadioButtonId();
        String inputMode = INPUT_TEXT;
        if (inputModeId == R.id.textInputModeImagesRadio) {
            inputMode = INPUT_IMAGES;
        } else if (inputModeId == R.id.textInputModeBothRadio) {
            inputMode = INPUT_TEXT_AND_IMAGES;
        }
        Object selectedConcurrentRequests =
                concurrentRequestsSpinner.getSelectedItem();
        int concurrentRequests = DEFAULT_API_CONCURRENT_REQUESTS;
        if (selectedConcurrentRequests instanceof Integer) {
            concurrentRequests = (Integer) selectedConcurrentRequests;
        }
        concurrentRequests = Math.max(1, Math.min(6, concurrentRequests));
        if (standardPrompt.isEmpty()) {
            standardPrompt = DEFAULT_STANDARD_PROMPT;
        }
        if (mergePrompt.isEmpty()) {
            mergePrompt = DEFAULT_MERGE_PROMPT;
        }

        if (apiSelected) {
            if (endpoint.isEmpty()) {
                apiEndpointInput.setError("Введите адрес API");
                apiEndpointInput.requestFocus();
                return;
            }
            if (apiKey.isEmpty()) {
                apiKeyInput.setError("Введите API-ключ");
                apiKeyInput.requestFocus();
                return;
            }
            if (model.isEmpty()) {
                modelsStatusText.setText("Сначала загрузите и выберите модель");
                return;
            }
            String validationError = validateApiEndpoint(endpoint);
            if (validationError != null) {
                apiEndpointInput.setError(validationError);
                apiEndpointInput.requestFocus();
                return;
            }
        }

        if (apiSelected) {
            try {
                secureApiKeyStore.save(apiKey);
            } catch (Exception error) {
                Toast.makeText(
                        this,
                        "Не удалось безопасно сохранить API-ключ",
                        Toast.LENGTH_LONG
                ).show();
                return;
            }
        } else {
            secureApiKeyStore.clear();
        }

        preferences.edit()
                .putString(
                        KEY_PROVIDER,
                        apiSelected ? PROVIDER_API : PROVIDER_LOCAL
                )
                .putString(KEY_API_ENDPOINT, endpoint)
                .putString(KEY_API_MODEL, model)
                .putString(KEY_TEXT_PROCESSING_MODE, processingMode)
                .putString(KEY_DETECTOR, selectedDetector())
                .putString(KEY_STANDARD_PROMPT, standardPrompt)
                .putString(KEY_MERGE_PROMPT, mergePrompt)
                .putString(KEY_EXTRA_PROMPT, extraPrompt)
                .putString(KEY_INPUT_MODE, inputMode)
                .putBoolean(
                        KEY_AUTO_VISION_FOR_BAD,
                        autoVisionForBadCheck.isChecked()
                )
                .putInt(KEY_API_CONCURRENT_REQUESTS, concurrentRequests)
                .putString(KEY_LOCAL_BACKEND, readBackendPreference())
                .putString(KEY_VISION_BACKEND, readVisionBackendPreference())
                .putInt(KEY_PROMPTS_VERSION, PROMPTS_VERSION)
                .apply();

        Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void loadModels() {
        String endpoint = apiEndpointInput.getText().toString().trim();
        String apiKey = apiKeyInput.getText().toString().trim();
        if (endpoint.isEmpty()) {
            apiEndpointInput.setError("Введите адрес API");
            apiEndpointInput.requestFocus();
            return;
        }
        if (apiKey.isEmpty()) {
            apiKeyInput.setError("Введите API-ключ");
            apiKeyInput.requestFocus();
            return;
        }
        String validationError = validateApiEndpoint(endpoint);
        if (validationError != null) {
            apiEndpointInput.setError(validationError);
            apiEndpointInput.requestFocus();
            return;
        }

        loadModelsButton.setEnabled(false);
        modelsStatusText.setText("Загрузка списка моделей...");
        modelsExecutor.execute(() -> {
            try {
                List<String> models = requestModels(endpoint, apiKey);
                runOnUiThread(() -> {
                    modelAdapter.clear();
                    modelAdapter.addAll(models);
                    modelAdapter.notifyDataSetChanged();
                    saveModels(models);
                    loadModelsButton.setEnabled(true);
                    modelsStatusText.setText(
                            "Загружено моделей: " + models.size()
                    );
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    loadModelsButton.setEnabled(true);
                    modelsStatusText.setText("Не удалось загрузить модели");
                    Toast.makeText(
                            this,
                            error.getMessage() == null
                                    ? "Ошибка запроса списка моделей"
                                    : error.getMessage(),
                            Toast.LENGTH_LONG
                    ).show();
                });
            }
        });
    }

    private List<String> requestModels(String endpoint, String apiKey)
            throws Exception {
        HttpURLConnection connection = null;
        try {
            URL modelsUrl = new URL(buildModelsUrl(endpoint));
            connection = (HttpURLConnection) modelsUrl.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(60_000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String response = readStream(stream);
            if (status < 200 || status >= 300) {
                throw new IOException(
                        "Сервер вернул код " + status + ": " + response
                );
            }

            JSONArray data = new JSONObject(response).optJSONArray("data");
            if (data == null) {
                throw new IOException("Ответ не содержит список моделей");
            }

            List<String> models = new ArrayList<>();
            for (int i = 0; i < data.length(); i++) {
                String id = data.getJSONObject(i).optString("id", "").trim();
                if (!id.isEmpty()) {
                    models.add(id);
                }
            }
            if (models.isEmpty()) {
                throw new IOException("Сервер не вернул доступных моделей");
            }
            return models;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private String buildModelsUrl(String endpoint) {
        String value = endpoint.replaceAll("/+$", "");
        if (value.endsWith("/chat/completions")) {
            value = value.substring(
                    0,
                    value.length() - "/chat/completions".length()
            );
        }
        if (!value.endsWith("/models")) {
            value += "/models";
        }
        return value;
    }

    private String validateApiEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return "Введите корректный URL";
            }

            if ("https".equalsIgnoreCase(scheme)) {
                return null;
            }
            if ("http".equalsIgnoreCase(scheme)
                    && ("localhost".equalsIgnoreCase(host)
                    || "127.0.0.1".equals(host)
                    || "[::1]".equals(host)
                    || "10.0.2.2".equals(host))) {
                return null;
            }
            return "Для удаленного API используйте HTTPS";
        } catch (Exception error) {
            return "Введите корректный URL";
        }
    }

    private String readStream(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8)
        )) {
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                result.append(line);
            }
            return result.toString();
        }
    }

    private List<String> readSavedModels() {
        List<String> models = new ArrayList<>();
        String value = preferences.getString(KEY_API_MODELS, "[]");
        try {
            JSONArray json = new JSONArray(value);
            for (int i = 0; i < json.length(); i++) {
                models.add(json.getString(i));
            }
        } catch (Exception ignored) {
            preferences.edit().remove(KEY_API_MODELS).apply();
        }
        return models;
    }

    private void saveModels(List<String> models) {
        JSONArray json = new JSONArray();
        for (String model : models) {
            json.put(model);
        }
        preferences.edit().putString(KEY_API_MODELS, json.toString()).apply();
    }

    @Override
    protected void onDestroy() {
        modelsExecutor.shutdownNow();
        super.onDestroy();
    }
}
