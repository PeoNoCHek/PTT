package com.example.ptt.ocr;

import java.util.regex.Matcher;
import java.util.regex.Pattern;


public final class GluedWordSplitter {

    private GluedWordSplitter() {
    }

    /** Строчные, затем заглавная со строчными: «школаЛикей». */
    private static final Pattern LOWER_THEN_UPPER =
            Pattern.compile("([а-яё]{3,})([А-ЯЁ][а-яё]{2,})");

    /** Только длинный хвост: короткие серии вида «КОНеч» — скорее потерянная. */
    private static final Pattern CAPS_THEN_WORD =
            Pattern.compile("([А-ЯЁ]{3,})([А-ЯЁ][а-яё]{4,})");

    /**
     * @param text текст страницы; {@code null} допустим
     * @return текст с восстановленными пробелами; исходная строка не изменяется
     */
    public static String split(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        String result = replaceAll(text, LOWER_THEN_UPPER);
        return replaceAll(result, CAPS_THEN_WORD);
    }

    private static String replaceAll(String text, Pattern pattern) {
        if (!pattern.matcher(text).find()) {
            return text;
        }

        Matcher matcher = pattern.matcher(text);
        StringBuilder result = new StringBuilder(text.length() + 16);
        int lastEnd = 0;

        while (matcher.find()) {
            result.append(text, lastEnd, matcher.start());
            result.append(matcher.group(1))
                    .append(' ')
                    .append(matcher.group(2));
            lastEnd = matcher.end();
        }
        result.append(text, lastEnd, text.length());
        return result.toString();
    }
}
