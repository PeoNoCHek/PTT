package com.example.ptt.ocr;

import java.util.List;

/**
 * Собирает текст страницы из строк OCR с учётом геометрии регионов.
 *
 * <p>Детектор может нарезать одну визуальную строку на несколько регионов
 * (Paddle DBNet режет по словам). Склейка через перевод строки рвёт строку
 * на куски: ломается статистика {@code OcrQualityAssessor}. Здесь фрагменты
 * одной визуальной строки соединяются пробелом.
 *
 * <p><b>Почему не без пробела.</b> Склейка вплотную проверялась замером
 * на 45 страницах и отклонена: у Paddle боксы слов смыкаются и перекрываются
 * даже на границах настоящих слов (стр. 26: «Главнаяцель» + «философии»,
 * зазор −7 px) — CER 10.37 % → 11.10 %.
 *
 * <p>Признак одной строки: пересечение по вертикали не меньше половины
 * меньшей высоты и чтение слева направо.
 */
public final class OcrLineJoiner {

    /**
     * Доля от меньшей высоты.
     */
    static final float MIN_OVERLAP_RATIO = 0.5f;

    private OcrLineJoiner() {
    }

    /**
     * @param lines строки OCR; {@code null} или пустой список дают ""
     */
    public static String join(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }

        StringBuilder text = new StringBuilder();
        OcrLine previous = null;
        for (OcrLine line : lines) {
            if (text.length() > 0) {
                text.append(separator(previous, line));
            }
            text.append(line.getText());
            previous = line;
        }
        return text.toString();
    }

    private static String separator(OcrLine previous, OcrLine current) {
        if (previous == null
                || !previous.hasGeometry()
                || !current.hasGeometry()) {
            return "\n";
        }

        float previousHeight = previous.getBottom() - previous.getTop();
        float currentHeight = current.getBottom() - current.getTop();
        float minHeight = Math.min(previousHeight, currentHeight);
        if (minHeight <= 0f) {
            return "\n";
        }

        float overlap = Math.min(previous.getBottom(), current.getBottom())
                - Math.max(previous.getTop(), current.getTop());
        if (overlap < MIN_OVERLAP_RATIO * minHeight) {
            return "\n";
        }

        // Следующий фрагмент должен начинаться правее начала предыдущего:
        // скачок влево на той же высоте — другая колонка или сбой порядка.
        if (current.getLeft() < previous.getLeft()) {
            return "\n";
        }

        return " ";
    }
}