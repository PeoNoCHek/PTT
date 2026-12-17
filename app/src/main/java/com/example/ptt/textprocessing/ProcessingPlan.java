package com.example.ptt.textprocessing;

import com.example.ptt.cache.PageResult;
import com.example.ptt.settings.SettingsActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Решение о том, какие страницы документа отправлять в обработку текста.
 *
 * <p>Ранее режим учитывался только на уровне документа: если хотя бы одна
 * строка была сомнительной, в модель уходили ВСЕ страницы — для документа
 * из 10 страниц с одной плохой строкой это десятикратная лишняя работа.
 *
 * <p>Сомнительная страница: нет текста (исключается из обработки, но остаётся
 * в документе), есть строка с confidence ниже
 * {@link #LOW_CONFIDENCE_THRESHOLD} или средняя confidence ниже него.
 */
public final class ProcessingPlan {

    /** Порог уверенности OCR, ниже которого страница считается сомнительной. */
    public static final float LOW_CONFIDENCE_THRESHOLD = 0.75f;

    public enum Decision {
        PROCESS,
        SKIP_CONFIDENT,
        SKIP_EMPTY
    }

    private final Decision[] decisions;
    private final List<Integer> pagesToProcess;

    private ProcessingPlan(
            Decision[] decisions,
            List<Integer> pagesToProcess
    ) {
        this.decisions = decisions;
        this.pagesToProcess = pagesToProcess;
    }

    /**
     * @param pages список страниц документа в порядке индексов
     * @param mode  {@link SettingsActivity#MODE_NONE},
     *              {@link SettingsActivity#MODE_SUSPICIOUS}
     *              или {@link SettingsActivity#MODE_ALL}
     */
    public static ProcessingPlan create(List<PageResult> pages, String mode) {
        List<PageResult> safePages = pages == null
                ? Collections.<PageResult>emptyList()
                : pages;

        int count = safePages.size();
        Decision[] decisions = new Decision[count];
        List<Integer> toProcess = new ArrayList<>();

        boolean processAll = SettingsActivity.MODE_ALL.equals(mode);
        boolean processSuspicious = SettingsActivity.MODE_SUSPICIOUS.equals(mode);

        for (int i = 0; i < count; i++) {
            PageResult page = safePages.get(i);

            if (isBlank(page.getText())) {
                decisions[i] = Decision.SKIP_EMPTY;
                continue;
            }
            if (!processAll && !processSuspicious) {
                // Режим MODE_NONE: ничего не обрабатываем.
                decisions[i] = Decision.SKIP_CONFIDENT;
                continue;
            }
            if (processAll) {
                decisions[i] = Decision.PROCESS;
                toProcess.add(i);
                continue;
            }

            // MODE_SUSPICIOUS: обрабатываем только проблемные страницы.
            if (isSuspicious(page)) {
                decisions[i] = Decision.PROCESS;
                toProcess.add(i);
            } else {
                decisions[i] = Decision.SKIP_CONFIDENT;
            }
        }

        return new ProcessingPlan(decisions, toProcess);
    }

    public boolean hasWork() {
        return !pagesToProcess.isEmpty();
    }

    public List<Integer> getPagesToProcess() {
        return Collections.unmodifiableList(pagesToProcess);
    }

    public Decision getDecision(int pageIndex) {
        if (pageIndex < 0 || pageIndex >= decisions.length) {
            return Decision.SKIP_EMPTY;
        }
        return decisions[pageIndex];
    }

    public int getProcessCount() {
        return pagesToProcess.size();
    }

    public int getEmptyCount() {
        int count = 0;
        for (Decision decision : decisions) {
            if (decision == Decision.SKIP_EMPTY) {
                count++;
            }
        }
        return count;
    }

    /**
     * Пример: {@code "обработать 2 из 3 (стр. 1, 3)"}.
     */
    public String describe() {
        if (pagesToProcess.isEmpty()) {
            if (getEmptyCount() == decisions.length) {
                return "нет текста для обработки";
            }
            return "все страницы в порядке, обработка не требуется";
        }

        StringBuilder text = new StringBuilder();
        text.append("обработать ")
                .append(pagesToProcess.size())
                .append(" из ")
                .append(decisions.length);

        if (pagesToProcess.size() < decisions.length) {
            text.append(" (стр. ");
            for (int i = 0; i < pagesToProcess.size(); i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(pagesToProcess.get(i) + 1);
            }
            text.append(")");
        }
        return text.toString();
    }

    /**
     * Является ли страница сомнительной по метрикам OCR.
     */
    public static boolean isSuspicious(PageResult page) {
        if (page == null) {
            return false;
        }
        if (page.getLowConfidenceLineCount() > 0) {
            return true;
        }
        float average = page.getAverageConfidence();
        return average > 0f && average < LOW_CONFIDENCE_THRESHOLD;
    }

    /**
     * Обработанные страницы берутся из результата модели, остальные — из OCR.
     *
     * @param rawPages       исходный текст страниц
     * @param processedPages результат обработки (для пропущенных — {@code null})
     */
    public static String merge(
            List<String> rawPages,
            List<String> processedPages
    ) {
        if (rawPages == null || rawPages.isEmpty()) {
            return "";
        }

        List<String> chosen = new ArrayList<>(rawPages.size());
        for (int i = 0; i < rawPages.size(); i++) {
            String text = null;
            if (processedPages != null
                    && i < processedPages.size()
                    && processedPages.get(i) != null
                    && !processedPages.get(i).trim().isEmpty()) {
                text = processedPages.get(i);
            } else {
                text = rawPages.get(i);
            }
            chosen.add(text == null ? "" : text);
        }

        return PageJoinFilter.join(chosen);
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }
}
