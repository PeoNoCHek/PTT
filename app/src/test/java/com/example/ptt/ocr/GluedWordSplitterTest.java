package com.example.ptt.ocr;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Правила разбиения склеенных слов.
 *
 * <p>Проверяется не только разбиение, но и то, что нормальный текст
 * не портится: правило отдельного пробела применяется к каждой
 * странице, и ложное срабатывание испортит слова.
 */
public class GluedWordSplitterTest {

    @Test
    public void splitsLowerThenUpper() {
        assertEquals("Древней Индии",
                GluedWordSplitter.split("ДревнейИндии"));
        assertEquals("Фалес Милетский",
                GluedWordSplitter.split("ФалесМилетский"));
    }

    @Test
    public void splitsSeveralGluesInOneLine() {
        assertEquals(
                "свою школу Ликей",
                GluedWordSplitter.split("свою школуЛикей")
        );
    }

    @Test
    public void doesNotSplitShortCapsTail() {
        // «КОНеч» — потерянная строчная в заголовке, а не склейка:
        // «КОН» слишком похоже на часть слова, разбивать нельзя.
        assertEquals("КОНеч", GluedWordSplitter.split("КОНеч"));
    }

    @Test
    public void keepsNormalTextUnchanged() {
        String text = "Философия и наука тесно связаны между собой.";
        assertEquals(text, GluedWordSplitter.split(text));
    }

    @Test
    public void keepsWordsThatDivideIntoTwoWords() {
        // Главная защита: слова делятся на два других слова эталона,
        // но регистр не меняется — трогать нельзя.
        String text = "древности человека самопознания способность";
        assertEquals(text, GluedWordSplitter.split(text));
    }

    @Test
    public void keepsAbbreviations() {
        String text = "МГУ и СССР и РФ";
        assertEquals(text, GluedWordSplitter.split(text));
    }

    @Test
    public void keepsProperNouns() {
        String text = "Платон Аристотель Сократ";
        assertEquals(text, GluedWordSplitter.split(text));
    }

    @Test
    public void handlesEmptyAndNull() {
        assertEquals("", GluedWordSplitter.split(""));
        assertEquals("", GluedWordSplitter.split(null));
    }

    @Test
    public void doesNotSplitShortFragments() {
        // Меньше трёх строчных до заглавной — скорее всего не слово.
        assertEquals("абВгд", GluedWordSplitter.split("абВгд"));
    }

    @Test
    public void leavesMissingSpaceAfterPunctuationAlone() {
        // Пробел после двоеточия — отдельная задача: это не склейка
        // двух слов, а пунктуация. Фильтр не должен её трогать.
        assertEquals(
                "вопроса:Что есть сущее",
                GluedWordSplitter.split("вопроса:Что есть сущее")
        );
    }
}
