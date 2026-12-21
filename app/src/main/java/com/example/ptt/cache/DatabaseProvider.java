package com.example.ptt.cache;

import android.content.Context;

/** Единая точка доступа к DocumentDatabaseHelper. */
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
