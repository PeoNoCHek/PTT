package com.example.ptt.ocr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Разделитель склеенных слов по частотному словарю.
 *
 * <p>Распознаватель на плотном наборе теряет пробелы: «историческиетипы»,
 * «несоздавали». {@link GluedWordSplitter} ловит только склейки по смене
 * регистра; здесь — склейки строчных слов.
 *
 * <p>Токен из букв, которого нет в словаре и который длиннее
 * {@value #MIN_GLUE_LENGTH}, режется DP на словарные слова с минимальной суммой
 * стоимости {@code log(ранг)}. Разрез применяется, только если он покрывает
 * токен ЦЕЛИКОМ и дешевле, чем считать его одним неизвестным словом. Редкие
 * термины («дауншифтинг») покрытия не получают и остаются как есть.
 *
 * <p>Словарь — частотный список словоформ, asset {@code dict/ru_words.txt}.
 */
public final class DictionaryWordSplitter {

    /**
     * 10, а не 8: на восьмибуквенных токенах DP покрывал настоящие слова
     * мусорными обрывками («мучающие» → «мучаю щие»). Замер на 45 страницах:
     * порог 8 давал CER 27.99 % → 29.50 %, порог 10 — без регрессии.
     */
    static final int MIN_GLUE_LENGTH = 10;

    /**
     * Служебные слова, которым можно быть короткой частью разреза. Остальные
     * части — не короче трёх символов: одиночные буквы и двубуквенные обрывки
     * («м», «ые») покрывали настоящие слова.
     */
    private static final Set<String> FUNCTION_WORDS =
            new HashSet<>(Arrays.asList(
                    "и", "в", "с", "к", "у", "о", "а", "я",
                    "не", "на", "по", "за", "от", "до", "из",
                    "же", "бы", "ли", "то", "но", "да", "ни"
            ));

    /** Хотя бы одна часть разреза должна быть не короче этого. */
    private static final int MIN_LONG_PART_LENGTH = 5;

    /** Длиннее этого словарных слов не бывает: ограничивает перебор DP. */
    private static final int MAX_WORD_LENGTH = 30;

    /** Штраф за каждое дополнительное слово в разрезе. */
    private static final double SPLIT_PENALTY = Math.log(20);

    private final String[] sortedWords;
    private final int[] sortedRanks;
    private final double unknownPerChar;
    private final WordBloom knownWords;
    private final boolean latin;

    /**
     * @param rankedWords словарные слова в порядке убывания частоты
     */
    public DictionaryWordSplitter(List<String> rankedWords) {
        this(rankedWords, null, false);
    }

    /**
     * @param rankedWords словарные слова в порядке убывания частоты
     * @param knownWords  фильтр Блума по чистому списку словоформ:
     *                    настоящие слова не режутся, даже если их нет
     *                    в частотном списке; {@code null} — без защиты
     */
    public DictionaryWordSplitter(List<String> rankedWords, WordBloom knownWords) {
        this(rankedWords, knownWords, false);
    }

    /**
     * @param latin {@code true} — английский словарь: режутся только
     *              латинские токены, кириллица проходит без изменений
     */
    public DictionaryWordSplitter(
            List<String> rankedWords,
            WordBloom knownWords,
            boolean latin
    ) {
        this.knownWords = knownWords;
        this.latin = latin;
        int size = rankedWords.size();
        String[] words = new String[size];
        Integer[] order = new Integer[size];
        for (int i = 0; i < size; i++) {
            words[i] = normalize(rankedWords.get(i));
            order[i] = i;
        }
        final String[] keys = words;
        Arrays.sort(order, (a, b) -> keys[a].compareTo(keys[b]));

        sortedWords = new String[size];
        sortedRanks = new int[size];
        for (int i = 0; i < size; i++) {
            sortedWords[i] = words[order[i]];
            sortedRanks[i] = order[i] + 1;
        }
        unknownPerChar = Math.log(size * 10.0);
    }

    public String split(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }

        StringBuilder result = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            char symbol = text.charAt(index);
            if (!isLetter(symbol)) {
                result.append(symbol);
                index++;
                continue;
            }
            int end = index;
            while (end < text.length() && isLetter(text.charAt(end))) {
                end++;
            }
            result.append(splitToken(text.substring(index, end)));
            index = end;
        }
        return result.toString();
    }

    private String splitToken(String token) {
        String norm = normalize(token);
        if (norm.length() < MIN_GLUE_LENGTH || rankOf(norm) > 0) {
            return token;
        }
        // Настоящее слово из чистого списка словоформ: частотный список
        // мог его не содержать, но резать его нельзя — DP покроет
        // мусорными обрывками («погруженных» → «погружен ных»).
        if (knownWords != null && knownWords.mightContain(norm)) {
            return token;
        }

        int length = norm.length();
        double[] best = new double[length + 1];
        int[] previous = new int[length + 1];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        best[0] = 0;

        for (int start = 0; start < length; start++) {
            if (best[start] == Double.POSITIVE_INFINITY) {
                continue;
            }
            int limit = Math.min(length, start + MAX_WORD_LENGTH);
            for (int end = start + 1; end <= limit; end++) {
                String part = norm.substring(start, end);
                int rank = rankOf(part);
                if (rank == 0) {
                    continue;
                }
                if (part.length() < 3 && !FUNCTION_WORDS.contains(part)) {
                    continue;
                }
                double cost = best[start] + Math.log(rank) + SPLIT_PENALTY;
                if (cost < best[end]) {
                    best[end] = cost;
                    previous[end] = start;
                }
            }
        }

        if (best[length] == Double.POSITIVE_INFINITY
                || best[length] >= unknownPerChar * length) {
            return token;
        }

        List<String> parts = new ArrayList<>();
        int cursor = length;
        int longestPart = 0;
        while (cursor > 0) {
            int start = previous[cursor];
            longestPart = Math.max(longestPart, cursor - start);
            parts.add(token.substring(start, cursor));
            cursor = start;
        }
        // Разрез из одних коротких обрывков — не слова, а мусор словаря.
        if (longestPart < MIN_LONG_PART_LENGTH) {
            return token;
        }
        StringBuilder joined = new StringBuilder(token.length());
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (joined.length() > 0) {
                joined.append(' ');
            }
            joined.append(parts.get(i));
        }
        return joined.toString();
    }

    /** Ранг слова (1-based) или 0, если слова нет в словаре. */
    private int rankOf(String word) {
        int position = Arrays.binarySearch(sortedWords, word);
        return position < 0 ? 0 : sortedRanks[position];
    }

    private boolean isLetter(char symbol) {
        if (latin) {
            return (symbol >= 'a' && symbol <= 'z')
                    || (symbol >= 'A' && symbol <= 'Z');
        }
        return (symbol >= 'а' && symbol <= 'я')
                || (symbol >= 'А' && symbol <= 'Я')
                || symbol == 'ё' || symbol == 'Ё';
    }

    private static String normalize(String word) {
        return word.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }
}