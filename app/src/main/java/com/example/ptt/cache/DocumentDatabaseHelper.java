package com.example.ptt.cache;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

public final class DocumentDatabaseHelper extends SQLiteOpenHelper {

    static final String DATABASE_NAME = "mobile_digitization.db";
    static final int DATABASE_VERSION = 5;

    static final String TABLE_DOCUMENTS = "documents";
    static final String TABLE_PAGES = "pages";

    static final String COLUMN_DOCUMENT_ID = "id";
    static final String COLUMN_DOCUMENT_TITLE = "title";
    static final String COLUMN_DOCUMENT_CREATED_AT = "created_at";
    static final String COLUMN_DOCUMENT_UPDATED_AT = "updated_at";
    static final String COLUMN_DOCUMENT_STATUS = "status";
    static final String COLUMN_DOCUMENT_RAW_TEXT = "raw_text";
    static final String COLUMN_DOCUMENT_PROCESSED_TEXT = "processed_text";
    static final String COLUMN_DOCUMENT_TEXT_PROCESSING_STATUS = "text_processing_status";
    static final String COLUMN_DOCUMENT_TEXT_PROCESSING_PROVIDER = "text_processing_provider";
    static final String COLUMN_DOCUMENT_TEXT_PROCESSING_ERROR = "text_processing_error";

    static final String COLUMN_PAGE_ID = "_id";
    static final String COLUMN_PAGE_DOCUMENT_ID = "document_id";
    static final String COLUMN_PAGE_INDEX = "page_index";
    static final String COLUMN_PAGE_SOURCE_URI = "source_uri";
    static final String COLUMN_PAGE_TEXT = "text";
    static final String COLUMN_PAGE_PROCESSING_TIME = "processing_time_ms";
    static final String COLUMN_PAGE_STATUS = "status";
    static final String COLUMN_PAGE_ERROR = "error_message";
    static final String COLUMN_PAGE_AVERAGE_CONFIDENCE = "average_confidence";
    static final String COLUMN_PAGE_LINE_COUNT = "recognized_line_count";
    static final String COLUMN_PAGE_MIN_CONFIDENCE = "minimum_confidence";
    static final String COLUMN_PAGE_LOW_CONFIDENCE_COUNT = "low_confidence_line_count";
    static final String COLUMN_PAGE_FROM_CACHE = "from_cache";
    static final String TABLE_OCR_CACHE = "ocr_cache";
    static final String COLUMN_CACHE_IMAGE_HASH = "image_hash";
    static final String COLUMN_CACHE_SOURCE_URI = "source_uri";
    static final String COLUMN_CACHE_TEXT = "text";
    static final String COLUMN_CACHE_AVERAGE_CONFIDENCE = "average_confidence";
    static final String COLUMN_CACHE_LINE_COUNT = "recognized_line_count";
    static final String COLUMN_CACHE_PROCESSING_TIME = "processing_time_ms";
    static final String COLUMN_CACHE_CREATED_AT = "created_at";
    static final String COLUMN_CACHE_ERROR = "error_message";
    static final String COLUMN_CACHE_MIN_CONFIDENCE = "minimum_confidence";
    static final String COLUMN_CACHE_LOW_CONFIDENCE_COUNT = "low_confidence_line_count";

    /**
     * Кэш сырых ответов языковой модели.
     *
     * <p>Хранится именно СЫРОЙ ответ: постобработка и отбраковка
     * применяются при каждом прогоне. Это позволяет менять фильтры,
     * не вызывая модель повторно.
     */
    static final String TABLE_LLM_CACHE = "llm_response_cache";
    static final String COLUMN_LLM_KEY = "cache_key";
    static final String COLUMN_LLM_SOURCE_URI = "source_uri";
    static final String COLUMN_LLM_PROMPT = "prompt";
    static final String COLUMN_LLM_PROMPT_HASH = "prompt_hash";
    static final String COLUMN_LLM_INPUT_MODE = "input_mode";
    static final String COLUMN_LLM_MODEL = "model_name";
    static final String COLUMN_LLM_RAW_RESPONSE = "raw_response";
    static final String COLUMN_LLM_DURATION = "model_duration_ms";
    static final String COLUMN_LLM_CREATED_AT = "created_at";

