package com.example.ptt.textprocessing;

import android.util.Log;

import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.NoRepeatNgramConfig;
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig;
import com.google.ai.edge.litertlm.SamplerConfig;
import com.google.ai.edge.litertlm.SuppressTokensConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Локальный движок инференса на LiteRT-LM (Engine, Conversation). */
public final class LiteRtLmInferenceEngine implements LocalInferenceEngine {

    private static final String TAG = "LiteRtLmEngine";

    /** #AUTO пробует GPU, а при ошибке переходит на CPU. */
    public enum BackendPreference {
        AUTO,
        GPU,
        CPU
    }

    /** Бэкенд для vision-энкодера. */
    public enum VisionBackendPreference {
        CPU,
        FOLLOW_MAIN
    }

    /** Максимум токенов в ответе. */
    private static final int MAX_OUTPUT_TOKENS_CEILING = 1536;

    /** Ожидаемый объём ответа, когда на входе только изображение. */
    private static final int DEFAULT_EXPECTED_OUTPUT_FOR_IMAGE = 1800;

    /** Бюджет контекста: вход + выход. */
    private static final int MAX_NUM_TOKENS = 2560;

    private static final int TOP_K = 10;

    /** Порог нуклеарного сэмплинга: 0.9 вместо 0.95, чтобы модель не брала маловероятные токены. */
    private static final double TOP_P = 0.9;

    /** Температура сэмплинга: 0.15 — компромисс между исправлением и свободой генерации. */
    private static final double TEMPERATURE = 0.15;

    private final LocalModelStorage modelStorage;
    private final BackendPreference backendPreference;
    private final VisionBackendPreference visionBackendPreference;
    private final Object lock = new Object();

    private Engine engine;
    private boolean initialized;
    private File activeModel;
    private String backendName = "не выбран";
    private String visionBackendName = "не выбран";
    private String lastBackendError = "";

    public LiteRtLmInferenceEngine(LocalModelStorage modelStorage) {
        this(modelStorage, BackendPreference.AUTO);
    }

    public LiteRtLmInferenceEngine(
            LocalModelStorage modelStorage,
            BackendPreference backendPreference
    ) {
        this(modelStorage, backendPreference, VisionBackendPreference.CPU);
    }

    public LiteRtLmInferenceEngine(
            LocalModelStorage modelStorage,
            BackendPreference backendPreference,
            VisionBackendPreference visionBackendPreference
    ) {
        if (modelStorage == null) {
            throw new IllegalArgumentException("LocalModelStorage is required");
        }
        this.modelStorage = modelStorage;
        this.backendPreference = backendPreference == null
                ? BackendPreference.AUTO
                : backendPreference;
        this.visionBackendPreference = visionBackendPreference == null
                ? VisionBackendPreference.CPU
                : visionBackendPreference;
    }


    public void initialize() throws LocalInferenceException {
        synchronized (lock) {
            if (initialized) {
                return;
            }

            File model = modelStorage.findModel();
            if (model == null) {
                throw new LocalInferenceException(
                        "Модель не найдена. " + modelStorage.describeState()
                );
            }
            if (!model.canRead()) {
                throw new LocalInferenceException(
                        "Нет доступа к файлу модели: " + model.getAbsolutePath()
                );
            }

            Log.i(TAG, "Загрузка модели " + model.getName()
                    + " (" + LocalModelStorage.formatSize(model.length()) + ")");
            long startedAt = System.currentTimeMillis();

            List<String> failures = new ArrayList<>();
            List<Backend> candidates = buildBackendCandidates(backendPreference);
            for (Backend backend : candidates) {
                try {
                    Engine candidate = createEngine(model, backend);
                    engine = candidate;
                    activeModel = model;
                    initialized = true;
                    backendName = backend.getName();
                    visionBackendName = resolveVisionBackend(backend).getName();
                    lastBackendError = failures.isEmpty()
                            ? ""
                            : String.join("; ", failures);
                    Log.i(TAG, "Модель загружена за "
                            + (System.currentTimeMillis() - startedAt) + " мс, бэкенд: "
                            + backendName + ", зрение: " + visionBackendName);
                    return;
                } catch (Throwable error) {
                    String description = describe(error);
                    Log.w(TAG, "Бэкенд " + backend.getName() + " не подошёл: "
                            + description);
                    failures.add(backend.getName() + ": " + description);
                }
            }

            throw new LocalInferenceException(
                    "Не удалось загрузить модель ни на одном бэкенде ("
                            + String.join("; ", failures) + ")"
            );
        }
    }

