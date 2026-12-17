package com.example.ptt.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Кэш сырых ответов языковой модели — до постобработки и отбраковки. Решение
 * принципиальное: фильтры меняются чаще моделей, и хочется перепрогнать документ
 * через новые фильтры за секунды, не вызывая модель на 20 минут.
 *
 * <p>Ключ — SHA-256 от: содержимого страницы, промпта, режима входа
 * и имени модели (E2B/E4B дают разные ответы).
 *
 * <p><b>Чего в ключе нет:</b> версий фильтров, порогов отбраковки, температуры —
 * всё это применяется после получения сырого ответа, смена любого фильтра
 * не инвалидирует кэш. <b>Что не кэшируется:</b> пустые ответы — это ошибка,
 * при повторном прогоне модель стоит попробовать снова.
 */
public final class LlmResponseCache {

    private static final String TAG = "LlmResponseCache";

    private final DocumentDatabaseHelper databaseHelper;

    public LlmResponseCache(Context context) {
        databaseHelper = DatabaseProvider
                .getInstance(context)
                .getHelper();
    }

    public static final class CachedResponse {
        private final String rawResponse;
        private final String modelName;
        private final long durationMs;
        private final long createdAt;

        CachedResponse(
                String rawResponse,
                String modelName,
                long durationMs,
                long createdAt
        ) {
            this.rawResponse = rawResponse == null ? "" : rawResponse;
            this.modelName = modelName == null ? "" : modelName;
            this.durationMs = durationMs;
            this.createdAt = createdAt;
        }

        public String getRawResponse() {
            return rawResponse;
        }

        public String getModelName() {
            return modelName;
        }

        public long getDurationMs() {
            return durationMs;
        }

        public long getCreatedAt() {
            return createdAt;
        }
    }

    /**
     * @param imageHash  SHA-256 содержимого страницы
     * @param prompt     промпт целиком
     * @param inputMode  режим входа
     * @param modelName  имя модели
     */
    public static String buildKey(
            String imageHash,
            String prompt,
            String inputMode,
            String modelName
    ) {
        String source = (imageHash == null ? "" : imageHash)
                + '\u0001'
                + (prompt == null ? "" : prompt)
                + '\u0001'
                + (inputMode == null ? "" : inputMode)
                + '\u0001'
                + (modelName == null ? "" : modelName);
        return sha256(source);
    }

    public static String hashPrompt(String prompt) {
        return sha256(prompt == null ? "" : prompt);
    }

    /** Ищет сырой ответ в кэше. Возвращает {@code null}, если записи нет. */
    public synchronized CachedResponse get(String cacheKey) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return null;
        }

        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        try (Cursor cursor = database.query(
                DocumentDatabaseHelper.TABLE_LLM_CACHE,
                null,
                DocumentDatabaseHelper.COLUMN_LLM_KEY + " = ?",
                new String[]{cacheKey},
                null,
                null,
                null
        )) {
            if (!cursor.moveToFirst()) {
                return null;
            }

            String rawResponse = cursor.getString(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_LLM_RAW_RESPONSE
                    )
            );
            if (rawResponse == null || rawResponse.trim().isEmpty()) {
                // Подстраховка: пустые ответы не должны были попасть в кэш.
                return null;
            }

            String modelName = cursor.getString(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_LLM_MODEL
                    )
            );
            long durationMs = cursor.getLong(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_LLM_DURATION
                    )
            );
            long createdAt = cursor.getLong(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_LLM_CREATED_AT
                    )
            );

            return new CachedResponse(
                    rawResponse,
                    modelName,
                    durationMs,
                    createdAt
            );
        } catch (Exception error) {
            Log.w(TAG, "Не удалось прочитать кэш ответов", error);
            return null;
        }
    }

    /**
     * Пустой ответ не сохраняется: это ошибка генерации, а не результат.
     */
    public synchronized void put(
            String cacheKey,
            String sourceUri,
            String prompt,
            String inputMode,
            String modelName,
            String rawResponse,
            long durationMs
    ) {
        if (cacheKey == null || cacheKey.isEmpty()) {
            return;
        }
        if (rawResponse == null || rawResponse.trim().isEmpty()) {
            Log.i(TAG, "Пустой ответ модели не кэшируется");
            return;
        }

        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(DocumentDatabaseHelper.COLUMN_LLM_KEY, cacheKey);
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_SOURCE_URI,
                sourceUri == null ? "" : sourceUri
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_PROMPT,
                prompt == null ? "" : prompt
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_PROMPT_HASH,
                hashPrompt(prompt)
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_INPUT_MODE,
                inputMode == null ? "" : inputMode
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_MODEL,
                modelName == null ? "" : modelName
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_RAW_RESPONSE,
                rawResponse
        );
        values.put(DocumentDatabaseHelper.COLUMN_LLM_DURATION, durationMs);
        values.put(
                DocumentDatabaseHelper.COLUMN_LLM_CREATED_AT,
                System.currentTimeMillis()
        );

        database.insertWithOnConflict(
                DocumentDatabaseHelper.TABLE_LLM_CACHE,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
        );
    }

    public synchronized int getSize() {
        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        try (Cursor cursor = database.rawQuery(
                "SELECT COUNT(*) FROM " + DocumentDatabaseHelper.TABLE_LLM_CACHE,
                null
        )) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    public synchronized void clear() {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        database.delete(DocumentDatabaseHelper.TABLE_LLM_CACHE, null, null);
        Log.i(TAG, "Кэш ответов модели очищен");
    }

    /**
     * Удаляет самые старые записи, оставляя не более {@code keep} штук,
     * чтобы кэш не рос бесконечно.
     */
    public synchronized void trim(int keep) {
        if (keep <= 0) {
            clear();
            return;
        }

        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        database.execSQL(
                "DELETE FROM " + DocumentDatabaseHelper.TABLE_LLM_CACHE +
                        " WHERE " + DocumentDatabaseHelper.COLUMN_LLM_KEY +
                        " NOT IN (SELECT " + DocumentDatabaseHelper.COLUMN_LLM_KEY +
                        " FROM " + DocumentDatabaseHelper.TABLE_LLM_CACHE +
                        " ORDER BY " + DocumentDatabaseHelper.COLUMN_LLM_CREATED_AT +
                        " DESC LIMIT " + keep + ")"
        );
    }

    public void close() {
        // Соединение закрывает система вместе с процессом.
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte item : hash) {
                result.append(String.format(Locale.US, "%02x", item & 0xff));
            }
            return result.toString();
        } catch (Exception error) {
            throw new IllegalStateException("SHA-256 недоступен", error);
        }
    }
}