    DocumentDatabaseHelper(Context context) {
        super(context.getApplicationContext(), DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase database) {
        database.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase database) {
        database.execSQL(
                "CREATE TABLE " + TABLE_DOCUMENTS + " (" +
                        COLUMN_DOCUMENT_ID + " TEXT PRIMARY KEY, " +
                        COLUMN_DOCUMENT_TITLE + " TEXT NOT NULL, " +
                        COLUMN_DOCUMENT_CREATED_AT + " INTEGER NOT NULL, " +
                        COLUMN_DOCUMENT_UPDATED_AT + " INTEGER NOT NULL, " +
                        COLUMN_DOCUMENT_STATUS + " TEXT NOT NULL, " +
                        COLUMN_DOCUMENT_RAW_TEXT + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_DOCUMENT_PROCESSED_TEXT + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_DOCUMENT_TEXT_PROCESSING_STATUS + " TEXT NOT NULL DEFAULT 'NOT_REQUESTED', " +
                        COLUMN_DOCUMENT_TEXT_PROCESSING_PROVIDER + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_DOCUMENT_TEXT_PROCESSING_ERROR + " TEXT NOT NULL DEFAULT ''" +
                        ")"
        );

        database.execSQL(
                "CREATE TABLE " + TABLE_PAGES + " (" +
                        COLUMN_PAGE_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        COLUMN_PAGE_DOCUMENT_ID + " TEXT NOT NULL, " +
                        COLUMN_PAGE_INDEX + " INTEGER NOT NULL, " +
                        COLUMN_PAGE_SOURCE_URI + " TEXT NOT NULL, " +
                        COLUMN_PAGE_TEXT + " TEXT NOT NULL, " +
                        COLUMN_PAGE_PROCESSING_TIME + " INTEGER NOT NULL, " +
                        COLUMN_PAGE_STATUS + " TEXT NOT NULL, " +
                        COLUMN_PAGE_ERROR + " TEXT NOT NULL, " +
                        COLUMN_PAGE_AVERAGE_CONFIDENCE + " REAL NOT NULL DEFAULT 0, " +
                        COLUMN_PAGE_LINE_COUNT + " INTEGER NOT NULL DEFAULT 0, " +
                        COLUMN_PAGE_MIN_CONFIDENCE + " REAL NOT NULL DEFAULT 0, " +
                        COLUMN_PAGE_LOW_CONFIDENCE_COUNT + " INTEGER NOT NULL DEFAULT 0, " +
                        COLUMN_PAGE_FROM_CACHE + " INTEGER NOT NULL DEFAULT 0, " +
                        "FOREIGN KEY(" + COLUMN_PAGE_DOCUMENT_ID + ") " +
                        "REFERENCES " + TABLE_DOCUMENTS + "(" + COLUMN_DOCUMENT_ID + ") " +
                        "ON DELETE CASCADE, " +
                        "UNIQUE(" + COLUMN_PAGE_DOCUMENT_ID + ", " +
                        COLUMN_PAGE_INDEX + ")" +
                        ")"
        );

        database.execSQL(
                "CREATE INDEX idx_pages_document_index " +
                        "ON " + TABLE_PAGES + " (" +
                        COLUMN_PAGE_DOCUMENT_ID + ", " +
                        COLUMN_PAGE_INDEX + ")"
        );

        database.execSQL(
                "CREATE INDEX idx_documents_updated " +
                        "ON " + TABLE_DOCUMENTS + " (" +
                        COLUMN_DOCUMENT_UPDATED_AT + " DESC)"
        );

        createOcrCacheTable(database);
        createLlmCacheTable(database);
    }

    private static void createLlmCacheTable(SQLiteDatabase database) {
        database.execSQL(
                "CREATE TABLE " + TABLE_LLM_CACHE + " (" +
                        COLUMN_LLM_KEY + " TEXT PRIMARY KEY, " +
                        COLUMN_LLM_SOURCE_URI + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_LLM_PROMPT + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_LLM_PROMPT_HASH + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_LLM_INPUT_MODE + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_LLM_MODEL + " TEXT NOT NULL DEFAULT '', " +
                        COLUMN_LLM_RAW_RESPONSE + " TEXT NOT NULL, " +
                        COLUMN_LLM_DURATION + " INTEGER NOT NULL DEFAULT 0, " +
                        COLUMN_LLM_CREATED_AT + " INTEGER NOT NULL" +
                        ")"
        );
    }

    private static void createOcrCacheTable(SQLiteDatabase database) {
        database.execSQL(
                "CREATE TABLE " + TABLE_OCR_CACHE + " (" +
                        COLUMN_CACHE_IMAGE_HASH + " TEXT PRIMARY KEY, " +
                        COLUMN_CACHE_SOURCE_URI + " TEXT NOT NULL, " +
                        COLUMN_CACHE_TEXT + " TEXT NOT NULL, " +
                        COLUMN_CACHE_AVERAGE_CONFIDENCE + " REAL NOT NULL, " +
                        COLUMN_CACHE_LINE_COUNT + " INTEGER NOT NULL, " +
                        COLUMN_CACHE_PROCESSING_TIME + " INTEGER NOT NULL, " +
                        COLUMN_CACHE_CREATED_AT + " INTEGER NOT NULL, " +
                        COLUMN_CACHE_ERROR + " TEXT NOT NULL, " +
                        COLUMN_CACHE_MIN_CONFIDENCE + " REAL NOT NULL DEFAULT 0, " +
                        COLUMN_CACHE_LOW_CONFIDENCE_COUNT + " INTEGER NOT NULL DEFAULT 0" +
                        ")"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            addColumnIfMissing(
                    database,
                    TABLE_PAGES,
                    COLUMN_PAGE_AVERAGE_CONFIDENCE,
                    "REAL NOT NULL DEFAULT 0"
            );
            addColumnIfMissing(
                    database,
                    TABLE_PAGES,
                    COLUMN_PAGE_LINE_COUNT,
                    "INTEGER NOT NULL DEFAULT 0"
            );
            createTableIfMissing(database);
        }
        if (oldVersion < 3) {
            addColumnIfMissing(
                    database,
                    TABLE_PAGES,
                    COLUMN_PAGE_MIN_CONFIDENCE,
                    "REAL NOT NULL DEFAULT 0"
            );
            addColumnIfMissing(
                    database,
                    TABLE_PAGES,
                    COLUMN_PAGE_LOW_CONFIDENCE_COUNT,
                    "INTEGER NOT NULL DEFAULT 0"
            );
            addColumnIfMissing(
                    database,
                    TABLE_PAGES,
                    COLUMN_PAGE_FROM_CACHE,
                    "INTEGER NOT NULL DEFAULT 0"
            );
            createTableIfMissing(database);
            addColumnIfMissing(
                    database,
                    TABLE_OCR_CACHE,
                    COLUMN_CACHE_MIN_CONFIDENCE,
                    "REAL NOT NULL DEFAULT 0"
            );
            addColumnIfMissing(
                    database,
                    TABLE_OCR_CACHE,
                    COLUMN_CACHE_LOW_CONFIDENCE_COUNT,
                    "INTEGER NOT NULL DEFAULT 0"
            );
        }
        if (oldVersion < 4) {
            addColumnIfMissing(
                    database,
                    TABLE_DOCUMENTS,
                    COLUMN_DOCUMENT_RAW_TEXT,
                    "TEXT NOT NULL DEFAULT ''"
            );
            addColumnIfMissing(
                    database,
                    TABLE_DOCUMENTS,
                    COLUMN_DOCUMENT_PROCESSED_TEXT,
                    "TEXT NOT NULL DEFAULT ''"
            );
            addColumnIfMissing(
                    database,
                    TABLE_DOCUMENTS,
                    COLUMN_DOCUMENT_TEXT_PROCESSING_STATUS,
                    "TEXT NOT NULL DEFAULT 'NOT_REQUESTED'"
            );
            addColumnIfMissing(
                    database,
                    TABLE_DOCUMENTS,
                    COLUMN_DOCUMENT_TEXT_PROCESSING_PROVIDER,
                    "TEXT NOT NULL DEFAULT ''"
            );
            addColumnIfMissing(
                    database,
                    TABLE_DOCUMENTS,
                    COLUMN_DOCUMENT_TEXT_PROCESSING_ERROR,
                    "TEXT NOT NULL DEFAULT ''"
            );
        }
        if (oldVersion < 5) {
            // Кэш сырых ответов модели. Существующие данные не трогаются.
            if (!tableExists(database, TABLE_LLM_CACHE)) {
                createLlmCacheTable(database);
            }
        }
    }

    private static void createTableIfMissing(SQLiteDatabase database) {
        if (!tableExists(database, TABLE_OCR_CACHE)) {
            createOcrCacheTable(database);
        }
    }

    private static boolean tableExists(SQLiteDatabase database, String tableName) {
        try (Cursor cursor = database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                new String[]{tableName}
        )) {
            return cursor.moveToFirst();
        }
    }

    private static void addColumnIfMissing(
            SQLiteDatabase database,
            String tableName,
            String columnName,
            String columnDefinition
    ) {
        if (!tableExists(database, tableName) || columnExists(
                database,
                tableName,
                columnName
        )) {
            return;
        }

        database.execSQL(
                "ALTER TABLE " + tableName +
                        " ADD COLUMN " + columnName + " " + columnDefinition
        );
    }

    private static boolean columnExists(
            SQLiteDatabase database,
            String tableName,
            String columnName
    ) {
        try (Cursor cursor = database.rawQuery(
                "PRAGMA table_info(" + tableName + ")",
                null
        )) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                if (columnName.equals(cursor.getString(nameIndex))) {
                    return true;
                }
            }
        }
        return false;
    }
}