    @Override
    public String generate(String systemPrompt, String text) throws Exception {
        if (text == null || text.trim().isEmpty()) {
            throw new LocalInferenceException("Нет текста для обработки");
        }
        return runGeneration(systemPrompt, text, Collections.emptyList(), 0);
    }

    @Override
    public boolean supportsImages() {
        // Gemma 4 E2B - мультимодальная модель: изображения передаются
        // в Content.ImageBytes и разбираются на стороне LiteRT-LM.
        return true;
    }

    @Override
    public String generate(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg
    ) throws Exception {
        return generate(systemPrompt, text, imagesJpeg, 0);
    }

    @Override
    public String generate(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg,
            int expectedOutputLength
    ) throws Exception {
        String raw = generateRaw(
                systemPrompt,
                text,
                imagesJpeg,
                expectedOutputLength
        );
        return postProcess(raw);
    }

    @Override
    public String generateRaw(
            String systemPrompt,
            String text,
            List<byte[]> imagesJpeg,
            int expectedOutputLength
    ) throws Exception {
        List<byte[]> images = imagesJpeg == null
                ? Collections.emptyList()
                : imagesJpeg;
        if (images.isEmpty() && (text == null || text.trim().isEmpty())) {
            throw new LocalInferenceException(
                    "Нет ни текста, ни изображений для обработки"
            );
        }
        return runGeneration(systemPrompt, text, images, expectedOutputLength);
    }

    /** Единая точка генерации: текст и/или изображения. */
    private String runGeneration(
            String systemPrompt,
            String text,
            List<byte[]> images,
            int expectedOutputLength
    ) throws Exception {
        initialize();

        String safeText = text == null ? "" : text;
        String prompt = buildPrompt(systemPrompt, safeText);

        // Объём, от которого считается лимит ответа:
        // 1. явно заданное ожидание;
        // 2. иначе длина текста входа;
        // 3. если текста нет вообще — минимальный разумный размер.
        int expectedLength;
        if (expectedOutputLength > 0) {
            expectedLength = expectedOutputLength;
        } else if (!safeText.isEmpty()) {
            expectedLength = safeText.length();
        } else {
            expectedLength = DEFAULT_EXPECTED_OUTPUT_FOR_IMAGE;
        }

        int maxOutputTokens = maxOutputTokensFor(expectedLength);
        Log.i(TAG, "Запрос к модели: текст " + safeText.length()
                + " симв., изображений " + images.size()
                + ", ожидаемый ответ " + expectedLength + " симв."
                + ", лимит " + maxOutputTokens + " токенов");

        Engine currentEngine;
        synchronized (lock) {
            if (!initialized || engine == null) {
                throw new LocalInferenceException("Модель не загружена");
            }
            currentEngine = engine;
        }

        long startedAt = System.currentTimeMillis();
        Conversation conversation = null;
        try {
            conversation = currentEngine.createConversation(
                    buildConversationConfig()
            );

            Message userMessage = buildUserMessage(prompt, images);
            Message response = conversation.sendMessage(
                    userMessage,
                    Collections.emptyMap(),
                    new RepetitionPenaltyConfig(1.3f, 0.0f, 0.0f, 128),
                    new NoRepeatNgramConfig(4, 256),
                    new SuppressTokensConfig(Collections.emptyList()),
                    maxOutputTokens
            );

            String result = extractText(response);
            if (result.trim().isEmpty()) {
                throw new LocalInferenceException("Модель вернула пустой ответ");
            }

            // Постобработка: срез вступления и дегенеративного хвоста.
            // Сырой ответ можно получить через generateRaw().
            String cleaned = postProcess(result);
            Log.i(TAG, "Генерация завершена за "
                    + (System.currentTimeMillis() - startedAt) + " мс, символов: "
                    + cleaned.length());
            return cleaned;
        } catch (LocalInferenceException error) {
            throw error;
        } catch (Throwable error) {
            throw new LocalInferenceException(
                    "Ошибка генерации: " + describe(error),
                    error
            );
        } finally {
            if (conversation != null) {
                try {
                    conversation.close();
                } catch (Exception error) {
                    Log.w(TAG, "Ошибка закрытия сессии", error);
                }
            }
        }
    }

