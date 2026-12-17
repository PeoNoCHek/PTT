package com.example.ptt.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

public final class OcrCacheManager {

    /**
     * Версия конвейера OCR — часть ключа кэша. Меняется при любом изменении
     * того, что влияет на итоговый текст страницы. Старые записи не удаляются,
     * но больше не находятся: ключ стал другим.
     *
     * <p>v1 → v2: {@code OcrLayoutFilter.filterByPageMargins()} (отсев обрывков
     * по X-полям) — кэш v1 хранил текст, уже лишённый заголовков и концов абзацев.
     * v2 → v3: нормализация пробелов и склейка регионов строки по геометрии;
     * в ключ добавлен режим детектора Paddle/Surya. v3 → v4: словарный разделитель
     * склеек и исключение основного потока в фильтре ширины. v4 → v5: английский
     * словарь разделителя и bloom только по словоформам OpenCorpora.
     * v5 → v6: ряды ячеек схем и центрированные заголовки в фильтре ширины;
     * пробелы после точки предложения и вокруг тире.
     */
    private static final String OCR_PIPELINE_VERSION = "ppocr-android-v6";

    public static final class CachedOcrResult {
        private final String text;
        private final float averageConfidence;
        private final int recognizedLineCount;
        private final long processingTimeMs;
        private final float minimumConfidence;
        private final int lowConfidenceLineCount;

        CachedOcrResult(
                String text,
                float averageConfidence,
                int recognizedLineCount,
                long processingTimeMs,
                float minimumConfidence,
                int lowConfidenceLineCount
        ) {
            this.text = text == null ? "" : text;
            this.averageConfidence = averageConfidence;
            this.recognizedLineCount = recognizedLineCount;
            this.processingTimeMs = processingTimeMs;
            this.minimumConfidence = minimumConfidence;
            this.lowConfidenceLineCount = lowConfidenceLineCount;
        }

        public String getText() {
            return text;
        }

        public float getAverageConfidence() {
            return averageConfidence;
        }

        public int getRecognizedLineCount() {
            return recognizedLineCount;
        }

        public long getProcessingTimeMs() {
            return processingTimeMs;
        }

        public float getMinimumConfidence() {
            return minimumConfidence;
        }

        public int getLowConfidenceLineCount() {
            return lowConfidenceLineCount;
        }
    }

    private final DocumentDatabaseHelper databaseHelper;

    public OcrCacheManager(Context context) {
        // Общий helper: одно соединение к БД на всё приложение.
        databaseHelper = DatabaseProvider
                .getInstance(context)
                .getHelper();
    }

    public synchronized CachedOcrResult getCachedResult(String imageHash) {
        return getCachedResult(imageHash, "");
    }

    /**
     * Ищет результат в кэше для конкретного режима детектора.
     *
     * @param detector режим детектора ({@code paddle}/{@code surya}/
     *                 {@code hybrid}); пустая строка — ключ без детектора
     */
    public synchronized CachedOcrResult getCachedResult(
            String imageHash,
            String detector
    ) {
        if (imageHash == null || imageHash.isEmpty()) {
            return null;
        }

        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        String cacheKey = buildCacheKey(imageHash, detector);
        try (Cursor cursor = database.query(
                DocumentDatabaseHelper.TABLE_OCR_CACHE,
                null,
                DocumentDatabaseHelper.COLUMN_CACHE_IMAGE_HASH + " = ?",
                new String[]{cacheKey},
                null,
                null,
                null
        )) {
            if (!cursor.moveToFirst()) {
                return null;
            }

            String text = cursor.getString(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_TEXT
                    )
            );
            float confidence = cursor.getFloat(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_AVERAGE_CONFIDENCE
                    )
            );
            int lineCount = cursor.getInt(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_LINE_COUNT
                    )
            );
            long processingTime = cursor.getLong(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_PROCESSING_TIME
                    )
            );
            float minimumConfidence = cursor.getFloat(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_MIN_CONFIDENCE
                    )
            );
            int lowConfidenceLineCount = cursor.getInt(
                    cursor.getColumnIndexOrThrow(
                            DocumentDatabaseHelper.COLUMN_CACHE_LOW_CONFIDENCE_COUNT
                    )
            );

            return new CachedOcrResult(
                    text,
                    confidence,
                    lineCount,
                    processingTime,
                    minimumConfidence,
                    lowConfidenceLineCount
            );
        }
    }

    public synchronized void saveCachedResult(
            String imageHash,
            String sourceUri,
            String text,
            float averageConfidence,
            int recognizedLineCount,
            long processingTimeMs,
            float minimumConfidence,
            int lowConfidenceLineCount
    ) {
        saveCachedResult(
                imageHash,
                sourceUri,
                text,
                averageConfidence,
                recognizedLineCount,
                processingTimeMs,
                minimumConfidence,
                lowConfidenceLineCount,
                ""
        );
    }

    /**
     * @param detector режим детектора ({@code paddle}/{@code surya}/
     *                 {@code hybrid}); пустая строка — ключ без детектора
     */
    public synchronized void saveCachedResult(
            String imageHash,
            String sourceUri,
            String text,
            float averageConfidence,
            int recognizedLineCount,
            long processingTimeMs,
            float minimumConfidence,
            int lowConfidenceLineCount,
            String detector
    ) {
        if (imageHash == null || imageHash.isEmpty()) {
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            return;
        }

        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_IMAGE_HASH,
                buildCacheKey(imageHash, detector)
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_SOURCE_URI,
                sourceUri == null ? "" : sourceUri
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_TEXT,
                text == null ? "" : text
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_AVERAGE_CONFIDENCE,
                averageConfidence
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_LINE_COUNT,
                recognizedLineCount
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_PROCESSING_TIME,
                processingTimeMs
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_CREATED_AT,
                System.currentTimeMillis()
        );
        values.put(DocumentDatabaseHelper.COLUMN_CACHE_ERROR, "");
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_MIN_CONFIDENCE,
                minimumConfidence
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_CACHE_LOW_CONFIDENCE_COUNT,
                lowConfidenceLineCount
        );

        database.insertWithOnConflict(
                DocumentDatabaseHelper.TABLE_OCR_CACHE,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
        );
    }

    /**
     * Нужно после изменения фильтров или предобработки: ключ кэша
     * не учитывает их версию, поэтому старые записи возвращают текст
     * по прежним правилам.
     *
     * @return количество удалённых записей
     */
    public synchronized int clear() {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        return database.delete(
                DocumentDatabaseHelper.TABLE_OCR_CACHE,
                null,
                null
        );
    }

    /**
     * Ничего не делает: соединение общее для всего приложения.
     * Метод сохранён для совместимости со старыми вызовами.
     */
    public void close() {
        // Соединение закрывает система вместе с процессом.
    }

    private static String buildCacheKey(String imageHash, String detector) {
        String suffix = detector == null || detector.isEmpty()
                ? ""
                : detector + ":";
        return OCR_PIPELINE_VERSION + ":" + suffix + imageHash;
    }
}
