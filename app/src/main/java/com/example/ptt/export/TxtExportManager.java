package com.example.ptt.export;

import android.content.Context;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Экспорт документа в текстовый файл (UTF-8): заголовок, пустая строка,
 * затем текст без изменений.
 */
public final class TxtExportManager {

    private static final byte[] UTF8_BOM = {
            (byte) 0xEF, (byte) 0xBB, (byte) 0xBF
    };

    /**
     * @param context     контекст для доступа к ContentResolver
     * @param destination Uri, полученный через SAF (CreateDocument)
     * @param title       название документа
     * @param text        текст документа
     * @throws IOException если открыть поток назначения не удалось
     */
    public void export(
            Context context,
            Uri destination,
            String title,
            String text
    ) throws IOException {
        if (destination == null) {
            throw new IOException("Destination is not specified");
        }
        if (context == null) {
            throw new IOException("Context is not specified");
        }

        String content = buildContent(title, text);
        try (OutputStream output =
                     context.getContentResolver().openOutputStream(destination)) {
            if (output == null) {
                throw new IOException("Unable to open destination");
            }
            // BOM помогает Windows-редакторам определить UTF-8.
            output.write(UTF8_BOM);
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    private String buildContent(String title, String text) {
        String safeTitle = title == null ? "" : title.trim();
        String safeText = text == null ? "" : text;
        if (safeTitle.isEmpty()) {
            return safeText;
        }
        return safeTitle + "\n\n" + safeText;
    }
}
