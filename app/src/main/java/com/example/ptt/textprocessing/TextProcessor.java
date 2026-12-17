package com.example.ptt.textprocessing;

public interface TextProcessor {

    TextProcessingResult process(TextProcessingRequest request)
            throws TextProcessingException;

    void release();
}
