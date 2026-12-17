package com.example.ptt.ocr;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Заменяет латинские буквы, попавшие внутрь русских слов.
 * Затрагиваются только слова, где уже есть кириллица; чисто латинские
 * слова (PDF, URL, OCR) не трогаются. Буквы без однозначного двойника
 * (b, d, f, g, h, j, l, n, q, r, s, t, u, v, w, z) остаются как есть.
 */
public final class LatinCyrillicFixer {

    private LatinCyrillicFixer() {
    }

    private static final Pattern WORD =
            Pattern.compile("[А-Яа-яЁёA-Za-z0-9]+");

    private static final Pattern CYRILLIC =
            Pattern.compile("[А-Яа-яЁё]");

    public static String fix(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        Matcher matcher = WORD.matcher(text);
        StringBuilder result = new StringBuilder(text.length());
        int lastEnd = 0;

        while (matcher.find()) {
            String word = matcher.group();
            result.append(text, lastEnd, matcher.start());
            result.append(hasCyrillic(word) ? replaceLatin(word) : word);
            lastEnd = matcher.end();
        }
        result.append(text, lastEnd, text.length());
        return result.toString();
    }

    private static boolean hasCyrillic(String word) {
        return CYRILLIC.matcher(word).find();
    }

    private static String replaceLatin(String word) {
        StringBuilder fixed = null;
        for (int index = 0; index < word.length(); index++) {
            char symbol = word.charAt(index);
            char replacement = cyrillicOf(symbol);
            if (replacement == symbol) {
                if (fixed != null) {
                    fixed.append(symbol);
                }
                continue;
            }
            if (fixed == null) {
                fixed = new StringBuilder(word.length());
                fixed.append(word, 0, index);
            }
            fixed.append(replacement);
        }
        return fixed == null ? word : fixed.toString();
    }

    /** Кириллический двойник латинской буквы; тот же символ, если двойника нет. */
    private static char cyrillicOf(char symbol) {
        switch (symbol) {
            case 'A': return 'А';
            case 'a': return 'а';
            case 'B': return 'В';
            case 'c': return 'с';
            case 'C': return 'С';
            case 'E': return 'Е';
            case 'e': return 'е';
            case 'H': return 'Н';
            case 'I': return 'И';
            case 'i': return 'и';
            case 'K': return 'К';
            case 'k': return 'к';
            case 'M': return 'М';
            case 'm': return 'м';
            case 'o': return 'о';
            case 'P': return 'Р';
            case 'p': return 'р';
            case 'T': return 'Т';
            case 'X': return 'Х';
            case 'x': return 'х';
            case 'y': return 'у';
            default: return symbol;
        }
    }
}
