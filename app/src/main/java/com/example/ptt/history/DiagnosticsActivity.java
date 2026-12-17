package com.example.ptt.history;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;

import com.example.ptt.R;

/**
 * Экран диагностики последней обработки: отчёт {@code LocalProcessingReport} —
 * бэкенд, время загрузки, шаги с длинами входа/выхода, промпт и результат.
 *
 * <p>В базу отчёт не сохраняется: описывает конкретный прогон и теряется
 * при перезапуске. Полный текст можно скопировать в буфер обмена.
 */
public final class DiagnosticsActivity extends AppCompatActivity {

    public static final String EXTRA_REPORT = "extra_report";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_diagnostics);
        com.example.ptt.util.SystemBars.apply(this);

        TextView reportText = findViewById(R.id.diagnosticsText);
        Button copyButton = findViewById(R.id.diagnosticsCopyButton);
        Button closeButton = findViewById(R.id.diagnosticsCloseButton);

        String report = getIntent().getStringExtra(EXTRA_REPORT);
        if (report == null || report.trim().isEmpty()) {
            reportText.setText("Отчёт пуст.\n\n"
                    + "Запустите обработку документа, чтобы собрать диагностику.");
            copyButton.setEnabled(false);
        } else {
            reportText.setText(report);
        }

        copyButton.setOnClickListener(view -> copyToClipboard(reportText.getText()));
        closeButton.setOnClickListener(view -> finish());
    }

    private void copyToClipboard(CharSequence content) {
        if (content == null || content.length() == 0) {
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(
                Context.CLIPBOARD_SERVICE
        );
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(
                ClipData.newPlainText("Диагностика обработки", content)
        );
        Toast.makeText(this, "Отчёт скопирован", Toast.LENGTH_SHORT).show();
    }
}
