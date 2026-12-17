package com.example.ptt.textprocessing;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Обработчик текста на локальной модели.
 *
 * <p>Только текст — если запрос без изображений; мультимодальный — если есть
 * {@link TextProcessingImage}.
 *
 * <p>Изображения в {@link TextProcessingImage} хранятся в Base64 (так удобнее
 * для HTTP-провайдера), а локальный движок ждёт сырые байты — перекодирование
 * здесь, чтобы движок не знал про формат транспорта.
 */
public final class LocalLlmTextProcessor implements TextProcessor {

    private final LocalInferenceEngine engine;

    public LocalLlmTextProcessor(LocalInferenceEngine engine) {
        this.engine = Objects.requireNonNull(
                engine,
                "Local inference engine is required"
        );
    }

    @Override
    public TextProcessingResult process(TextProcessingRequest request)
            throws TextProcessingException {
        return run(request, false);
    }

    /**
     * См. {@link LocalInferenceEngine#generateRaw}.
     */
    public TextProcessingResult processRaw(TextProcessingRequest request)
            throws TextProcessingException {
        return run(request, true);
    }

    private TextProcessingResult run(
            TextProcessingRequest request,
            boolean raw
    ) throws TextProcessingException {
        if (request == null) {
            throw new TextProcessingException("Запрос на обработку текста не задан");
        }

        boolean hasImages = request.hasImages() && engine.supportsImages();
        if (!request.hasText() && !hasImages) {
            if (request.hasImages() && !engine.supportsImages()) {
                throw new TextProcessingException(
                        "Локальная модель не поддерживает изображения. "
                                + "Выберите режим «только OCR-текст» в настройках."
                );
            }
            throw new TextProcessingException("Нет текста для обработки");
        }

        try {
            int expectedLength = request.hasText()
                    ? request.getText().length()
                    : request.getExpectedOutputLength();
            List<byte[]> images = hasImages
                    ? decodeImages(request.getImages())
                    : Collections.<byte[]>emptyList();
            String textForRequest = request.hasText() ? request.getText() : "";

            String text = raw
                    ? callEngineRaw(
                            request.getSystemPrompt(),
                            textForRequest,
                            images,
                            expectedLength
                    )
                    : callEngine(
                            request.getSystemPrompt(),
                            textForRequest,
                            images,
                            expectedLength
                    );
            return new TextProcessingResult(text, "local_llm");
        } catch (UnsupportedOperationException error) {
            throw new TextProcessingException(
                    "Локальная модель не поддерживает эту операцию",
                    error
            );
        } catch (Exception error) {
            throw new TextProcessingException(
                    "Ошибка локальной обработки текста",
                    error
            );
        }
    }

    /**
     * Если реализация поддерживает только текстовый метод — откат на него.
     */
    private String callEngine(
            String prompt,
            String text,
            List<byte[]> images,
            int expectedLength
    ) throws Exception {
        try {
            return engine.generate(prompt, text, images, expectedLength);
        } catch (UnsupportedOperationException notSupported) {
            return engine.generate(prompt, text);
        }
    }

    /**
     * Если реализация не умеет отдавать сырой ответ — используется обычный
     * метод (кэш тогда хранит уже обработанный текст, что всё равно
     * экономит вызов модели).
     */
    private String callEngineRaw(
            String prompt,
            String text,
            List<byte[]> images,
            int expectedLength
    ) throws Exception {
        try {
            return engine.generateRaw(prompt, text, images, expectedLength);
        } catch (UnsupportedOperationException notSupported) {
            return callEngine(prompt, text, images, expectedLength);
        }
    }

    /** Преобразует Base64-изображения запроса в сырые байты. */
    private static List<byte[]> decodeImages(List<TextProcessingImage> images) {
        List<byte[]> result = new ArrayList<>(images.size());
        for (TextProcessingImage image : images) {
            if (!image.hasData()) {
                continue;
            }
            try {
                result.add(Base64.getDecoder().decode(image.getBase64Data()));
            } catch (IllegalArgumentException ignored) {
                // Повреждённая строка Base64 — изображение пропускается.
            }
        }
        return result;
    }

    @Override
    public void release() {
        engine.release();
    }
}
