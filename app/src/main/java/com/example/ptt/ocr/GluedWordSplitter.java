package com.example.ptt.ocr;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разбивает склеенные слова там, где это можно сделать без словаря.
 *
 * <p>Распознаватель иногда теряет пробел: «ДревнейИндии», «ФалесМилетский».
 * На 2970 строках OCR-кэша найдено 11 таких склеек и одна склейка заглавных
 * («КОНеч»); в эталонных текстах срабатываний — ноль.
 *
 * <p><b>Почему только по регистру.</b> Правило «слово делится на два
 * слова из эталона» отвергнуто: оно срабатывало и на настоящих словах —
 * «древности» → «древ» + «ности», «человека» → «чело» + «века».
 * Заглавная буква внутри строчного слова в русском не встречается,
 * кроме аббревиатур (они целиком заглавными и под правило не попадают).
 */
public final class GluedWordSplitter {

    private GluedWordSplitter() {
    }

    /** Строчные, затем заглавная со строчными: «школаЛикей». */
    private static final Pattern LOWER_THEN_UPPER =
            Pattern.compile("([а-яё]{3,})([А-ЯЁ][а-яё]{2,})");

    /**
     * Только длинный хвост: короткие серии вида «КОНеч» — скорее потерянная
     * строчная буква в заголовке, а не склейка, и разбивать их без словаря нельзя.
     */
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
