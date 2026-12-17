package com.example.ptt.history;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.ptt.R;
import com.example.ptt.cache.Document;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class RecentDocumentAdapter
        extends RecyclerView.Adapter<RecentDocumentAdapter.ViewHolder> {

    public interface OnDocumentClick {
        void onClick(Document document);
    }

    private final List<Document> documents = new ArrayList<>();
    private final OnDocumentClick onDocumentClick;
    private final SimpleDateFormat dateFormat = new SimpleDateFormat(
            "dd.MM.yyyy HH:mm",
            Locale.getDefault()
    );

    public RecentDocumentAdapter(OnDocumentClick onDocumentClick) {
        this.onDocumentClick = onDocumentClick;
    }

    public void submitDocuments(List<Document> documents) {
        this.documents.clear();
        if (documents != null) {
            this.documents.addAll(documents);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(
            @NonNull ViewGroup parent,
            int viewType
    ) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_document, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(
            @NonNull ViewHolder holder,
            int position
    ) {
        Document document = documents.get(position);
        holder.title.setText(document.getTitle());
        holder.meta.setText(
                dateFormat.format(new Date(document.getUpdatedAtMillis()))
                        + "  •  "
                        + document.getPageCount()
                        + " стр."
                        + "  •  "
                        + statusText(document.getStatus())
                        + "  •  "
                        + qualityText(document)
        );
        holder.itemView.setOnClickListener(view ->
                onDocumentClick.onClick(document)
        );
    }

    @Override
    public int getItemCount() {
        return documents.size();
    }

    private static String statusText(Document.Status status) {
        switch (status) {
            case COMPLETED:
                return "Готово";
            case PARTIALLY_COMPLETED:
                return "Частично";
            case FAILED:
                return "Ошибка";
            case PROCESSING:
            default:
                return "Обработка";
        }
    }

    private static String qualityText(Document document) {
        if (document.getRecognizedLineCount() == 0) {
            return "confidence: нет строк";
        }

        int percent = Math.round(document.getAverageConfidence() * 100);
        int lowCount = document.getLowConfidenceLineCount();
        return "confidence: " + percent + "%"
                + (lowCount > 0 ? ", сомнительно: " + lowCount : "");
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView meta;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.documentTitle);
            meta = itemView.findViewById(R.id.documentMeta);
        }
    }
}
