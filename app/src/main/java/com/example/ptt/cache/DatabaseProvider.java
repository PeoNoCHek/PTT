package com.example.ptt.cache;

import android.content.Context;

/**
 * Единая точка доступа к {@link DocumentDatabaseHelper}.
 *
 * <p>Раньше {@link StorageManager} и {@link OcrCacheManager} создавали каждый
 * свой экземпляр helper'а: два независимых соединения к одной базе и два
 * экземпляра схемы в памяти. При одновременной записи второй писатель получал
 * {@code SQLITE_BUSY}. Теперь helper общий — один на приложение.
 *
 * <p>Хранится application context. Соединение живёт столько же, сколько
 * процесс приложения; закрывать вручную не нужно.
 */
public final class DatabaseProvider {

    private static volatile DatabaseProvider instance;

    private final DocumentDatabaseHelper helper;

    private DatabaseProvider(Context context) {
        this.helper = new DocumentDatabaseHelper(context.getApplicationContext());
    }

    public static DatabaseProvider getInstance(Context context) {
        DatabaseProvider local = instance;
        if (local == null) {
            synchronized (DatabaseProvider.class) {
                local = instance;
                if (local == null) {
                    local = new DatabaseProvider(context);
                    instance = local;
                }
            }
        }
        return local;
    }

    public DocumentDatabaseHelper getHelper() {
        return helper;
    }
}
