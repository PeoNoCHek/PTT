package com.example.ptt.textprocessing;

public final class TextProcessingImage {

    private final String mimeType;
    private final String base64Data;
    private final int pageIndex;

    public TextProcessingImage(
            int pageIndex,
            String mimeType,
            String base64Data
    ) {
        this.pageIndex = pageIndex;
        this.mimeType = mimeType == null ? "image/jpeg" : mimeType;
        this.base64Data = base64Data == null ? "" : base64Data;
    }

    public int getPageIndex() {
        return pageIndex;
    }

    public String getMimeType() {
        return mimeType;
    }

    public String getBase64Data() {
        return base64Data;
    }

    public boolean hasData() {
        return !base64Data.isEmpty();
    }

    public String getDataUrl() {
        return "data:" + mimeType + ";base64," + base64Data;
    }
}
