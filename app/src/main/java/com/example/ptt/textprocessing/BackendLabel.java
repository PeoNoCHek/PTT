package com.example.ptt.textprocessing;

//Бэкенд, на котором отработала локальная модель: название и, если был
//откат (GPU не подошёл, загрузка переехала на CPU), — причина отката.
public final class BackendLabel {
    public static final BackendLabel NONE = new BackendLabel("", "");
    private final String backend;
    private final String fallbackReason;

    public BackendLabel(String backend, String fallbackReason) {
        this.backend = backend == null ? "" : backend.trim();
        this.fallbackReason = fallbackReason == null ? "" : fallbackReason.trim();
    }

    public static BackendLabel of(String backend, String fallbackReason) {
        String reason = fallbackReason == null ? "" : fallbackReason.trim();
        return reason.isEmpty()
                ? new BackendLabel(backend, "")
                : new BackendLabel(backend, reason);
    }

    public boolean isKnown() {
        return !backend.isEmpty();
    }

    public String getBackend() {

        return backend;
    }

    public String getFallbackReason() {

        return fallbackReason;
    }

    public boolean hasFallback() {

        return !fallbackReason.isEmpty();
    }


    public String brackets() {

        return isKnown() ? " (" + this + ")" : "";
    }

    public String commaSeparated() {

        return isKnown() ? ", " + this : "";
    }

    @Override
    public String toString() {
        if (!hasFallback()) {
            return backend;
        }

        return backend + ", откат: " + fallbackReason;
    }

    @Override
    public boolean equals(Object other) {

        if (this == other) {
            return true;
        }

        if (!(other instanceof BackendLabel)) {
            return false;
        }
        BackendLabel that = (BackendLabel) other;
        return backend.equals(that.backend)
                && fallbackReason.equals(that.fallbackReason);
    }

    @Override
    public int hashCode() {

        return 31 * backend.hashCode() + fallbackReason.hashCode();
    }
}
