package com.example.ptt.export;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public final class PdfExportManager {

    private static final int PAGE_WIDTH = 595;
    private static final int PAGE_HEIGHT = 842;
    private static final int MARGIN = 40;

    public void export(
            Context context,
            Uri destination,
            String title,
            String text
    ) throws IOException {
        if (destination == null) {
            throw new IOException("Destination is not specified");
        }

        String safeTitle = title == null || title.trim().isEmpty()
                ? "Document"
                : title.trim();
        String safeText = text == null ? "" : text;

        PdfDocument document = new PdfDocument();
        Paint titlePaint = new Paint();
        titlePaint.setAntiAlias(true);
        titlePaint.setTextSize(18f);
        titlePaint.setFakeBoldText(true);

        Paint textPaint = new Paint();
        textPaint.setAntiAlias(true);
        textPaint.setTextSize(12f);

        List<String> lines = buildLines(
                safeTitle,
                safeText,
                titlePaint,
                textPaint
        );

        int pageNumber = 1;
        int lineIndex = 0;
        while (lineIndex < lines.size()) {
            PdfDocument.PageInfo pageInfo =
                    new PdfDocument.PageInfo.Builder(
                            PAGE_WIDTH,
                            PAGE_HEIGHT,
                            pageNumber
                    ).create();
            PdfDocument.Page page = document.startPage(pageInfo);
            Canvas canvas = page.getCanvas();
            int y = MARGIN + 20;

            while (lineIndex < lines.size() && y <= PAGE_HEIGHT - MARGIN) {
                String line = lines.get(lineIndex);
                Paint paint = lineIndex == 0 ? titlePaint : textPaint;
                canvas.drawText(line, MARGIN, y, paint);
                y += lineIndex == 0 ? 28 : 18;
                lineIndex++;
            }

            document.finishPage(page);
            pageNumber++;
        }

        if (lines.isEmpty()) {
            PdfDocument.PageInfo pageInfo =
                    new PdfDocument.PageInfo.Builder(
                            PAGE_WIDTH,
                            PAGE_HEIGHT,
                            1
                    ).create();
            PdfDocument.Page page = document.startPage(pageInfo);
            Canvas canvas = page.getCanvas();
            canvas.drawText(safeTitle, MARGIN, MARGIN + 20, titlePaint);
            document.finishPage(page);
        }

        try (OutputStream stream =
                     context.getContentResolver().openOutputStream(destination)) {
            if (stream == null) {
                document.close();
                throw new IOException("Unable to open destination");
            }
            document.writeTo(stream);
        } finally {
            document.close();
        }
    }

    private List<String> buildLines(
            String title,
            String text,
            Paint titlePaint,
            Paint textPaint
    ) {
        List<String> lines = new ArrayList<>();
        lines.addAll(wrapText(title, titlePaint));
        lines.add("");

        String[] paragraphs = text.split("\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isEmpty()) {
                lines.add("");
            } else {
                lines.addAll(wrapText(paragraph, textPaint));
            }
        }

        return lines;
    }

    private List<String> wrapText(String text, Paint paint) {
        List<String> result = new ArrayList<>();
        String[] words = text.trim().split("\\s+");
        if (words.length == 0 || text.trim().isEmpty()) {
            return result;
        }

        int availableWidth = PAGE_WIDTH - MARGIN * 2;
        StringBuilder line = new StringBuilder();

        for (String word : words) {
            String candidate = line.length() == 0
                    ? word
                    : line + " " + word;
            if (paint.measureText(candidate) <= availableWidth) {
                line.setLength(0);
                line.append(candidate);
            } else {
                if (line.length() > 0) {
                    result.add(line.toString());
                }
                line.setLength(0);
                line.append(word);
            }
        }

        if (line.length() > 0) {
            result.add(line.toString());
        }
        return result;
    }
}
