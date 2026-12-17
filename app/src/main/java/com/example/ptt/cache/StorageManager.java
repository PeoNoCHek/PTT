package com.example.ptt.cache;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.List;

public final class StorageManager {

    private final DocumentDatabaseHelper databaseHelper;

    public StorageManager(Context context) {
        // Общий helper на всё приложение: один экземпляр схемы
        // и одно соединение вместо двух независимых.
        databaseHelper = DatabaseProvider
                .getInstance(context)
                .getHelper();
    }

    public synchronized void insertDocument(Document document) {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        ContentValues values = documentContentValues(document);

        database.insertWithOnConflict(
                DocumentDatabaseHelper.TABLE_DOCUMENTS,
                null,
                values,
                SQLiteDatabase.CONFLICT_IGNORE
        );
    }

    public synchronized void updateDocumentStatus(
            String documentId,
            Document.Status status,
            long updatedAtMillis
    ) {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(DocumentDatabaseHelper.COLUMN_DOCUMENT_STATUS, status.name());
        values.put(DocumentDatabaseHelper.COLUMN_DOCUMENT_UPDATED_AT, updatedAtMillis);

        database.update(
                DocumentDatabaseHelper.TABLE_DOCUMENTS,
                values,
                DocumentDatabaseHelper.COLUMN_DOCUMENT_ID + " = ?",
                new String[]{documentId}
        );
    }

    public synchronized void savePageResult(
            String documentId,
            PageResult pageResult
    ) {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        ContentValues values = pageContentValues(documentId, pageResult);

        database.insertWithOnConflict(
                DocumentDatabaseHelper.TABLE_PAGES,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
        );
    }

