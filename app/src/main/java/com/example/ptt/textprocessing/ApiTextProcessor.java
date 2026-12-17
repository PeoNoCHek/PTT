package com.example.ptt.textprocessing;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class ApiTextProcessor implements TextProcessor {

    private final String endpoint;
    private final String apiKey;
    private final String model;

    public ApiTextProcessor(String endpoint, String apiKey, String model) {
        this.endpoint = endpoint == null ? "" : endpoint.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
    }

    @Override
    public TextProcessingResult process(TextProcessingRequest request)
            throws TextProcessingException {
        if (request == null) {
            throw new TextProcessingException("Запрос на обработку текста не задан");
        }
        if (!request.hasText() && !request.hasImages()) {
            throw new TextProcessingException("Нет текста для обработки");
        }
        if (endpoint.isEmpty()) {
            throw new TextProcessingException("Не задан адрес API");
        }
        if (apiKey.isEmpty()) {
            throw new TextProcessingException("Не задан API-ключ");
        }
        if (model.isEmpty()) {
            throw new TextProcessingException("Не задана модель API");
        }
        String endpointError = validateEndpoint(endpoint);
        if (endpointError != null) {
            throw new TextProcessingException(endpointError);
        }

        HttpURLConnection connection = null;
        try {
            JSONObject body = createRequestBody(request);

            connection = (HttpURLConnection) new URL(buildChatUrl(endpoint))
                    .openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(120_000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);

            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String response = readStream(stream);

            if (status < 200 || status >= 300) {
                throw new TextProcessingException(
                        "API обработка текста завершилась с кодом "
                                + status
                                + ": "
                                + response
                );
            }

            return new TextProcessingResult(
                    parseContent(response),
                    "api:" + model
            );
        } catch (TextProcessingException error) {
            throw error;
        } catch (IOException | JSONException error) {
            throw new TextProcessingException(
                    "Ошибка обращения к API обработки текста",
                    error
            );
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private JSONObject createRequestBody(TextProcessingRequest request)
            throws JSONException {
        JSONArray messages = new JSONArray();

        if (!request.getSystemPrompt().trim().isEmpty()) {
            messages.put(new JSONObject()
                    .put("role", "system")
                    .put("content", request.getSystemPrompt()));
        }

        JSONArray userContent = new JSONArray();
        if (!request.getText().trim().isEmpty()) {
            userContent.put(new JSONObject()
                    .put("type", "text")
                    .put("text", request.getText()));
        }
        for (TextProcessingImage image : request.getImages()) {
            if (image.hasData()) {
                userContent.put(new JSONObject()
                        .put("type", "image_url")
                        .put("image_url", new JSONObject()
                                .put("url", image.getDataUrl())));
            }
        }
        if (userContent.length() == 0) {
            throw new JSONException("Request has no text or images");
        }

        messages.put(new JSONObject()
                .put("role", "user")
                .put("content", userContent));

        return new JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("temperature", 0.2);
    }

    private String parseContent(String response) throws JSONException,
            TextProcessingException {
        JSONObject json = new JSONObject(response);
        JSONArray choices = json.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new TextProcessingException(
                    "API вернул ответ без текста"
            );
        }

        JSONObject message = choices
                .getJSONObject(0)
                .optJSONObject("message");
        if (message == null) {
            throw new TextProcessingException(
                    "Ответ API не содержит поле message"
            );
        }

        String content = message.optString("content", "").trim();
        if (content.isEmpty()) {
            throw new TextProcessingException(
                    "Ответ API содержит пустой текст"
            );
        }
        return content;
    }

    private String readStream(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8)
        )) {
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
            return response.toString();
        }
    }

    private String buildChatUrl(String value) {
        String normalized = value.replaceAll("/+$", "");
        if (normalized.endsWith("/chat/completions")) {
            return normalized;
        }
        return normalized + "/chat/completions";
    }

    private String validateEndpoint(String value) {
        try {
            java.net.URI uri = java.net.URI.create(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return "Некорректный адрес API";
            }
            if ("https".equalsIgnoreCase(scheme)) {
                return null;
            }
            if ("http".equalsIgnoreCase(scheme)
                    && ("localhost".equalsIgnoreCase(host)
                    || "127.0.0.1".equals(host)
                    || "10.0.2.2".equals(host)
                    || "[::1]".equals(host))) {
                return null;
            }
            return "Для удаленного API разрешен только HTTPS";
        } catch (Exception error) {
            return "Некорректный адрес API";
        }
    }

    @Override
    public void release() {
    }
}
