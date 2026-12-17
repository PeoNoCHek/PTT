package com.example.ptt.textprocessing;

/**
 * Ошибка локального инференса: модель не найдена, библиотека недоступна,
 * не хватило памяти или движок вернул ошибку.
 * Наследуется от {@link Exception}, чтобы реализация
 * {@link LocalInferenceEngine#generate(String, String)} могла пробрасывать
 * её напрямую.
 */
public class LocalInferenceException extends Exception {

    public LocalInferenceException(String message) {
        super(message);
    }

    public LocalInferenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
