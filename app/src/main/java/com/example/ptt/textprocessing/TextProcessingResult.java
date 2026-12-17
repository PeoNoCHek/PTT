package com.example.ptt.textprocessing;

public final class TextProcessingResult {

    private final String text;
    private final String provider;

    public TextProcessingResult(String text, String provider) {
        this.text = text == null ? "" : text;
        this.provider = provider == null ? "" : provider;
    }

    public String getText() {
        return text;
    }

    public String getProvider() {
        return provider;
    }
}
