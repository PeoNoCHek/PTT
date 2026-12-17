package com.example.ptt.textprocessing;

import java.util.Locale;

/**
 * Оценка качества текста OCR: стоит ли отправлять страницу в языковую модель.
 *
 * <p>Модель не исправляет испорченный OCR — она осмысляет то, что видит,
 * и додумывает недостающее: на реальных прогонах это давало слова вроде
 * «тамгашнего», «бытияеведческой», которых нет ни в тексте, ни на изображении.
 * Признак разорванного текста — средняя длина строки и доля коротких строк
 * («Юго-В», «правлен», «ЭЛИТОЙ»).
 *
 * <p><b>Чего класс не делает:</b> не проверяет завершающую точку в строке.
 * В OCR-тексте строки разбиты по геометрии страницы, а не по смыслу:
 * одно предложение занимает 2–4 строки, 75–90 % строк без точки — это норма.
 *
 * <p>Модель не используется, работает мгновенно.
 */
public final class OcrQualityAssessor {

    /**
     * Нормальный OCR-текст страницы учебника даёт 40–60 символов в среднем,
     * перемешанные колонки — 10–15.
     *
     * <p><b>Почему 11, а не 15:</b> после того как {@code OcrLayoutFilter} перестал
     * отбрасывать короткие строки, стали сохраняться «РАЗДЕЛ 1», «Вы узнаете:»,
     * «Типы мировоззрения» — средняя длина упала до 12–14, хотя текст
     * распознан нормально. Прежний порог 15 браковал такие страницы, и они уходили
     * в документ без обработки — вместе со склейками вроде «историческиетипы».
     * Риск галлюцинаций ограничен сверху {@code MAX_ACCEPTABLE_LENGTH_RATIO = 1.20}
     * и {@code containsModelCommentary()}.
     */
    private static final int MIN_AVERAGE_LINE_LENGTH = 11;

    private static final double MAX_SHORT_LINE_RATIO = 0.7;

    private static final int SHORT_LINE_LENGTH = 15;

    /** Минимум строк, чтобы статистика была надёжной. */
    private static final int MIN_LINES_FOR_STATISTICS = 8;

    public enum Quality {
        GOOD,
        QUESTIONABLE,
        /** OCR не справился: текст перемешан, модель только испортит. */
        BAD
    }

    private final Quality quality;
    private final int lineCount;
    private final int averageLineLength;
    private final double shortLineRatio;
    private final String reason;

    private OcrQualityAssessor(
            Quality quality,
            int lineCount,
            int averageLineLength,
            double shortLineRatio,
            String reason
    ) {
        this.quality = quality;
        this.lineCount = lineCount;
        this.averageLineLength = averageLineLength;
        this.shortLineRatio = shortLineRatio;
        this.reason = reason;
    }

    /**
     * @param text текст после OCR и фильтра мусорных строк
     */
    public static OcrQualityAssessor assess(String text) {
        if (text == null || text.trim().isEmpty()) {
            return new OcrQualityAssessor(
                    Quality.BAD, 0, 0, 0,
                    "текст пуст"
            );
        }

        String[] lines = text.split("\n", -1);
        int nonEmpty = 0;
        int totalLength = 0;
        int shortLines = 0;

        for (String line : lines) {
            String value = line.trim();
            if (value.isEmpty()) {
                continue;
            }
            nonEmpty++;
            totalLength += value.length();
            if (value.length() < SHORT_LINE_LENGTH) {
                shortLines++;
            }
        }

        if (nonEmpty == 0) {
            return new OcrQualityAssessor(
                    Quality.BAD, 0, 0, 0,
                    "текст пуст"
            );
        }

        int averageLength = totalLength / nonEmpty;
        double shortRatio = (double) shortLines / nonEmpty;

        // Признак 1: текст разорван на короткие обрывки.
        if (averageLength < MIN_AVERAGE_LINE_LENGTH) {
            return new OcrQualityAssessor(
                    Quality.BAD, nonEmpty, averageLength, shortRatio,
                    "средняя длина строки " + averageLength + " символов"
            );
        }

        // Признак 2: коротких строк подавляющее большинство.
        // Учитывается только при достаточном числе строк.
        if (shortRatio > MAX_SHORT_LINE_RATIO
                && nonEmpty >= MIN_LINES_FOR_STATISTICS) {
            return new OcrQualityAssessor(
                    Quality.QUESTIONABLE, nonEmpty, averageLength, shortRatio,
                    "коротких строк " + percent(shortRatio)
            );
        }

        return new OcrQualityAssessor(
                Quality.GOOD, nonEmpty, averageLength, shortRatio, ""
        );
    }

    public Quality getQuality() {
        return quality;
    }

    public boolean shouldProcessWithModel() {
        return quality != Quality.BAD;
    }

    public int getLineCount() {
        return lineCount;
    }

    public int getAverageLineLength() {
        return averageLineLength;
    }

    public String getReason() {
        return reason;
    }

    public String describe() {
        StringBuilder text = new StringBuilder();
        text.append(quality.name());
        if (lineCount > 0) {
            text.append(" (строк ").append(lineCount)
                    .append(", средняя длина ").append(averageLineLength)
                    .append(", коротких ").append(percent(shortLineRatio))
                    .append(")");
        }
        if (!reason.isEmpty()) {
            text.append(": ").append(reason);
        }
        return text.toString();
    }

    private static String percent(double value) {
        return String.format(Locale.US, "%.0f%%", value * 100);
    }
}
