package com.example.ptt.textprocessing;

/** Ошибка локального инференса: модель не найдена или библиотека недоступна. */
public class LocalInferenceException extends Exception {

    public LocalInferenceException(String message) {
        super(message);
    }

    public LocalInferenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
