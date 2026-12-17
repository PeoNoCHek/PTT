package com.example.ptt.history;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.ptt.R;
import com.example.ptt.cache.Document;
import com.example.ptt.cache.StorageManager;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class RecentDocumentsActivity extends AppCompatActivity {

    private StorageManager storageManager;
    private ExecutorService executor;
    private RecentDocumentAdapter adapter;
    private TextView emptyText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_recent_documents);
        com.example.ptt.util.SystemBars.apply(this);

        emptyText = findViewById(R.id.recentEmpty);
        RecyclerView recyclerView = findViewById(R.id.recentRecycler);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));

        adapter = new RecentDocumentAdapter(document ->
                openDocument(document)
        );
        recyclerView.setAdapter(adapter);

        storageManager = new StorageManager(this);
        executor = Executors.newSingleThreadExecutor();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadDocuments();
    }

    private void loadDocuments() {
        executor.execute(() -> {
            List<Document> documents = storageManager.getRecentDocuments(100);
            runOnUiThread(() -> {
                adapter.submitDocuments(documents);
                emptyText.setVisibility(
                        documents.isEmpty() ? View.VISIBLE : View.GONE
                );
            });
        });
    }

    private void openDocument(Document document) {
        Intent intent = new Intent(this, DocumentViewerActivity.class);
        intent.putExtra(
                DocumentViewerActivity.EXTRA_DOCUMENT_ID,
                document.getId()
        );
        startActivity(intent);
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
