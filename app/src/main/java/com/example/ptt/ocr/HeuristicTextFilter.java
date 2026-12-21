package com.example.ptt.ocr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Эвристический фильтр мусорных строк OCR. */
public final class HeuristicTextFilter implements OcrTextFilter {

    /** Значение подобрано по реальным страницам: обрывки врезок у PaddleOCR. */
    private static final int MAX_CAPS_FRAGMENT_LENGTH = 5;

    /** При такой доле строк капсом страница «заголовочная» (обложка, титул). */
    private static final double CAPS_PAGE_RATIO = 0.7;

    /** Максимальная длина обозначения единицы измерения. */
    private static final int MAX_UNIT_LENGTH = 4;

    /** Обозначения единиц измерения, которые OCR может принять за текст. */
    private static final Set<String> MEASUREMENT_UNITS =
            new HashSet<>(Arrays.asList(
                    "cm", "mm", "km", "in", "inch", "ft",
                    "см", "мм", "км", "дм",
                    "г", "кг", "мг", "л", "мл",
                    "вт", "квт", "гц", "кгц", "мгц"
            ));

    /** Считать по объёму, а не по числу строк: мусорные строки короткие. */
    private static final double MAX_REMOVED_CHAR_RATIO = 0.5;

    @Override
    public String filter(String pageText) {
        if (pageText == null || pageText.isEmpty()) {
            return "";
        }

        String normalized = pageText.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        boolean capsPage = isCapsPage(lines);

        List<String> kept = new ArrayList<>(lines.length);
        int removedChars = 0;
        int totalChars = 0;

        for (String line : lines) {
            String stripped = line.trim();
            if (stripped.isEmpty()) {
                kept.add(line);
                continue;
            }
            totalChars += stripped.length();
            if (isGarbage(stripped, capsPage)) {
                removedChars += stripped.length();
                continue;
            }
            kept.add(line);
        }

        // Защита от чрезмерного удаления оценивается по объёму текста:
        // если фильтр снёс больше половины символов, значит страница
        // действительно состоит из коротких строк и эвристика ошиблась.
        if (totalChars > 0
                && (double) removedChars / totalChars > MAX_REMOVED_CHAR_RATIO) {
            return normalized;
        }

        return String.join("\n", kept).trim();
    }

    /** Страница преимущественно из строк капсом: обложка, титул, список. */
    private static boolean isCapsPage(String[] lines) {
        int nonEmpty = 0;
        int caps = 0;
        for (String line : lines) {
            String value = line.trim();
            if (value.isEmpty()) {
                continue;
            }
            nonEmpty++;
            if (isAllCaps(value)) {
                caps++;
            }
        }
        return nonEmpty > 0 && (double) caps / nonEmpty >= CAPS_PAGE_RATIO;
    }

    private static boolean isAllCaps(String value) {
        boolean hasLetter = false;
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (Character.isLetter(symbol)) {
                hasLetter = true;
                if (Character.isLowerCase(symbol)) {
                    return false;
                }
            }
        }
        return hasLetter;
    }

    public static boolean isGarbage(String line) {
        return isGarbage(line, false);
    }

    /** Страница преимущественно из строк капсом: правило капс-обрывков отключено. */
    static boolean isGarbage(String line, boolean capsPage) {
        String value = line.trim();
        if (value.isEmpty()) {
            return false;
        }

        if (value.length() < 2) {
            return true;
        }

        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (Character.isLetter(symbol)) {
                hasLetter = true;
            } else if (Character.isDigit(symbol)) {
                hasDigit = true;
            }
        }

        if (!hasLetter && !hasDigit) {
            return true;
        }

        // Числа и нумерацию не трогаем никогда.
        if (isNumberLike(value)) {
            return false;
        }

        // Измерение с линейки в кадре: "0cm", "5mm".
        if (isMeasurementLabel(value)) {
            return true;
        }

        return !capsPage && isShortCapsFragment(value);
    }

    /** Строка вида «число + единица измерения»: 0cm, 12 cm, 5мм, 10кг. */
    static boolean isMeasurementLabel(String value) {
        int index = 0;
        int length = value.length();

        boolean hasDigit = false;
        while (index < length
                && (Character.isDigit(value.charAt(index))
                || value.charAt(index) == '.'
                || value.charAt(index) == ',')) {
            if (Character.isDigit(value.charAt(index))) {
                hasDigit = true;
            }
            index++;
        }
        if (!hasDigit) {
            return false;
        }

        while (index < length && Character.isWhitespace(value.charAt(index))) {
            index++;
        }
        if (index >= length) {
            return false;
        }

        String unit = value.substring(index).trim();
        if (unit.isEmpty() || unit.length() > MAX_UNIT_LENGTH) {
            return false;
        }
        for (int i = 0; i < unit.length(); i++) {
            if (!Character.isLetter(unit.charAt(i))) {
                return false;
            }
        }
        return MEASUREMENT_UNITS.contains(unit.toLowerCase(Locale.ROOT));
    }

    /** Проверяется наличие строчных букв, а не регистр строки целиком. */
    private static boolean isShortCapsFragment(String value) {
        if (value.length() > MAX_CAPS_FRAGMENT_LENGTH) {
            return false;
        }
        boolean hasLetter = false;
        boolean hasLowerCase = false;
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (Character.isLetter(symbol)) {
                hasLetter = true;
                if (Character.isLowerCase(symbol)) {
                    hasLowerCase = true;
                }
            }
        }
        return hasLetter && !hasLowerCase;
    }

    private static boolean isNumberLike(String value) {
        boolean hasDigit = false;
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (Character.isDigit(symbol)) {
                hasDigit = true;
            } else if (symbol != '.' && symbol != ',' && symbol != '-'
                    && symbol != '/' && symbol != ' ' && symbol != '('
                    && symbol != ')') {
                return false;
            }
        }
        return hasDigit;
    }
}
