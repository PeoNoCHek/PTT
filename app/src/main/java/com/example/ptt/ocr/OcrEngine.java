package com.example.ptt.ocr;

import android.graphics.Bitmap;

public interface OcrEngine {

    void initialize(ReadyCallback callback);

    void recognize(Bitmap bitmap, ResultCallback callback);

    void release();

    interface ReadyCallback {
        void onReady();

        void onError(Throwable error);
    }

    interface ResultCallback {
        void onSuccess(OcrPageResult result);

        void onError(Throwable error);
    }
}