    public synchronized void saveDocument(Document document) {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        database.beginTransaction();

        try {
            database.insertWithOnConflict(
                    DocumentDatabaseHelper.TABLE_DOCUMENTS,
                    null,
                    documentContentValues(document),
                    SQLiteDatabase.CONFLICT_REPLACE
            );

            database.delete(
                    DocumentDatabaseHelper.TABLE_PAGES,
                    DocumentDatabaseHelper.COLUMN_PAGE_DOCUMENT_ID + " = ?",
                    new String[]{document.getId()}
            );

            for (PageResult page : document.getPages()) {
                database.insert(
                        DocumentDatabaseHelper.TABLE_PAGES,
                        null,
                        pageContentValues(document.getId(), page)
                );
            }

            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    public synchronized Document getDocument(String documentId) {
        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        Document document = null;

        try (Cursor cursor = database.query(
                DocumentDatabaseHelper.TABLE_DOCUMENTS,
                null,
                DocumentDatabaseHelper.COLUMN_DOCUMENT_ID + " = ?",
                new String[]{documentId},
                null,
                null,
                null
        )) {
            if (cursor.moveToFirst()) {
                document = documentFromCursor(cursor, getPages(documentId));
            }
        }

        return document;
    }

    public synchronized List<Document> getRecentDocuments(int limit) {
        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        List<Document> documents = new ArrayList<>();

        try (Cursor cursor = database.query(
                DocumentDatabaseHelper.TABLE_DOCUMENTS,
                null,
                null,
                null,
                null,
                null,
                DocumentDatabaseHelper.COLUMN_DOCUMENT_UPDATED_AT + " DESC",
                Integer.toString(Math.max(1, limit))
        )) {
            while (cursor.moveToNext()) {
                String documentId = cursor.getString(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_DOCUMENT_ID
                        )
                );
                documents.add(documentFromCursor(cursor, getPages(documentId)));
            }
        }

        return documents;
    }

    public synchronized void deleteDocument(String documentId) {
        SQLiteDatabase database = databaseHelper.getWritableDatabase();
        database.delete(
                DocumentDatabaseHelper.TABLE_DOCUMENTS,
                DocumentDatabaseHelper.COLUMN_DOCUMENT_ID + " = ?",
                new String[]{documentId}
        );
    }

    /**
     * Ничего не делает: соединение общее для всего приложения.
     * Метод сохранён для совместимости со старыми вызовами.
     */
    public void close() {
        // Соединение закрывает система вместе с процессом.
        // Закрытие здесь сломало бы работу OcrCacheManager.
    }

    private List<PageResult> getPages(String documentId) {
        SQLiteDatabase database = databaseHelper.getReadableDatabase();
        List<PageResult> pages = new ArrayList<>();

        try (Cursor cursor = database.query(
                DocumentDatabaseHelper.TABLE_PAGES,
                null,
                DocumentDatabaseHelper.COLUMN_PAGE_DOCUMENT_ID + " = ?",
                new String[]{documentId},
                null,
                null,
                DocumentDatabaseHelper.COLUMN_PAGE_INDEX + " ASC"
        )) {
            while (cursor.moveToNext()) {
                int pageIndex = cursor.getInt(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_INDEX
                        )
                );
                String sourceUri = cursor.getString(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_SOURCE_URI
                        )
                );
                String text = cursor.getString(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_TEXT
                        )
                );
                long processingTime = cursor.getLong(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_PROCESSING_TIME
                        )
                );
                PageResult.Status status = PageResult.Status.valueOf(
                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        DocumentDatabaseHelper.COLUMN_PAGE_STATUS
                                )
                        )
                );
                String errorMessage = cursor.getString(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_ERROR
                        )
                );
                float averageConfidence = cursor.getFloat(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_AVERAGE_CONFIDENCE
                        )
                );
                int recognizedLineCount = cursor.getInt(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_LINE_COUNT
                        )
                );
                float minimumConfidence = cursor.getFloat(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_MIN_CONFIDENCE
                        )
                );
                int lowConfidenceLineCount = cursor.getInt(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_LOW_CONFIDENCE_COUNT
                        )
                );
                boolean fromCache = cursor.getInt(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_PAGE_FROM_CACHE
                        )
                ) == 1;

                pages.add(new PageResult(
                        pageIndex,
                        sourceUri,
                        text,
                        processingTime,
                        status,
                        errorMessage,
                        averageConfidence,
                        recognizedLineCount,
                        minimumConfidence,
                        lowConfidenceLineCount,
                        fromCache
                ));
            }
        }

        return pages;
    }

    private static Document documentFromCursor(
            Cursor cursor,
            List<PageResult> pages
    ) {
        String id = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_ID
                )
        );
        String title = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_TITLE
                )
        );
        long createdAt = cursor.getLong(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_CREATED_AT
                )
        );
        long updatedAt = cursor.getLong(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_UPDATED_AT
                )
        );
        Document.Status status = Document.Status.valueOf(
                cursor.getString(
                        cursor.getColumnIndexOrThrow(
                                DocumentDatabaseHelper.COLUMN_DOCUMENT_STATUS
                        )
                )
        );
        String rawText = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_RAW_TEXT
                )
        );
        String processedText = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_PROCESSED_TEXT
                )
        );
        Document.TextProcessingStatus textProcessingStatus =
                Document.TextProcessingStatus.valueOf(
                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_STATUS
                                )
                        )
                );
        String textProcessingProvider = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_PROVIDER
                )
        );
        String textProcessingError = cursor.getString(
                cursor.getColumnIndexOrThrow(
                        DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_ERROR
                )
        );

        return new Document(
                id,
                title,
                createdAt,
                updatedAt,
                status,
                pages,
                rawText,
                processedText,
                textProcessingStatus,
                textProcessingProvider,
                textProcessingError
        );
    }

    private static ContentValues documentContentValues(Document document) {
        ContentValues values = new ContentValues();
        values.put(DocumentDatabaseHelper.COLUMN_DOCUMENT_ID, document.getId());
        values.put(DocumentDatabaseHelper.COLUMN_DOCUMENT_TITLE, document.getTitle());
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_CREATED_AT,
                document.getCreatedAtMillis()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_UPDATED_AT,
                document.getUpdatedAtMillis()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_STATUS,
                document.getStatus().name()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_RAW_TEXT,
                document.getRawText()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_PROCESSED_TEXT,
                document.getProcessedText()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_STATUS,
                document.getTextProcessingStatus().name()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_PROVIDER,
                document.getTextProcessingProvider()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_DOCUMENT_TEXT_PROCESSING_ERROR,
                document.getTextProcessingError()
        );
        return values;
    }

    private static ContentValues pageContentValues(
            String documentId,
            PageResult pageResult
    ) {
        ContentValues values = new ContentValues();
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_DOCUMENT_ID,
                documentId
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_INDEX,
                pageResult.getPageIndex()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_SOURCE_URI,
                pageResult.getSourceUri()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_TEXT,
                pageResult.getText()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_PROCESSING_TIME,
                pageResult.getProcessingTimeMs()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_STATUS,
                pageResult.getStatus().name()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_ERROR,
                pageResult.getErrorMessage()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_AVERAGE_CONFIDENCE,
                pageResult.getAverageConfidence()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_LINE_COUNT,
                pageResult.getRecognizedLineCount()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_MIN_CONFIDENCE,
                pageResult.getMinimumConfidence()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_LOW_CONFIDENCE_COUNT,
                pageResult.getLowConfidenceLineCount()
        );
        values.put(
                DocumentDatabaseHelper.COLUMN_PAGE_FROM_CACHE,
                pageResult.isFromCache() ? 1 : 0
        );
        return values;
    }
}
