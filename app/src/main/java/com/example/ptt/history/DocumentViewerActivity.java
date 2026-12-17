package com.example.ptt.history;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.ptt.R;
import com.example.ptt.cache.Document;
import com.example.ptt.cache.StorageManager;
import com.example.ptt.export.EpubExportManager;
import com.example.ptt.export.PdfExportManager;
import com.example.ptt.export.TxtExportManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DocumentViewerActivity extends AppCompatActivity {

    public static final String EXTRA_DOCUMENT_ID = "extra_document_id";

    private enum ExportFormat {
        PDF,
        EPUB,
        TXT
    }

    private StorageManager storageManager;
    private ExecutorService executor;
    private TextView titleText;
    private TextView metaText;
    private TextView resultText;
    private Document currentDocument;
    private ExportFormat launchingFormat;
    private ActivityResultLauncher<String> createDocumentLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_document_viewer);
        com.example.ptt.util.SystemBars.apply(this);

        titleText = findViewById(R.id.viewerTitle);
        metaText = findViewById(R.id.viewerMeta);
        resultText = findViewById(R.id.viewerText);
        Button exportButton = findViewById(R.id.exportButton);

        // MIME-тип выбирается по названию файла (расширению), которое передаётся
        // в launch(). Так SAF корректно сохраняет файл с нужным типом.
        createDocumentLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/octet-stream") {
                    @NonNull
                    @Override
                    public Intent createIntent(
                            @NonNull Context context,
                            @NonNull String input
                    ) {
                        Intent intent = super.createIntent(context, input);
                        String mimeType = resolveMimeType(input);
                        intent.setType(mimeType);
                        return intent;
                    }
                },
                uri -> {
                    ExportFormat format = launchingFormat;
                    launchingFormat = null;
                    if (uri == null || currentDocument == null || format == null) {
                        return;
                    }
                    exportDocument(format, uri);
                }
        );

        exportButton.setOnClickListener(view -> {
            if (currentDocument == null) {
                Toast.makeText(this, "Документ ещё не загружен", Toast.LENGTH_SHORT).show();
                return;
            }
            showExportDialog();
        });

        storageManager = new StorageManager(this);
        executor = Executors.newSingleThreadExecutor();

        String documentId = getIntent().getStringExtra(EXTRA_DOCUMENT_ID);
        if (documentId == null || documentId.isEmpty()) {
            titleText.setText("Документ не найден");
            return;
        }

        loadDocument(documentId);
    }

    private void showExportDialog() {
        final CharSequence[] options = {
                "PDF (.pdf)",
                "EPUB (.epub)",
                "Текст (.txt)"
        };

        new AlertDialog.Builder(this)
                .setTitle("Формат экспорта")
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            launchExport(ExportFormat.PDF, ".pdf");
                            break;
                        case 1:
                            launchExport(ExportFormat.EPUB, ".epub");
                            break;
                        case 2:
                        default:
                            launchExport(ExportFormat.TXT, ".txt");
                            break;
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void launchExport(
            ExportFormat format,
            String extension
    ) {
        if (currentDocument == null) {
            return;
        }
        launchingFormat = format;
        createDocumentLauncher.launch(
                safeFileName(currentDocument.getTitle()) + extension
        );
    }

    private static String resolveMimeType(String fileName) {
        if (fileName == null) {
            return "application/octet-stream";
        }
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (lower.endsWith(".epub")) {
            return "application/epub+zip";
        }
        if (lower.endsWith(".txt")) {
            return "text/plain";
        }
        return "application/octet-stream";
    }

    private void exportDocument(ExportFormat format, Uri uri) {
        Document document = currentDocument;
        if (document == null) {
            return;
        }

        String text = document.getProcessedText();
        if (text.isEmpty()) {
            text = document.getRawText();
        }
        final String exportText = text;
        final String title = document.getTitle();

        executor.execute(() -> {
            try {
                switch (format) {
                    case EPUB:
                        new EpubExportManager().export(
                                this,
                                uri,
                                title,
                                exportText
                        );
                        break;
                    case TXT:
                        new TxtExportManager().export(
                                this,
                                uri,
                                title,
                                exportText
                        );
                        break;
                    case PDF:
                    default:
                        new PdfExportManager().export(
                                this,
                                uri,
                                title,
                                exportText
                        );
                        break;
                }

                runOnUiThread(() -> Toast.makeText(
                        this,
                        toastMessage(format),
                        Toast.LENGTH_SHORT
                ).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(
                        this,
                        "Ошибка экспорта: " + format.name(),
                        Toast.LENGTH_LONG
                ).show());
            }
        });
    }

    private static String toastMessage(ExportFormat format) {
        switch (format) {
            case EPUB:
                return "EPUB сохранён";
            case TXT:
                return "TXT сохранён";
            case PDF:
            default:
                return "PDF сохранён";
        }
    }

    private void loadDocument(String documentId) {
        executor.execute(() -> {
            Document document = storageManager.getDocument(documentId);
            runOnUiThread(() -> showDocument(document));
        });
    }

    private void showDocument(Document document) {
        currentDocument = document;
        if (document == null) {
            titleText.setText("Документ не найден");
            metaText.setText("");
            resultText.setText("");
            return;
        }

        titleText.setText(document.getTitle());
        String date = new SimpleDateFormat(
                "dd.MM.yyyy HH:mm",
                Locale.getDefault()
        ).format(new Date(document.getUpdatedAtMillis()));
        metaText.setText(
                date
                        + "  •  "
                        + document.getPageCount()
                        + " стр."
                        + "  •  "
                        + document.getRecognizedLineCount()
                        + " строк"
                        + "  •  "
                        + qualityText(document)
                        + "  •  "
                        + textProcessingText(document)
        );
        String processed = document.getProcessedText();
        if (!processed.isEmpty()) {
            resultText.setText(processed);
        } else {
            resultText.setText(document.getRawText());
        }
    }

    private static String qualityText(Document document) {
        if (document.getRecognizedLineCount() == 0) {
            return "confidence: нет строк";
        }

        int percent = Math.round(document.getAverageConfidence() * 100);
        int lowCount = document.getLowConfidenceLineCount();
        return "Средняя confidence: " + percent + "%"
                + ", сомнительных строк: " + lowCount
                + ", из кэша: " + document.getCachedPageCount();
    }

    private static String textProcessingText(Document document) {
        switch (document.getTextProcessingStatus()) {
            case COMPLETED:
                return "текст обработан: "
                        + (document.getTextProcessingProvider().isEmpty()
                        ? "нейросеть"
                        : document.getTextProcessingProvider());
            case FAILED:
                return "обработка текста с ошибкой";
            case PENDING:
                return "текст обрабатывается";
            case NOT_REQUESTED:
            default:
                return "исходный OCR-текст";
        }
    }

    private static String safeFileName(String title) {
        if (title == null) {
            return "document";
        }
        String safe = title
                .replaceAll("[\\\\/:*?\"<>|]", "_")
                .replaceAll("\\s+", "_")
                .trim();
        return safe.isEmpty() ? "document" : safe;
    }

    @Override
    protected void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
        }
        if (storageManager != null) {
            storageManager.close();
        }
        super.onDestroy();
    }
}
