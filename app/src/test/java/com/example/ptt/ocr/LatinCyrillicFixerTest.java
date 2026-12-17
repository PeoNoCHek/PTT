package com.example.ptt.ocr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Правила замены латинских вставок в русских словах.
 *
 * <p>Проверяется не только исправление, но и то, что законная латиница
 * остаётся нетронутой: правило применяется к каждой странице документа,
 * и ложное срабатывание испортит английские термины.
 */
public class LatinCyrillicFixerTest {

    @Test
    public void replacesLatinInsideRussianWord() {
        // «p» → «р». Латинская «h» не имеет двойника по начертанию
        // и остаётся: «рhилиа» → «рhилиа» не меняется, если «p» уже
        // кириллическая; здесь «p» латинская и меняется.
        assertEquals("рhилиа", LatinCyrillicFixer.fix("phилиа"));
        assertEquals("Философия", LatinCyrillicFixer.fix("Философия"));
    }

    @Test
    public void replacesLatinOAndPInRussianWord() {
        // «сорhиа»: c и o латинские → с и о; h остаётся без двойника.
        assertEquals("сорhиа", LatinCyrillicFixer.fix("сорhиа"));
        assertEquals("пред", LatinCyrillicFixer.fix("прeд"));
    }

    @Test
    public void replacesUppercaseLatinInRussianWord() {
        assertEquals("НоШ", LatinCyrillicFixer.fix("HoШ"));
        assertEquals("СМЫСЛОМ", LatinCyrillicFixer.fix("CMЫCЛОМ"));
    }

    @Test
    public void keepsPureLatinWords() {
        String text = "Формат PDF и ссылка URL, стандарт OCR";
        assertEquals(text, LatinCyrillicFixer.fix(text));
    }

    @Test
    public void keepsLatinWordWithoutCyrillic() {
        assertEquals("hello world", LatinCyrillicFixer.fix("hello world"));
        assertEquals("HTTP", LatinCyrillicFixer.fix("HTTP"));
    }

    @Test
    public void keepsCyrillicTextUnchanged() {
        String text = "Философия и наука тесно связаны.";
        assertEquals(text, LatinCyrillicFixer.fix(text));
    }

    @Test
    public void doesNotTouchAmbiguousLetters() {
        // b, d, f, g, h, j, l, n, q, r, s, t, u, v, w, z — без двойника.
        assertEquals("сh", LatinCyrillicFixer.fix("сh"));
        assertEquals("фn", LatinCyrillicFixer.fix("фn"));
        assertEquals("сt", LatinCyrillicFixer.fix("сt"));
        assertEquals("фr", LatinCyrillicFixer.fix("фr"));
    }

    @Test
    public void handlesEmptyAndNull() {
        assertEquals("", LatinCyrillicFixer.fix(""));
        assertEquals("", LatinCyrillicFixer.fix(null));
    }

    @Test
    public void fixesMultipleWordsInOneLine() {
        assertEquals(
                "Философия и наука",
                LatinCyrillicFixer.fix("Философия и нaукa")
        );
    }

    @Test
    public void doesNotChangeTextWithoutLatin() {
        String text = "Слово «философия» впервые ввел Пифагор.";
        String fixed = LatinCyrillicFixer.fix(text);
        assertFalse(fixed.contains("рh"));
        assertEquals(text, fixed);
    }

    @Test
    public void keepsMixedLineWithRealLatinTerm() {
        String text = "Формат PDF, слово «философия»";
        assertTrue(LatinCyrillicFixer.fix(text).contains("PDF"));
    }
}
