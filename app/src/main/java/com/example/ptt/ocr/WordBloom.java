package com.example.ptt.ocr;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Фильтр Блума по словарю словоформ: «это настоящее слово?».
 *
 * <p>Зачем: частотный список содержит мусорные обрывки («ных», «жении»),
 * которыми DP покрывал настоящие слова. Полный чистый список словоформ
 * (1.5 млн) не помещается в heap, а фильтр на 16 Мбит занимает 2 МБ
 * и даёт ~0.6 % ложных «неизвестных».
 *
 * <p>Хеши — FNV-1a 64 с двумя базисами, двойное хеширование
 * {@code (h1 + i*h2) mod m}. Сборка — скриптом {@code build_dict_bloom.py},
 * параметры должны совпадать.
 */
public final class WordBloom {

    private static final int HASH_COUNT = 7;
    private static final long BASIS_ONE = 0xcbf29ce484222325L;
    private static final long BASIS_TWO = 0x9e3779b97f4a7c15L;
    private static final long PRIME = 0x100000001b3L;

    private final byte[] bits;
    private final long bitCount;

    public WordBloom(byte[] bits) {
        this.bits = bits;
        this.bitCount = (long) bits.length * 8;
    }

    /** Сборка фильтра по списку слов (для тестов и пересборки asset). */
    public static WordBloom build(Iterable<String> words, int bitCount) {
        byte[] bits = new byte[bitCount / 8];
        WordBloom bloom = new WordBloom(bits);
        for (String word : words) {
            byte[] bytes = normalize(word).getBytes(StandardCharsets.UTF_8);
            long h1 = fnv(bytes, BASIS_ONE);
            long h2 = fnv(bytes, BASIS_TWO);
            for (int i = 0; i < HASH_COUNT; i++) {
                long index = Long.remainderUnsigned(h1 + i * h2, bitCount);
                bits[(int) (index >> 3)] |= 1 << (index & 7);
            }
        }
        return bloom;
    }

    public boolean mightContain(String word) {
        if (bitCount == 0) {
            return false;
        }
        byte[] bytes = normalize(word).getBytes(StandardCharsets.UTF_8);
        long h1 = fnv(bytes, BASIS_ONE);
        long h2 = fnv(bytes, BASIS_TWO);
        for (int i = 0; i < HASH_COUNT; i++) {
            long index = Long.remainderUnsigned(h1 + i * h2, bitCount);
            if ((bits[(int) (index >> 3)] & (1 << (index & 7))) == 0) {
                return false;
            }
        }
        return true;
    }

    private static String normalize(String word) {
        return word.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private static long fnv(byte[] bytes, long basis) {
        long hash = basis;
        for (byte value : bytes) {
            hash ^= value & 0xff;
            hash *= PRIME;
        }
        return hash;
    }
}