    /** Порядок важен: сначала текст, затем изображения. */
    private static Message buildUserMessage(
            String prompt,
            List<byte[]> images
    ) {
        if (images.isEmpty()) {
            return Message.Companion.user(prompt);
        }

        List<Content> parts = new ArrayList<>(images.size() + 1);
        parts.add(new Content.Text(prompt));
        for (byte[] image : images) {
            if (image != null && image.length > 0) {
                parts.add(new Content.ImageBytes(image));
            }
        }

        return Message.Companion.user(
                Contents.Companion.of(parts)
        );
    }

    @Override
    public void release() {
        synchronized (lock) {
            if (engine != null) {
                try {
                    engine.close();
                } catch (Exception error) {
                    Log.w(TAG, "Ошибка освобождения движка", error);
                }
            }
            engine = null;
            initialized = false;
            activeModel = null;
            backendName = "не выбран";
        }
    }

    public String getBackendName() {
        synchronized (lock) {
            return backendName;
        }
    }

    /** Название бэкенда vision-энкодера; может отличаться от getBackendName(). */
    public String getVisionBackendName() {
        synchronized (lock) {
            return visionBackendName;
        }
    }

    /** Причина отката от предпочтительного бэкенда; пустая строка, если отката не было. */
    public String getLastBackendError() {
        synchronized (lock) {
            return lastBackendError;
        }
    }

    /** Проверяет наличие классов LiteRT-LM в APK. */
    public static String checkAvailability() {
        try {
            Class.forName("com.google.ai.edge.litertlm.Engine");
            return null;
        } catch (Throwable error) {
            return "Библиотека LiteRT-LM недоступна: " + describe(error);
        }
    }

    /** Список бэкендов в порядке предпочтения. */
    private static List<Backend> buildBackendCandidates(
            BackendPreference preference
    ) {
        List<Backend> candidates = new ArrayList<>(2);

        switch (preference) {
            case GPU:
                candidates.add(new Backend.GPU());
                break;

            case CPU:
                candidates.add(new Backend.CPU());
                break;

            case AUTO:
            default:
                // GPU быстрее, но на части устройств требует libOpenCL/libvndksupport.
                candidates.add(new Backend.GPU());
                candidates.add(new Backend.CPU());
                break;
        }
        return candidates;
    }

    /** Определяет бэкенд для vision; null вернуть нельзя — без него не создаётся executor. */
    private Backend resolveVisionBackend(Backend mainBackend) {
        if (visionBackendPreference == VisionBackendPreference.FOLLOW_MAIN) {
            return mainBackend;
        }
        return new Backend.CPU();
    }

    private Engine createEngine(File model, Backend backend) {
        // Раскладка бэкендов по модальностям:
        //   backend        - основной (текстовый) поток; сюда идёт выбранный GPU/CPU;
        //   visionBackend  - НЕ может быть null: при null LiteRT-LM не создаёт
        //                    vision-executor, и отправка изображения падает
        //                    с ошибкой "Vision executor should not be null";
        //   audioBackend   - только null: модель не поддерживает GPU-аудио,
        //                    при передаче бэкенда рантайм падает с ошибкой
        //                    "Model requires one of [cpu] but audio backend is gpu".
        Backend visionBackend = resolveVisionBackend(backend);

        Log.i(TAG, "EngineConfig: основной=" + backend.getName()
                + ", vision=" + visionBackend.getName()
                + " (режим " + visionBackendPreference + ")");

        EngineConfig config = new EngineConfig(
                model.getAbsolutePath(),
                backend,
                visionBackend,
                null,
                MAX_NUM_TOKENS,
                null,
                modelStorage.getCacheDirectoryPath()
        );

        Engine candidate = new Engine(config);
        try {
            candidate.initialize();
        } catch (RuntimeException error) {
            try {
                candidate.close();
            } catch (Exception ignored) {
                // Уже в состоянии ошибки
            }
            throw error;
        }
        return candidate;
    }

    private static ConversationConfig buildConversationConfig() {
        SamplerConfig sampler = new SamplerConfig(
                TOP_K,
                TOP_P,
                TEMPERATURE,
                0
        );
        // Конструктор ConversationConfig требует полный набор аргументов:
        // systemInstruction, initialMessages, tools, samplerConfig, ...
        // Все позиции после samplerConfig оставляем по умолчанию (null/false),
        // чтобы не менять поведение модели без необходимости.
        return new ConversationConfig(
                null,
                Collections.emptyList(),
                Collections.emptyList(),
                sampler,
                false,
                Collections.emptyList(),
                Collections.emptyMap(),
                null,
                false,
                null,
                null,
                false,
                null,
                null
        );
    }

    /** Вычисляет лимит токенов ответа от размера входа. */
    public static int maxOutputTokensFor(int inputLength) {
        int estimatedTokens = (int) Math.ceil(inputLength / 3.0) * 2;
        int minimum = 256;
        return Math.max(minimum, Math.min(MAX_OUTPUT_TOKENS_CEILING, estimatedTokens));
    }

    /** Message#toString() — читаемое представление ответа. */
    private static String extractText(Message response) throws LocalInferenceException {
        if (response == null) {
            throw new LocalInferenceException("Модель вернула пустой ответ");
        }
        String value = response.toString();
        if (value == null || value.trim().isEmpty()) {
            throw new LocalInferenceException("Модель вернула пустой ответ");
        }
        return value.trim();
    }

    /** Удаляет вступление модели в начале ответа («Вот исправленный текст:» и подобные). */
    public static String stripPreamble(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        String result = text.trim();
        // Срезаем до трёх вступлений подряд: иногда модель пишет два.
        for (int attempt = 0; attempt < 3; attempt++) {
            int lineEnd = result.indexOf('\n');
            String firstLine = lineEnd < 0
                    ? result
                    : result.substring(0, lineEnd).trim();
            String lower = firstLine.toLowerCase(Locale.ROOT);

            boolean looksLikePreamble =
                    (lower.startsWith("вот") && firstLine.endsWith(":"))
                            || lower.startsWith("исправленный текст")
                            || lower.startsWith("готово")
                            || lower.startsWith("исправления:")
                            || lower.startsWith("here is")
                            || lower.startsWith("corrected text");

            if (!looksLikePreamble) {
                break;
            }
            if (lineEnd < 0) {
                // Весь ответ — только вступление, возвращать нечего.
                return "";
            }
            result = result.substring(lineEnd + 1).trim();
        }

        return result;
    }

    /** Полная постобработка ответа: удаление вступления, очистка TeX-вставок. */
    public static String postProcess(String raw) {
        return truncateDegenerateTail(
                normalizeCyrillicArtifacts(
                        cleanGreekTex(stripPreamble(raw))
                )
        ).trim();
    }

    /** Соответствие TeX-команд греческих букв символам Юникода (только буквы). */
    private static final Map<String, String> GREEK_TEX = buildGreekTexMap();

    private static Map<String, String> buildGreekTexMap() {
        Map<String, String> map = new HashMap<>();
        map.put("alpha", "α");
        map.put("beta", "β");
        map.put("gamma", "γ");
        map.put("delta", "δ");
        map.put("epsilon", "ε");
        map.put("varepsilon", "ε");
        map.put("zeta", "ζ");
        map.put("eta", "η");
        map.put("theta", "θ");
        map.put("iota", "ι");
        map.put("kappa", "κ");
        map.put("lambda", "λ");
        map.put("mu", "μ");
        map.put("nu", "ν");
        map.put("xi", "ξ");
        map.put("pi", "π");
        map.put("rho", "ρ");
        map.put("sigma", "σ");
        map.put("tau", "τ");
        map.put("upsilon", "υ");
        map.put("phi", "φ");
        map.put("varphi", "φ");
        map.put("chi", "χ");
        map.put("psi", "ψ");
        map.put("omega", "ω");
        return map;
    }

    /** Базовая TeX-команда греческой буквы: {@code \rho}, {@code \theta}. */
    private static final Pattern GREEK_TEX_COMMAND =
            Pattern.compile("\\\\([a-zA-Z]+)");

    /** Акцент: {@code \acute} и {@code \acute{...}} — в ответах модели это мусор. */
    private static final Pattern TEX_ACCENT =
            Pattern.compile("\\\\acute\\{?([^}\\s]*)\\}?");

    /** Фрагмент в знаках доллара, например {@code $\rho\iota\alpha$}. */
    private static final Pattern DOLLAR_FRAGMENT =
            Pattern.compile("\\$([^$]{1,200})\\$");

    /** Признаки настоящей формулы: если есть, фрагмент не трогаем. */
    private static final Pattern MATH_OPERATORS =
            Pattern.compile(
                    "=|\\\\frac|\\\\sqrt|\\\\sum|\\\\int|\\\\lim|\\\\prod|\\\\left|\\\\right"
            );

    /** Заменяет TeX-обозначения греческих букв на символы Юникода. */
    public static String cleanGreekTex(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        String result = replaceTexAccents(text);
        result = replaceGreekCommands(result);

        // Убираем знаки доллара у фрагментов, где после очистки
        // остались только буквы и пробелы.
        Matcher matcher = DOLLAR_FRAGMENT.matcher(result);
        StringBuffer buffer = new StringBuffer(result.length());
        while (matcher.find()) {
            String inner = matcher.group(1);
            String replacement = MATH_OPERATORS.matcher(inner).find()
                    ? matcher.group(0)
                    : inner;
            matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static String replaceTexAccents(String text) {
        Matcher matcher = TEX_ACCENT.matcher(text);
        StringBuffer buffer = new StringBuffer(text.length());
        while (matcher.find()) {
            matcher.appendReplacement(
                    buffer,
                    Matcher.quoteReplacement(matcher.group(1))
            );
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static String replaceGreekCommands(String text) {
        Matcher matcher = GREEK_TEX_COMMAND.matcher(text);
        StringBuffer buffer = new StringBuffer(text.length());
        while (matcher.find()) {
            String replacement = GREEK_TEX.get(matcher.group(1));
            matcher.appendReplacement(
                    buffer,
                    Matcher.quoteReplacement(
                            replacement == null ? matcher.group(0) : replacement
                    )
            );
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    /** Чужая «i» рядом с кириллической буквой: «философія», «мудрості». */
    private static final Pattern LATIN_I_IN_CYRILLIC =
            Pattern.compile(
                    "([А-ЯЁа-яё])[i\u0456І]|[i\u0456І]([А-ЯЁа-яё])"
            );

    /** Слово со сбитым регистром: две и более заглавных в начале, строчные. */
    private static final Pattern BROKEN_CAPS_WORD =
            Pattern.compile("(?<![А-ЯЁа-яё])([А-ЯЁ]{2,})([а-яё]+)(?![А-ЯЁа-яё])");

    /** Артефакты кириллицы в ответе модели: латинская i внутри русского. */
    public static String normalizeCyrillicArtifacts(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        Matcher latinI = LATIN_I_IN_CYRILLIC.matcher(text);
        StringBuffer buffer = new StringBuffer(text.length());
        while (latinI.find()) {
            String replacement = latinI.group(1) != null
                    ? latinI.group(1) + "и"
                    : "и" + latinI.group(2);
            latinI.appendReplacement(
                    buffer,
                    Matcher.quoteReplacement(replacement)
            );
        }
        latinI.appendTail(buffer);

        Matcher caps = BROKEN_CAPS_WORD.matcher(buffer.toString());
        StringBuffer capsBuffer = new StringBuffer(buffer.length());
        while (caps.find()) {
            String word = caps.group(1) + caps.group(2);
            caps.appendReplacement(
                    capsBuffer,
                    Matcher.quoteReplacement(
                            word.toUpperCase(Locale.ROOT)
                    )
            );
        }
        caps.appendTail(capsBuffer);
        return capsBuffer.toString();
    }

    /** При срыве генерации модель выдаёт хвост вида «зззззз...». */
    public static String truncateDegenerateTail(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        int end = text.length();
        int runLength = 1;
        for (int i = end - 1; i > 0; i--) {
            if (text.charAt(i) == text.charAt(i - 1)) {
                runLength++;
            } else {
                break;
            }
        }

        if (runLength >= 40) {
            String candidate = text.substring(0, end - runLength).trim();
            return candidate.isEmpty() ? text : candidate;
        }
        return text;
    }

    /** Склеивает системную инструкцию и текст: инструкция, затем данные. */
    private static String buildPrompt(String systemPrompt, String text) {
        StringBuilder prompt = new StringBuilder();
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            prompt.append(systemPrompt.trim()).append("\n\n");
        }
        prompt.append(text.trim());
        return prompt.toString();
    }

    private static String describe(Throwable error) {
        if (error == null) {
            return "неизвестная ошибка";
        }
        String message = error.getMessage();
        if (message != null && !message.trim().isEmpty()) {
            return error.getClass().getSimpleName() + ": " + message;
        }
        return error.getClass().getSimpleName();
    }
}
