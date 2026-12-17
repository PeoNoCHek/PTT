package com.example.ptt;

import com.example.ptt.cache.Document;
import com.example.ptt.cache.PageResult;
import com.example.ptt.ocr.DictionaryWordSplitter;
import com.example.ptt.ocr.HeuristicTextFilter;
import com.example.ptt.ocr.OcrLayoutFilter;
import com.example.ptt.ocr.OcrLine;
import com.example.ptt.ocr.OcrLineJoiner;
import com.example.ptt.textprocessing.LiteRtLmInferenceEngine;
import com.example.ptt.textprocessing.LocalInferenceEngine;
import com.example.ptt.textprocessing.LocalLlmTextProcessor;
import com.example.ptt.textprocessing.LocalProcessingReport;
import com.example.ptt.textprocessing.LocalTextProcessingRunner;
import com.example.ptt.textprocessing.OcrQualityAssessor;
import com.example.ptt.textprocessing.PageJoinFilter;
import com.example.ptt.textprocessing.ProcessingPlan;
import com.example.ptt.settings.SettingsActivity;
import com.example.ptt.textprocessing.TextProcessingException;
import com.example.ptt.textprocessing.TextProcessingRequest;
import com.example.ptt.textprocessing.TextProcessingResult;
import com.example.ptt.textprocessing.TextProcessingImage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import static org.junit.Assert.*;

import android.graphics.PointF;

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
public class ExampleUnitTest {
    @Test
    public void addition_isCorrect() {
        assertEquals(4, 2 + 2);
    }

    @Test
    public void documentCombinesCompletedPagesInOrder() {
        List<PageResult> pages = Arrays.asList(
                new PageResult(
                        0,
                        "content://page/0",
                        "Первая страница",
                        100,
                        PageResult.Status.COMPLETED,
                        ""
                ),
                new PageResult(
                        1,
                        "content://page/1",
                        "Вторая страница",
                        150,
                        PageResult.Status.COMPLETED,
                        ""
                )
        );

        Document document = new Document(
                "document-id",
                "Тестовый документ",
                1000,
                2000,
                Document.Status.COMPLETED,
                pages
        );

        assertEquals("document-id", document.getId());
        assertEquals(2, document.getPageCount());
        assertEquals(
                "Первая страница\n\nВторая страница",
                document.getPlainText()
        );
    }

    @Test
    public void documentCreatesUniqueIdAndProcessingStatus() {
        Document first = Document.create("Первый документ");
        Document second = Document.create("Второй документ");

        assertNotNull(first.getId());
        assertFalse(first.getId().isEmpty());
        assertNotEquals(first.getId(), second.getId());
        assertEquals(Document.Status.PROCESSING, first.getStatus());
        assertEquals(0, first.getPageCount());
    }

    @Test
    public void localProcessorDelegatesRequestToInferenceEngine() throws Exception {
        LocalInferenceEngine engine = new LocalInferenceEngine() {
            @Override
            public String generate(String systemPrompt, String text) {
                assertEquals("Исправь текст", systemPrompt);
                assertEquals("OCR текст", text);
                return "Исправленный текст";
            }

            @Override
            public String generate(
                    String systemPrompt,
                    String text,
                    List<byte[]> images
            ) {
                throw new UnsupportedOperationException("текстовый движок");
            }

            @Override
            public void release() {
            }
        };

        LocalLlmTextProcessor processor = new LocalLlmTextProcessor(engine);
        TextProcessingResult result = processor.process(
                new TextProcessingRequest("OCR текст", "Исправь текст")
        );

        assertEquals("Исправленный текст", result.getText());
        assertEquals("local_llm", result.getProvider());
    }

    @Test
    public void localProcessorPassesImagesWhenEngineSupportsThem()
            throws Exception {
        final List<byte[]> received = new ArrayList<>();

        LocalInferenceEngine engine = new LocalInferenceEngine() {
            @Override
            public String generate(String systemPrompt, String text) {
                throw new UnsupportedOperationException("ожидались изображения");
            }

            @Override
            public String generate(
                    String systemPrompt,
                    String text,
                    List<byte[]> images
            ) {
                received.addAll(images);
                assertEquals("", text);
                return "Текст по изображению";
            }

            @Override
            public String generate(
                    String systemPrompt,
                    String text,
                    List<byte[]> images,
                    int expectedOutputLength
            ) {
                received.addAll(images);
                assertEquals("", text);
                // Ожидаемый объём ответа передаётся вызывающим кодом.
                assertEquals(1200, expectedOutputLength);
                return "Текст по изображению";
            }

            @Override
            public boolean supportsImages() {
                return true;
            }

            @Override
            public void release() {
            }
        };

        LocalLlmTextProcessor processor = new LocalLlmTextProcessor(engine);
        String base64 = Base64.getEncoder()
                .encodeToString(new byte[]{1, 2, 3});
        TextProcessingResult result = processor.process(
                new TextProcessingRequest(
                        "",
                        "Распознай текст",
                        Collections.singletonList(
                                new TextProcessingImage(0, "image/jpeg", base64)
                        ),
                        1200
                )
        );

        assertEquals("Текст по изображению", result.getText());
        assertEquals(1, received.size());
        assertArrayEquals(new byte[]{1, 2, 3}, received.get(0));
    }

    @Test
    public void localProcessorRejectsImagesWhenEngineCannotHandleThem() {
        LocalInferenceEngine engine = new LocalInferenceEngine() {
            @Override
            public String generate(String systemPrompt, String text) {
                return "";
            }

            @Override
            public String generate(
                    String systemPrompt,
                    String text,
                    List<byte[]> images
            ) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void release() {
            }
        };

        LocalLlmTextProcessor processor = new LocalLlmTextProcessor(engine);
        try {
            processor.process(
                    new TextProcessingRequest(
                            "",
                            "Распознай",
                            Collections.singletonList(
                                    new TextProcessingImage(
                                            0,
                                            "image/jpeg",
                                            "AAAA"
                                    )
                            )
                    )
            );
            fail("Ожидалось исключение для движка без поддержки изображений");
        } catch (TextProcessingException expected) {
            assertTrue(expected.getMessage().contains("изображения"));
        }
    }

    @Test
    public void textRequestRejectsWhitespaceOnlyText() {
        assertFalse(
                new TextProcessingRequest("  ").hasText()
        );
    }

    @Test
    public void documentKeepsRawAndProcessedTextSeparate() {
        Document document = new Document(
                "processed-document",
                "Документ",
                1000,
                2000,
                Document.Status.COMPLETED,
                Collections.emptyList(),
                "Исходный OCR-текст",
                "Обработанный текст",
                Document.TextProcessingStatus.COMPLETED,
                "api:test-model",
                ""
        );

        assertEquals("Исходный OCR-текст", document.getRawText());
        assertEquals("Обработанный текст", document.getProcessedText());
        assertEquals(
                Document.TextProcessingStatus.COMPLETED,
                document.getTextProcessingStatus()
        );
        assertEquals("api:test-model", document.getTextProcessingProvider());
    }

    @Test
    public void textRequestKeepsSeparateBase64Images() {
        List<TextProcessingImage> images = Arrays.asList(
                new TextProcessingImage(
                        0,
                        "image/jpeg",
                        "base64page1"
                ),
                new TextProcessingImage(
                        1,
                        "image/jpeg",
                        "base64page2"
                )
        );

        TextProcessingRequest request = new TextProcessingRequest(
                "OCR-текст",
                "Исправь текст",
                images
        );

        assertTrue(request.hasText());
        assertTrue(request.hasImages());
        assertEquals(2, request.getImages().size());
        assertEquals(0, request.getImages().get(0).getPageIndex());
        assertEquals(
                "data:image/jpeg;base64,base64page1",
                request.getImages().get(0).getDataUrl()
        );
    }

    @Test
    public void imageOnlyRequestDoesNotRequireRawText() {
        TextProcessingRequest request = new TextProcessingRequest(
                "",
                "Исправь текст по изображениям",
                Collections.singletonList(
                        new TextProcessingImage(
                                0,
                                "image/jpeg",
                                "base64page"
                        )
                )
        );

        assertFalse(request.hasText());
        assertTrue(request.hasImages());
    }

    @Test
    public void outputTokenLimitScalesWithInputButStaysBounded() {
        // Короткая страница получает минимальный лимит, но не меньше 256.
        assertEquals(
                256,
                LiteRtLmInferenceEngine.maxOutputTokensFor(100)
        );

        // Страница в 1200 символов ~400 токенов, лимит с запасом 2x.
        int limit = LiteRtLmInferenceEngine.maxOutputTokensFor(1200);
        assertTrue(limit > 400);
        assertTrue(limit <= 1536);

        // Очень длинный текст не выходит за потолок.
        assertEquals(
                1536,
                LiteRtLmInferenceEngine.maxOutputTokensFor(100_000)
        );
    }

    @Test
    public void degenerateCharacterTailIsRemoved() {
        String text = "Нормальный текст страницы.\n\nФилософия это наука.";
        assertEquals(
                text,
                LiteRtLmInferenceEngine.truncateDegenerateTail(text)
        );

        // Хвост из 200 повторяющихся символов обрезается полностью.
        String degenerate = text + "\n\nзззззззззззззззззззззззззззззззззззззззззззззззззззззз";
        assertEquals(
                text,
                LiteRtLmInferenceEngine.truncateDegenerateTail(degenerate)
        );

        // Короткая серия повторов (например, «...») не обрезается.
        String ellipsis = "Текст заканчивается многоточием...";
        assertEquals(
                ellipsis,
                LiteRtLmInferenceEngine.truncateDegenerateTail(ellipsis)
        );
    }

    @Test
    public void preambleIsRemovedFromModelAnswer() {
        // Реальные варианты вступления, которые выдавала модель.
        assertEquals(
                "Текст страницы.",
                LiteRtLmInferenceEngine.stripPreamble(
                        "Вот исправленный текст с сохранением смысла, "
                                + "структуры и заголовков:\n\nТекст страницы."
                )
        );
        assertEquals(
                "Текст страницы.",
                LiteRtLmInferenceEngine.stripPreamble(
                        "Готово\nТекст страницы."
                )
        );

        // Текст без вступления не трогаем.
        assertEquals(
                "Обычный текст без вступления.",
                LiteRtLmInferenceEngine.stripPreamble(
                        "Обычный текст без вступления."
                )
        );

        // Ответ целиком из вступления — пустая строка.
        assertEquals(
                "",
                LiteRtLmInferenceEngine.stripPreamble(
                        "Вот исправленный текст:"
                )
        );

        // Двойное вступление срезается полностью.
        assertEquals(
                "Текст.",
                LiteRtLmInferenceEngine.postProcess(
                        "Вот исправленный текст:\nГотово\nТекст."
                )
        );
    }

    @Test
    public void lengthAnomalyDetectsTruncatedAndOversizedOutput() {
        // Нормальное исправление: длина почти совпадает.
        assertFalse(LocalProcessingReport.isLengthSuspicious(2000, 1900));
        assertFalse(LocalProcessingReport.isLengthSuspicious(2000, 2600));

        // Пустой/сильно урезанный ответ — аномалия.
        assertTrue(LocalProcessingReport.isLengthSuspicious(2000, 100));

        // Зацикливание: ответ в разы длиннее входа (реальный случай).
        assertTrue(LocalProcessingReport.isLengthSuspicious(1164, 10633));
    }

    @Test
    public void suspiciousModeSelectsOnlyProblemPages() {
        // Страница 0 — хорошая, 1 — сомнительная строка, 2 — пустая.
        List<PageResult> pages = Arrays.asList(
                pageWith(0, "Хороший текст", 0.95f, 0, 10),
                pageWith(1, "Плохой текст", 0.80f, 3, 12),
                pageWith(2, "", 0f, 0, 0)
        );

        ProcessingPlan plan = ProcessingPlan.create(
                pages,
                SettingsActivity.MODE_SUSPICIOUS
        );

        assertEquals(1, plan.getProcessCount());
        assertEquals(
                Integer.valueOf(1),
                plan.getPagesToProcess().get(0)
        );
        assertEquals(
                ProcessingPlan.Decision.SKIP_CONFIDENT,
                plan.getDecision(0)
        );
        assertEquals(
                ProcessingPlan.Decision.PROCESS,
                plan.getDecision(1)
        );
        assertEquals(
                ProcessingPlan.Decision.SKIP_EMPTY,
                plan.getDecision(2)
        );
    }

    @Test
    public void allModeProcessesEverythingButEmptyPages() {
        List<PageResult> pages = Arrays.asList(
                pageWith(0, "Хороший текст", 0.95f, 0, 10),
                pageWith(1, "", 0f, 0, 0),
                pageWith(2, "Другой текст", 0.9f, 0, 8)
        );

        ProcessingPlan plan = ProcessingPlan.create(
                pages,
                SettingsActivity.MODE_ALL
        );

        assertEquals(2, plan.getProcessCount());
        assertTrue(plan.getPagesToProcess().contains(0));
        assertTrue(plan.getPagesToProcess().contains(2));
        assertFalse(plan.getPagesToProcess().contains(1));
    }

    @Test
    public void noneModeSkipsAllPages() {
        List<PageResult> pages = Collections.singletonList(
                pageWith(0, "Плохой текст", 0.5f, 5, 10)
        );

        ProcessingPlan plan = ProcessingPlan.create(
                pages,
                SettingsActivity.MODE_NONE
        );

        assertFalse(plan.hasWork());
        assertEquals(0, plan.getProcessCount());
    }

    @Test
    public void mergeKeepsRawTextForSkippedPages() {
        List<String> raw = Arrays.asList("Страница 1", "Страница 2", "Страница 3");
        List<String> processed = new ArrayList<>();
        processed.add("Исправленная 1");
        processed.add(null);
        processed.add("");

        // Пропущенные страницы берутся из raw, обработанные — из результата.
        // Соединение идёт через PageJoinFilter: страницы начинаются
        // с заглавной, поэтому каждая — новая мысль (перевод строки).
        assertEquals(
                "Исправленная 1\nСтраница 2\nСтраница 3",
                ProcessingPlan.merge(raw, processed)
        );
    }

    @Test
    public void pageJoinGluesBrokenWordAcrossPages() {
        // Слово разорвано на границе страниц.
        List<String> pages = Arrays.asList(
                "...возлагается на современные политичес",
                "кие мифы. Интересно знать!"
        );
        String merged = PageJoinFilter.join(pages);

        assertTrue(merged.contains("политические мифы"));
        assertFalse(merged.contains("политичес кие"));
    }

    @Test
    public void pageJoinRemovesPageNumbers() {
        List<String> pages = Arrays.asList(
                "18\nТекст первой страницы.",
                "Текст второй страницы.\n19"
        );
        String merged = PageJoinFilter.join(pages);

        assertFalse(merged.contains("18"));
        assertFalse(merged.contains("19"));
        assertTrue(merged.contains("Текст первой страницы"));
        assertTrue(merged.contains("Текст второй страницы"));
    }

    @Test
    public void pageJoinHandlesHyphenBreak() {
        // Перенос слова внутри страницы: дефис + строчная на следующей строке.
        List<String> pages = Arrays.asList(
                "фило-\nсофия",
                "и мировоззрение"
        );
        String merged = PageJoinFilter.join(pages);

        assertTrue("Получено: " + merged, merged.contains("философия"));
    }

    @Test
    public void pageJoinKeepsSentenceSeparateWhenCapitalStarts() {
        List<String> pages = Arrays.asList(
                "Первое предложение без точки",
                "Второе предложение."
        );
        String merged = PageJoinFilter.join(pages);

        // Заглавная буква — новая мысль, не склеиваем через пробел.
        assertTrue(merged.contains("точки\nВторое"));
    }

    @Test
    public void promptsForPagesAndMergeAreDifferentTasks() {
        // Промпты должны быть разными: постраничная правка и объединение
        // решают разные задачи и не могут совпадать.
        assertNotEquals(
                SettingsActivity.DEFAULT_STANDARD_PROMPT,
                SettingsActivity.DEFAULT_MERGE_PROMPT
        );

        // Оба содержат запрет на вступления — модель склонна комментировать.
        assertTrue(SettingsActivity.DEFAULT_STANDARD_PROMPT.contains("ТОЛЬКО"));
        assertTrue(SettingsActivity.DEFAULT_MERGE_PROMPT.contains("ТОЛЬКО"));

        // Версия 6: правило про переносы откачено (потеря схемы на
        // стр. 14 оказалась нестабильностью модели, не правилом).
        assertFalse(SettingsActivity.DEFAULT_STANDARD_PROMPT
                .contains("Правило про переносы"));
        assertEquals(6, SettingsActivity.PROMPTS_VERSION);

        // Промпт объединения оперирует маркерами страниц.
        assertTrue(SettingsActivity.DEFAULT_MERGE_PROMPT.contains("страница"));
    }

    @Test
    public void filterRemovesShortGarbageFragments() {
        // Реальный случай со страницы с врезкой.
        String page = "Основной текст страницы.\n"
                + "6\n"
                + "ИЯМ\n"
                + "YT TO\n"
                + "MOM,\n"
                + "Продолжение текста.";

        String filtered = new HeuristicTextFilter().filter(page);

        assertTrue(filtered.contains("Основной текст"));
        assertTrue(filtered.contains("Продолжение текста"));
        assertFalse(filtered.contains("ИЯМ"));
        assertFalse(filtered.contains("YT TO"));
        assertFalse(filtered.contains("MOM"));
    }

    @Test
    public void filterKeepsMeaningfulShortLines() {
        // Годы, номера пунктов, слова со строчными буквами — не мусор.
        assertFalse(HeuristicTextFilter.isGarbage("1937"));
        assertFalse(HeuristicTextFilter.isGarbage("3."));
        assertFalse(HeuristicTextFilter.isGarbage("18"));
        assertFalse(HeuristicTextFilter.isGarbage("Глава 3"));
        assertFalse(HeuristicTextFilter.isGarbage("Миф"));
        // Длинные заголовки капсом сохраняются.
        assertFalse(HeuristicTextFilter.isGarbage("ИСТОРИЯ ФИЛОСОФИИ"));
        assertFalse(HeuristicTextFilter.isGarbage("СОКРАТ"));
    }

    @Test
    public void filterDetectsShortCapsFragments() {
        assertTrue(HeuristicTextFilter.isGarbage("ИЯМ"));
        assertTrue(HeuristicTextFilter.isGarbage("YT TO"));
        assertTrue(HeuristicTextFilter.isGarbage("MOM,"));
        assertTrue(HeuristicTextFilter.isGarbage("6"));
        assertTrue(HeuristicTextFilter.isGarbage("---"));
    }

    @Test
    public void filterRemovesMeasurementLabels() {
        // Надписи с линейки, попавшей в кадр вместе со страницей.
        assertTrue(HeuristicTextFilter.isGarbage("0cm"));
        assertTrue(HeuristicTextFilter.isGarbage("5mm"));
        assertTrue(HeuristicTextFilter.isGarbage("12 cm"));
        assertTrue(HeuristicTextFilter.isGarbage("10см"));

        // Обычный текст с числами остаётся.
        assertFalse(HeuristicTextFilter.isGarbage("1937"));
        assertFalse(HeuristicTextFilter.isGarbage("Глава 3"));
        assertFalse(HeuristicTextFilter.isGarbage("в 1990 году"));
    }

    @Test
    public void pageJoinDoesNotTreatSemicolonAsSentenceEnd() {
        // Страница кончается на «;)» — это не конец предложения,
        // следующая продолжает мысль со строчной буквы.
        List<String> pages = Arrays.asList(
                "последователи - Тимон (320-230 до н.;)",
                "и древнеримский мыслитель Секст Эмпирик"
        );
        String merged = PageJoinFilter.join(pages);

        assertTrue("Получено: " + merged, merged.contains(";) и древнеримский"));
    }

    @Test
    public void filterKeepsWholePageWhenTooMuchWouldBeRemoved() {
        // Если фильтр убирает больше половины строк, текст надо сохранить:
        // значит страница состоит из коротких строк и эвристика ошиблась.
        String page = "ИЯМ\nMOM\nYT TO\nOK THEN\nИДУ";
        assertEquals(page, new HeuristicTextFilter().filter(page));
    }

    @Test
    public void filterIgnoresNullAndEmptyInput() {
        assertEquals("", new HeuristicTextFilter().filter(null));
        assertEquals("", new HeuristicTextFilter().filter(""));
    }

    @Test
    public void capsPageKeepsShortCapsWords() {
        // Реальный случай 13 декабря 2026: обложка, где главное слово
        // из 5 заглавных букв удалялось как обрывок врезки. На странице
        // преимущественно капсом короткие строки капсом — содержимое.
        String cover = "КАК ЖИТЬ, ЕСЛИ\n"
                + "У ТЕБЯ\n"
                + "ОГРОМНЫЙ\n"
                + "ПЕНИС\n"
                + "МАЛЕНЬКАЯ КНИГА, КОТОРАЯ\n"
                + "ПОМОЖЕТ РЕШИТЬ БОЛЬШИЕ ПРОБЛЕМЫ";
        String filtered = new HeuristicTextFilter().filter(cover);

        assertTrue(filtered.contains("ПЕНИС"));
        assertEquals(cover, filtered);
    }

    @Test
    public void mixedPageStillRemovesShortCapsFragment() {
        // На обычной странице со строчными буквами обрывок врезки
        // по-прежнему удаляется: контекст капса не набрался.
        String page = "Философия возникает как попытка осмыслить мир\n"
                + "и человека в нём. Она опирается на разум\n"
                + "ИЯМ\n"
                + "и отличается от мифологии критичностью.";
        String filtered = new HeuristicTextFilter().filter(page);

        assertFalse(filtered.contains("ИЯМ"));
        assertTrue(filtered.contains("Философия возникает"));
    }

    @Test
    public void answerRejectedOnlyWhenModelAppendsText() {
        // Реальные случаи дописывания: модель удвоила текст.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2302, 4566));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1947, 3839));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1164, 10633));

        // Реальный прогон 2 декабря 2026 г., страница с врезками:
        // вход 1129 → выход 1474 (ratio 1.31). Ответ содержал два абзаца
        // рассуждений модели. Длина теперь проходит (вход короткий,
        // порог ослаблен до 3.0) — такие ответы ловит containsModelCommentary.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(1129, 1474));

        // Нормальные ответы не отклоняются.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2000, 1900));
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2000, 2100));
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2105, 1970));

        // Прогон тех же страниц: правка OCR меняет длину на единицы процентов.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2285, 2259));
        assertFalse(LocalProcessingReport.shouldRejectAnswer(1747, 1727));
        assertFalse(LocalProcessingReport.shouldRejectAnswer(1835, 1822));

        // Сокращение допустимо: модель могла убрать мусор OCR.
        // 2000 → 1300 — ровно 0.65, граница допустимого.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2000, 1300));

        // 1872 → 1212 — ratio 0.647: это уже потеря трети текста,
        // такой ответ надо отклонить и оставить исходный OCR.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1872, 1212));

        // Граница обычного порога: 1.20 — ещё допустимо, 1.21 — уже нет.
        // Вход заведомо длиннее SHORT_INPUT_LENGTH, чтобы проверялся
        // именно обычный порог, а не ослабленный для коротких входов.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2000, 2400));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2000, 2420));
    }

    @Test
    public void shortInputAllowsVisionToRestoreBadPage() {
        // Реальный замер: BAD-страница 776 символов, vision восстановил
        // 2296 (ratio 2.96), CER 68.3 % → 52.9 %. Обычный порог 1.20
        // убивал единственный полезный сценарий vision.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(776, 2296));

        // Граница ослабленного порога: 3.0 — допустимо, выше — дописывание.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(1000, 3000));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1000, 3100));

        // С SHORT_INPUT_LENGTH обычный порог снова строгий.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1200, 1560));

        // Нижняя граница для коротких входов не ослабляется.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(776, 400));
    }

    @Test
    public void tinyInputSkipsUpperRatioCheck() {
        // Реальный случай 13 декабря 2026: мем, OCR дал 3 символа,
        // vision прочитал надпись и вернул 11 (ratio 3.67). На почти
        // пустом входе верхняя граница длины не проверяется.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(3, 11));
        assertFalse(LocalProcessingReport.shouldRejectAnswer(49, 200));

        // С 50 символов ослабленный порог 3.0 снова действует.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(50, 200));

        // Нижняя граница и пустой ответ работают и на крошечном входе.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(3, 1));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(3, 0));
    }

    @Test
    public void modelCommentaryIsDetectedAnywhereInAnswer() {
        // Реальная вставка Gemma 4 E2B в середину ответа по странице 12.
        String withCommentary =
                "СТАНОВЛЕНИЕ И РАЗВИТИЕ\n"
                        + "ТЕМА 1. ФИЛОСО that ПРИНЦИПЫ (предполагаемая замена нечитаемому) — "
                        + "это, вероятно, опечатка или ошибка распознавания в оригинале; "
                        + "сохранено как есть для сохранения структуры и смысла текста.";
        assertTrue(LocalProcessingReport.containsModelCommentary(withCommentary));

        assertTrue(LocalProcessingReport.containsModelCommentary(
                "Если бы требовалось исправление ошибок на уровне словаря."
        ));

        // Чистый текст страницы не должен срабатывать.
        String clean =
                "Слово «философия» впервые ввел в употребление, как полагают, "
                        + "Пифагор. Цель философии — показать человеку путь к мудрости.";
        assertFalse(LocalProcessingReport.containsModelCommentary(clean));
        assertFalse(LocalProcessingReport.containsModelCommentary(null));
        assertFalse(LocalProcessingReport.containsModelCommentary(""));
    }

    @Test
    public void pageNormalizationGluesIntraPageHyphen() {
        // Реальный случай со страницы 16: «отобража-» / «ющих человекомерные».
        String page = "приведенных в систему знаний, убеждений и верований, отобража-\n"
                + "ющих человекомерные отношения.";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertTrue(normalized.contains("отображающих"));
        assertFalse(normalized.contains("отобража-\n"));
    }

    @Test
    public void pageNormalizationMovesFootnoteToTheEnd() {
        // Реальный случай: сноска внизу страницы 13, стоящая ровно на стыке
        // с продолжением «шей планете» на странице 14.
        String page = "самого многочисленного народа на на-\n"
                + "¹ Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204.";
        String normalized = PageJoinFilter.normalizePageText(page);

        // Сноска осталась в тексте, но ушла в конец и не рвёт основной поток.
        assertTrue(normalized.contains("Кант"));
        assertTrue(normalized.indexOf("народа") < normalized.indexOf("Кант"));
    }

    @Test
    public void pageNormalizationFixesSpacesAroundPunctuation() {
        // Реальный случай со страницы 13: «История свидетельствует,что люди».
        String normalized = PageJoinFilter.normalizePageText(
                "История свидетельствует,что люди ,  пока они люди"
        );

        assertTrue(normalized.contains("свидетельствует, что"));
        assertTrue(normalized.contains("люди, пока"));
        assertFalse(normalized.contains(" ,"));
    }

    @Test
    public void softLineBreakGluesLinesWithoutTrailingSpace() {
        // Обычный случай OCR: строка кончается без хвостового пробела.
        // Прежняя регулярка требовала пробел перед \n и не склеивала.
        String page = "философия возникает как\nпопытка осмыслить мир";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertEquals("философия возникает как попытка осмыслить мир", normalized);
    }

    @Test
    public void softLineBreakGluesLinesWithTrailingSpace() {
        // Хвостовой пробел не должен давать двойной пробел на стыке.
        String page = "философия возникает как \nпопытка осмыслить мир";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertEquals("философия возникает как попытка осмыслить мир", normalized);
    }

    @Test
    public void softLineBreakKeepsParagraphsAndSentenceBoundaries() {
        // Пустая строка — граница абзаца, точка — граница предложения,
        // заглавная буква — новая мысль: склеивать нельзя.
        String page = "Первое предложение.\nВторое предложение.\n\n"
                + "Новый абзац начинается здесь";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertTrue(normalized.contains("предложение.\nВторое"));
        assertTrue(normalized.contains("\n\nНовый абзац"));
    }

    @Test
    public void listNumberOnOwnLineJoinsNextLine() {
        // Стр. 57: детектор отдаёт номер пункта своим регионом,
        // и он встаёт отдельной строкой перед вопросом.
        String page = "Перечислите этапы развития философии.\n"
                + "5.\n"
                + "Какие решения проблем первоначалa были предложены?\n"
                + "57";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertTrue(normalized.contains("5. Какие решения"));
        // Номер страницы последней строкой не присоединяется.
        assertTrue(normalized.endsWith("57"));
    }

    @Test
    public void leadingPageNumberNotJoined() {
        String page = "57\nПодводя итоги под развитием философии.";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertTrue(normalized.startsWith("57\n"));
    }

    @Test
    public void normalizeSpacesCleansPageWithoutGluingLines() {
        // Постраничная нормализация: пробелы чистятся, структура строк
        // сохраняется — по ней OcrQualityAssessor считает статистику.
        String page = "слово  с двойным пробелом \n"
                + "пробел перед запятой ,и без пробела после\n"
                + "хвостовые пробелы\t\n"
                + "последняя строка";
        String normalized = PageJoinFilter.normalizeSpaces(page);

        assertEquals(
                "слово с двойным пробелом\n"
                        + "пробел перед запятой, и без пробела после\n"
                        + "хвостовые пробелы\n"
                        + "последняя строка",
                normalized
        );
    }

    @Test
    public void normalizeSpacesHandlesNullAndEmpty() {
        assertEquals("", PageJoinFilter.normalizeSpaces(null));
        assertEquals("", PageJoinFilter.normalizeSpaces(""));
    }

    @Test
    public void normalizeSpacesFixesSentencePeriodAndDash() {
        // Стр. 14 с телефона: «цивилизация».Можно», «философии
        // -общепринятый», «Мировоззрение -это:».
        String page = "«конфуционно-китайская цивилизация».Можно назвать\n"
                + "Изучение философии -общепринятый способ\n"
                + "Мировоззрение -это:\n"
                + "т.е. и И. Кант, и С. 204.";
        String normalized = PageJoinFilter.normalizeSpaces(page);

        assertTrue(normalized.contains("цивилизация». Можно"));
        assertTrue(normalized.contains("философии - общепринятый"));
        assertTrue(normalized.contains("Мировоззрение - это:"));
        // Аббревиатуры и дефисы внутри слов не трогаются.
        assertTrue(normalized.contains("т.е."));
        assertTrue(normalized.contains("И. Кант"));
        assertTrue(normalized.contains("конфуционно-китайская"));
    }

    @Test
    public void dashWithoutSpacesBeforeFunctionWordGetsSpaces() {
        String normalized = PageJoinFilter.normalizeSpaces(
                "Мировоззрение-это: система взглядов, кто-то и что-либо.");

        assertTrue(normalized.contains("Мировоззрение - это:"));
        assertTrue(normalized.contains("кто-то"));
        assertTrue(normalized.contains("что-либо"));
    }

    /**
     * Строка OCR с явными границами {left, top, right, bottom}
     * для проверки геометрической склейки.
     */
    private static OcrLine box(String text, float left, float top, float right, float bottom) {
        return new OcrLine(
                text,
                0.95f,
                Collections.<PointF>emptyList(),
                new float[]{left, top, right, bottom}
        );
    }

    @Test
    public void lineJoinerJoinsFragmentsOfOneLine() {
        // Детектор нарезал одну визуальную строку на фрагменты.
        // Они соединяются пробелом: склейка вплотную небезопасна —
        // боксы слов смыкаются и на границах настоящих слов
        // (замер на стр. 26: CER 10.37 % → 11.10 %).
        List<OcrLine> lines = Arrays.asList(
                box("Главная", 100f, 100f, 300f, 140f),
                box("цель", 298f, 102f, 380f, 142f),
                box("философии", 382f, 101f, 560f, 141f)
        );

        assertEquals("Главная цель философии", OcrLineJoiner.join(lines));
    }

    @Test
    public void lineJoinerKeepsSeparateLinesApart() {
        // Разные визуальные строки: пересечения по вертикали нет.
        List<OcrLine> lines = Arrays.asList(
                box("первая строка", 100f, 100f, 500f, 140f),
                box("вторая строка", 100f, 160f, 500f, 200f)
        );

        assertEquals("первая строка\nвторая строка", OcrLineJoiner.join(lines));
    }

    @Test
    public void lineJoinerJoinsSameLineWordsWithSpace() {
        // Регионы одной строки с настоящим пробелом между словами:
        // зазор 20 px при высоте 40 px. Строка восстанавливается
        // с пробелом, а не рвётся переводом строки.
        List<OcrLine> lines = Arrays.asList(
                box("древней", 100f, 100f, 300f, 140f),
                box("Индии", 320f, 100f, 420f, 140f)
        );

        assertEquals("древней Индии", OcrLineJoiner.join(lines));
    }

    @Test
    public void lineJoinerFallsBackWithoutGeometry() {
        // Строки без геометрии (например, из старых тестовых заглушек)
        // разделяются переводом строки, как прежде.
        List<OcrLine> lines = Arrays.asList(
                new OcrLine("первая", 0.9f, Collections.<PointF>emptyList()),
                new OcrLine("вторая", 0.9f, Collections.<PointF>emptyList())
        );

        assertEquals("первая\nвторая", OcrLineJoiner.join(lines));
    }

    @Test
    public void lineJoinerHandlesEmptyAndNull() {
        assertEquals("", OcrLineJoiner.join(null));
        assertEquals("", OcrLineJoiner.join(Collections.<OcrLine>emptyList()));
    }

    @Test
    public void widthFilterKeepsNumbersAndContinuations() {
        // Стр. 57: фильтр ширины съедал номера пунктов и короткие
        // вторые строки вопросов. Они — часть основного потока.
        List<OcrLine> lines = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            float top = 100f + i * 100f;
            lines.add(box("Вопрос номер " + i + " достаточно длинный",
                    100f, top, 900f, top + 40f));
        }
        lines.add(box("1.", 60f, 100f, 97f, 140f));
        lines.add(box("ализма?", 100f, 145f, 300f, 185f));
        lines.add(box("врезка", 1000f, 600f, 1100f, 640f));
        lines.add(box("подпись", 1000f, 645f, 1100f, 685f));

        OcrLayoutFilter.Result result = OcrLayoutFilter.filter(lines);

        assertTrue(containsText(result.getKept(), "1."));
        assertTrue(containsText(result.getKept(), "ализма?"));
        assertTrue(containsText(result.getRemoved(), "врезка"));
        assertTrue(containsText(result.getRemoved(), "подпись"));
    }

    @Test
    public void dictionarySplitterSplitsLowercaseGlues() {
        DictionaryWordSplitter splitter = new DictionaryWordSplitter(
                Arrays.asList(
                        "и", "исторические", "типы", "мировоззрение",
                        "принципу", "минимального", "потребления",
                        "не", "создавали", "новых", "учений"));

        assertEquals("исторические типы",
                splitter.split("историческиетипы"));
        assertEquals("принципу минимального",
                splitter.split("принципуминимального"));
        assertEquals("не создавали", splitter.split("несоздавали"));
        // Регистр сохраняется: капс остаётся капсом.
        assertEquals("И МИРОВОЗЗРЕНИЕ", splitter.split("ИМИРОВОЗЗРЕНИЕ"));
    }

    @Test
    public void dictionarySplitterKeepsUnknownAndShortWords() {
        DictionaryWordSplitter splitter = new DictionaryWordSplitter(
                Arrays.asList("и", "исторические", "типы", "словарь"));

        // Редкий термин без полного покрытия словарными словами.
        assertEquals("дауншифтинг", splitter.split("дауншифтинг"));
        // Короткие токены не режем.
        assertEquals("типы", splitter.split("типы"));
        // Известное слово не режем, даже если оно разложимо.
        assertEquals("исторические", splitter.split("исторические"));
        // Не-буквы не трогаются.
        assertEquals("1.1. типы!", splitter.split("1.1. типы!"));
    }

    @Test
    public void dictionarySplitterDoesNotCoverRealWordsWithJunk() {
        // Частотный список содержит мусорные обрывки («щие», «м»).
        // Настоящие слова не должны покрываться ими: порог длины 10
        // и запрет коротких частей вне служебных слов.
        DictionaryWordSplitter splitter = new DictionaryWordSplitter(
                Arrays.asList("мучаю", "щие", "накопление", "м",
                        "исторические", "типы"));

        assertEquals("мучающие", splitter.split("мучающие"));
        assertEquals("накоплением", splitter.split("накоплением"));
        assertEquals("исторические типы",
                splitter.split("историческиетипы"));
    }

    @Test
    public void bloomGuardProtectsRealWordsAbsentFromFrequencyList() {
        // Частотный список не содержит настоящих словоформ, но DP
        // покрывает их мусорными обрывками. Фильтр Блума по чистому
        // списку словоформ запрещает резать известные слова.
        com.example.ptt.ocr.WordBloom bloom =
                com.example.ptt.ocr.WordBloom.build(
                        Arrays.asList("погруженных", "постижении",
                                "мироощущение", "исторические", "типы"),
                        1 << 16);
        DictionaryWordSplitter splitter = new DictionaryWordSplitter(
                Arrays.asList("погружен", "ных", "пост", "жении",
                        "миро", "ощущение", "исторические", "типы"),
                bloom);

        assertEquals("погруженных", splitter.split("погруженных"));
        assertEquals("постижении", splitter.split("постижении"));
        assertEquals("Мироощущение", splitter.split("Мироощущение"));
        assertEquals("исторические типы",
                splitter.split("историческиетипы"));
    }

    @Test
    public void englishSplitterSplitsLatinGluesOnly() {
        java.util.List<String> words = Arrays.asList(
                "the", "quick", "brown", "fox", "jumps", "world", "view");
        com.example.ptt.ocr.WordBloom bloom =
                com.example.ptt.ocr.WordBloom.build(
                        words, 1 << 16);
        DictionaryWordSplitter english =
                new DictionaryWordSplitter(words, bloom, true);

        assertEquals("the quick brown fox",
                english.split("thequickbrownfox"));
        // 9 символов — ниже порога 10, не режется.
        assertEquals("worldview", english.split("worldview"));
        assertEquals("the quick brown", english.split("thequickbrown"));
        // Настоящее слово не режется.
        assertEquals("quick", english.split("quick"));
        // Кириллица проходит без изменений.
        assertEquals("историческиетипы", english.split("историческиетипы"));

        DictionaryWordSplitter russian =
                new DictionaryWordSplitter(Arrays.asList("исторические", "типы"));
        // Русский разделитель не трогает латиницу.
        assertEquals("thequickbrownfox", russian.split("thequickbrownfox"));
    }

    @Test
    public void widthFilterKeepsDiagramRowsAndCenteredTitle() {
        // Стр. 14: схема «Типы мировоззрения» — заголовок и два ряда
        // плашек. Ни один ряд не содержит широкой строки.
        List<OcrLine> lines = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            float top = 100f + i * 60f;
            lines.add(box("Основной текст страницы достаточно длинный",
                    100f, top, 900f, top + 40f));
        }
        lines.add(box("Типы мировоззрения", 350f, 440f, 650f, 480f));
        lines.add(box("Обыденное", 150f, 500f, 350f, 540f));
        lines.add(box("Мифологическое", 400f, 500f, 650f, 540f));
        lines.add(box("Религиозное", 700f, 500f, 900f, 540f));
        lines.add(box("врезка", 950f, 700f, 1050f, 740f));

        OcrLayoutFilter.Result result = OcrLayoutFilter.filter(lines);

        assertTrue(containsText(result.getKept(), "Обыденное"));
        assertTrue(containsText(result.getKept(), "Мифологическое"));
        assertTrue(containsText(result.getKept(), "Религиозное"));
        assertTrue(containsText(result.getKept(), "Типы мировоззрения"));
        assertTrue(containsText(result.getRemoved(), "врезка"));
    }

    private static boolean containsText(List<OcrLine> lines, String text) {
        for (OcrLine line : lines) {
            if (line.getText().equals(text)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void pageNormalizationKeepsSentenceBoundaries() {
        // Точка в конце строки — граница предложения, склеивать нельзя.
        String page = "Первое предложение.\nВторое предложение.";
        String normalized = PageJoinFilter.normalizePageText(page);

        assertTrue(normalized.contains("."));
        assertFalse(normalized.contains(". Второе".replace(". ", ".")));
        assertTrue(normalized.contains("Второе предложение"));
    }

    @Test
    public void footnoteDetectionDoesNotSwallowNumberedQuestions() {
        // «1. Что такое философия» — это пункт списка, а не сноска.
        assertFalse(PageJoinFilter.isFootnoteLine("1. Что такое философия и зачем она нужна?"));
        assertFalse(PageJoinFilter.isFootnoteLine("3. Что общего и различного?"));

        // Настоящая сноска с надстрочным маркером.
        assertTrue(PageJoinFilter.isFootnoteLine(
                "¹ Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204."
        ));
    }

    @Test
    public void joinKeepsContentAcrossFootnoteOnPageBoundary() {
        // Сценарий 13.jpg → 14.jpg целиком: страница кончается переносом,
        // снизу сноска, а продолжение начинается со строчной буквы.
        String page13 = "заложил духовные основы развития самого многочисленного народа на на-\n"
                + "¹ Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204.";
        String page14 = "шей планете, что и сегодня китайскую цивилизацию определяют как";

        String joined = PageJoinFilter.join(Arrays.asList(page13, page14));

        // Слово «нашей» должно восстановиться.
        assertTrue("Ожидалось «нашей», получено: " + joined, joined.contains("нашей планете"));
    }

    @Test
    public void pageMarginsFilterKeepsHeadingsAndShortLastLines() {
        // Заголовки и последние строки абзацев короткие, но стоят
        // внутри текстового блока — они не должны отбрасываться.
        List<OcrLine> lines = new ArrayList<>();
        lines.add(line("РАЗДЕЛ 1", 100f, 600f));
        lines.add(line("СТАНОВЛЕНИЕ И РАЗВИТИЕ", 100f, 900f));
        lines.add(line("Вы узнаете:", 100f, 300f));
        lines.add(line("Длинная строка основного текста страницы учебника", 100f, 900f));
        lines.add(line("Ещё одна длинная строка основного текста учебника", 100f, 900f));
        lines.add(line("действительности;", 100f, 280f));
        lines.add(line("Третья длинная строка основного текста страницы", 100f, 880f));

        List<OcrLine> filtered = OcrLayoutFilter.filterByPageMargins(lines);

        assertEquals("внутри блока ничего не отбрасывается", lines.size(), filtered.size());
    }

    @Test
    public void pageMarginsFilterRemovesNeighbourPageFragments() {
        // Реальная ситуация: на странице много строк текста,
        // а на краю кадра заснят один обрывок соседней страницы.
        // Перцентили 5/95 не должен сдвинуть один выброс.
        List<OcrLine> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add(line(
                    "Строка текста страницы номер " + i, 280f, 900f
            ));
        }
        lines.add(line("Обрывок", 1400f, 1900f));

        List<OcrLine> filtered = OcrLayoutFilter.filterByPageMargins(lines);

        assertEquals(20, filtered.size());
        for (OcrLine line : filtered) {
            assertNotEquals("обрывок с края должен быть отброшен",
                    "Обрывок", line.getText());
        }
    }

    @Test
    public void pageMarginsFilterKeepsTextOnTwoColumnPage() {
        // Реальная проблема со страницы 42: двухколоночная вёрстка.
        // Медианы left и right попадали в одну колонку, и фильтр
        // отбрасывал половину нормального текста.
        List<OcrLine> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            lines.add(line("Левая колонка строка " + i, 280f, 900f));
        }
        for (int i = 0; i < 10; i++) {
            lines.add(line("Правая колонка строка " + i, 1000f, 1800f));
        }

        List<OcrLine> filtered = OcrLayoutFilter.filterByPageMargins(lines);

        assertEquals("текст двух колонок должен сохраниться",
                20, filtered.size());
    }

    @Test
    public void pageMarginsFilterKeepsShortLineInsideBlock() {
        // Реальный случай со страницы 16: короткая последняя строка абзаца
        // («действительности;») стоит на той же левой границе, что и
        // остальной текст — она часть абзаца, а не обрывок.
        List<OcrLine> lines = new ArrayList<>();
        lines.add(line("Основная строка текста страницы учебника", 100f, 900f));
        lines.add(line("Вторая основная строка текста страницы", 100f, 880f));
        lines.add(line("Третья основная строка текста страницы", 100f, 860f));
        lines.add(line("Чётвертая основная строка текста", 100f, 880f));
        lines.add(line("Пятая основная строка текста страницы", 100f, 900f));
        lines.add(line("действительности;", 100f, 280f));

        List<OcrLine> filtered = OcrLayoutFilter.filterByPageMargins(lines);

        assertEquals("короткая строка внутри блока должна сохраниться",
                6, filtered.size());
    }

    @Test
    public void pageMarginsFilterDoesNotEmptyNarrowPage() {
        // Страница из одних коротких строк (оглавление): фильтр
        // не должен стереть её целиком.
        List<OcrLine> lines = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            lines.add(line("Пункт " + i, 100f, 200f));
        }

        List<OcrLine> filtered = OcrLayoutFilter.filterByPageMargins(lines);

        assertEquals(7, filtered.size());
    }

    /**
     * Строка OCR с горизонтальным отрезком [left, right].
     *
     * <p>Границы передаются явно, а не выводятся из {@code PointF}:
     * в JVM-тестах android-классы — заглушки и не хранят координаты,
     * поэтому геометрия из точек была бы нулевой.
     */
    private static OcrLine line(String text, float left, float right) {
        return new OcrLine(
                text,
                0.95f,
                Collections.<PointF>emptyList(),
                new float[]{left, 0f, right, 20f}
        );
    }

    @Test
    public void answerRejectedWhenModelLosesMostOfText() {
        // Реальный случай: страница 2285 → 430 символов (ratio 0.19).
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2285, 430));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2000, 100));

        // Прогон 6 декабря 2026 г. на 45 страницах: модель иногда
        // вырезает половину страницы, и такой ответ проходил порог 0.5.
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2251, 1109));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2097, 775));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(2365, 524));

        // Нормальная очистка мусора остаётся в допустимых пределах
        // (ratio 0.65 — граница; 1872→1212 уже считается потерей).
        assertFalse(LocalProcessingReport.shouldRejectAnswer(2000, 1300));

        // Граница: 0.65 — допустимо, 0.64 — уже потеря текста.
        assertFalse(LocalProcessingReport.shouldRejectAnswer(1000, 650));
        assertTrue(LocalProcessingReport.shouldRejectAnswer(1000, 640));
    }

    @Test
    public void qualityAssessorRejectsFragmentedText() {
        // Текст из коротких обрывков — признак разобранных колонок.
        String fragmented = "Юго-В\nосновные идеи\nправлен\nи др. Школы\nнастики";
        OcrQualityAssessor bad = OcrQualityAssessor.assess(fragmented);

        assertEquals(OcrQualityAssessor.Quality.BAD, bad.getQuality());
        assertFalse(bad.shouldProcessWithModel());
    }

    @Test
    public void qualityAssessorAcceptsNormalText() {
        String normal = "Все существующее одухотворено и находится в потоке "
                + "перерождений, который называется сансара. Для человека "
                + "смерть — это не финал, а лишь момент перехода в новую "
                + "форму существования. Судьба человеческой души регулируется "
                + "законом кармы — воздаяния.";
        OcrQualityAssessor good = OcrQualityAssessor.assess(normal);

        assertEquals(OcrQualityAssessor.Quality.GOOD, good.getQuality());
        assertTrue(good.shouldProcessWithModel());
    }

    @Test
    public void qualityAssessorMarksEmptyTextAsBad() {
        assertEquals(
                OcrQualityAssessor.Quality.BAD,
                OcrQualityAssessor.assess("").getQuality()
        );
        assertEquals(
                OcrQualityAssessor.Quality.BAD,
                OcrQualityAssessor.assess(null).getQuality()
        );
    }

    @Test
    public void badPageGetsImagesEvenInTextMode() {
        // Страница с плохим OCR отправляется с изображением,
        // даже если пользователь выбрал режим «только текст».
        assertEquals(
                SettingsActivity.INPUT_TEXT_AND_IMAGES,
                LocalTextProcessingRunner.resolveInputMode(
                        SettingsActivity.INPUT_TEXT,
                        true
                )
        );
    }

    @Test
    public void goodPageKeepsUserMode() {
        // Хорошая страница обрабатывается выбранным режимом.
        assertEquals(
                SettingsActivity.INPUT_TEXT,
                LocalTextProcessingRunner.resolveInputMode(
                        SettingsActivity.INPUT_TEXT,
                        false
                )
        );
        assertEquals(
                SettingsActivity.INPUT_TEXT_AND_IMAGES,
                LocalTextProcessingRunner.resolveInputMode(
                        SettingsActivity.INPUT_TEXT_AND_IMAGES,
                        false
                )
        );
    }

    @Test
    public void imagesOnlyModeIsNeverDowngraded() {
        // В режиме «только изображения» фото и так есть — менять нечего.
        assertEquals(
                SettingsActivity.INPUT_IMAGES,
                LocalTextProcessingRunner.resolveInputMode(
                        SettingsActivity.INPUT_IMAGES,
                        true
                )
        );
    }

    @Test
    public void nullModeFallsBackToText() {
        assertEquals(
                SettingsActivity.INPUT_TEXT,
                LocalTextProcessingRunner.resolveInputMode(null, false)
        );
    }

    @Test
    public void qualityAssessorAcceptsPageWithShortHeadings() {
        // Реальная страница 12 после того, как OcrLayoutFilter перестал
        // отбрасывать короткие строки: заголовки сохранились и снизили
        // среднюю длину строки ниже прежнего порога 15 символов.
        // При пороге 15 страница попадала в BAD и уходила в документ
        // без обработки — вместе с OCR-склейками вроде «историческиетипы».
        String page =
                "РАЗДЕЛ 1\n"
                        + "СТАНОВЛЕНИЕ И РАЗВИТИЕ\n"
                        + "ФИЛОСОФИИ\n"
                        + "ТЕМА 1. ФИЛОСОФИЯ\n"
                        + "И МИРОВОЗЗРЕНИЕ\n"
                        + "Вы узнаете:\n"
                        + "1. Что такое философия и зачем она нужна.\n"
                        + "2. Кто и как формирует мировоззрение.\n"
                        + "Типы мировоззрения\n"
                        + "Мироощущение и миропонимание суть стороны мировоззрения.\n"
                        + "Обыденный и теоретический суть его уровни.\n";

        OcrQualityAssessor assessor = OcrQualityAssessor.assess(page);

        assertNotEquals(
                OcrQualityAssessor.Quality.BAD,
                assessor.getQuality()
        );
        assertTrue(assessor.shouldProcessWithModel());
    }

    @Test
    public void qualityAssessorStillRejectsFragmentColumns() {
        // Страница из обрывков колонок: средняя длина строки 6–8 символов.
        // Понижение порога до 11 не должно пропускать такие страницы.
        String fragmented =
                "династ\nлучили\nхаракт\nИСПОЛ\nфило\nсофия\nмудро\nзнан";

        assertEquals(
                OcrQualityAssessor.Quality.BAD,
                OcrQualityAssessor.assess(fragmented).getQuality()
        );
    }

    @Test
    public void footnoteDetectionFindsBibliographyWithoutMarker() {
        // Реальная сноска со страницы 13: надстрочный «¹» потерялся
        // при OCR, но библиографический указатель тома и страницы
        // остался.
        assertTrue(PageJoinFilter.isFootnoteLine(
                "Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204."
        ));
    }

    @Test
    public void bibliographyDetectorIgnoresOrdinaryText() {
        // Ссылка на том или страницу в обычном абзаце — не сноска.
        assertFalse(PageJoinFilter.isFootnoteLine(
                "В третьем томе собрания сочинений Кант разбирает этот вопрос"
        ));
        assertFalse(PageJoinFilter.isFootnoteLine(
                "Подробнее см. в разделе 2 настоящей главы"
        ));
    }

    @Test
    public void footnoteGluedToBodyLineIsSplitOff() {
        // Реальная строка со страницы 13: OCR склеил конец абзаца
        // и сноску в одну строку. Перенос «на на-» при этом потерялся,
        // но главное — сноска не должна разрывать склейку.
        String page13 =
                "заложил духовные основы развития самого многочисленного народа на на-\n"
                        + "народа на Квант, И. Сочинения: в 6 т. / И.Кант. - М.,1964.- Т.2. - С. 204.";
        String page14 = "шей планете, что и сегодня";

        String joined = PageJoinFilter.join(Arrays.asList(page13, page14));

        assertFalse("сноска не должна стоять между страницами: " + joined,
                joined.contains("на-\nнарода на Квант"));
        assertTrue("сноска должна остаться в документе: " + joined,
                joined.contains("Сочинения"));
    }

    @Test
    public void footnoteIsFoundOnPageWithManyBlankLines() {
        // Реальная структура страницы 13: много строк основного текста,
        // пустые строки между абзацами, сноска в самом низу.
        // Прежняя зона считалась от всех строк вместе с пустыми,
        // поэтому уходила выше реальной сноски.
        StringBuilder page13 = new StringBuilder();
        for (int i = 0; i < 14; i++) {
            page13.append("Строка основного текста страницы номер ")
                    .append(i + 1).append("\n");
            if (i % 4 == 3) {
                page13.append("\n");
            }
        }
        page13.append("самого многочисленного народа на на-\n");
        page13.append("\n");
        page13.append("Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204.\n");
        page13.append("13");

        String page14 = "шей планете, что и сегодня китайскую цивилизацию определяют как";

        String joined = PageJoinFilter.join(Arrays.asList(page13.toString(), page14));

        assertTrue(
                "Ожидалось «нашей планете», получено: " + joined,
                joined.contains("нашей планете")
        );
    }

    @Test
    public void joinGluesWordAcrossPageBreakWithFootnote() {
        // Сценарий 13.jpg → 14.jpg: страница кончается переносом,
        // внизу сноска без маркера, продолжение начинается со строчной.
        String page13 =
                "заложил духовные основы развития самого многочисленного народа на на-\n"
                        + "Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204.";
        String page14 = "шей планете, что и сегодня китайскую цивилизацию определяют как";

        String joined = PageJoinFilter.join(Arrays.asList(page13, page14));

        assertTrue(
                "Ожидалось «нашей планете», получено: " + joined,
                joined.contains("нашей планете")
        );
        // Сноска при этом сохранена в документе.
        assertTrue(joined.contains("Кант"));
    }

    @Test
    public void greekTexIsReplacedWithUnicodeLetters() {
        // Реальная выдача модели на странице 12.
        String answer = "Данное слово происходит от греческих корней "
                + "$\\rho\\iota\\lambda i \\alpha$ – люблю и "
                + "$\\sigma o r h \\acute{\\iota}\\alpha$ – мудрость.";

        String cleaned = LiteRtLmInferenceEngine.cleanGreekTex(answer);

        assertFalse("знаки доллара должны исчезнуть", cleaned.contains("$"));
        assertFalse("TeX-команд быть не должно", cleaned.contains("\\rho"));
        assertTrue("греческие буквы сохранены: " + cleaned, cleaned.contains("ρ"));
        assertTrue("греческие буквы сохранены: " + cleaned, cleaned.contains("σ"));
        assertTrue("остальной текст цел", cleaned.contains("люблю"));
        assertTrue("остальной текст цел", cleaned.contains("мудрость"));
    }

    @Test
    public void realMathFormulaIsKeptIntact() {
        // Фрагмент с оператором — настоящая формула, его трогать нельзя.
        String answer = "Формула $E = mc^2$ остаётся как есть.";

        String cleaned = LiteRtLmInferenceEngine.cleanGreekTex(answer);

        assertTrue(cleaned.contains("$E = mc^2$"));
    }

    @Test
    public void latinIInsideCyrillicBecomesCyrillic() {
        // Реальные артефакты OCR со страницы 12.
        String page = "Слово «философія» и стремящемуся к мудрості.";

        String fixed = PageJoinFilter.normalizeCyrillicArtifacts(page);

        assertTrue("философия: " + fixed, fixed.contains("философия"));
        assertTrue("мудрости: " + fixed, fixed.contains("мудрости"));
        assertFalse("латинской i быть не должно:" + fixed,
                fixed.contains("философія"));
    }

    @Test
    public void brokenCapsHeadingIsUppercased() {
        // Реальный дефект: «ФИЛОСОфия» в заголовке.
        String page = "ТЕМА 1. ФИЛОСОфия\nМИРОВОЗЗРЕНИЕ";

        String fixed = PageJoinFilter.normalizeCyrillicArtifacts(page);

        assertTrue("заголовок целиком капсом: " + fixed,
                fixed.contains("ФИЛОСОФИЯ"));
    }

    @Test
    public void normalMixedCaseWordsAreNotUppercased() {
        // «Пифагор», «МГУ», «РФ» не должны пострадать.
        String page = "Пифагор, МГУ и РФ — обычные слова";

        String fixed = PageJoinFilter.normalizeCyrillicArtifacts(page);

        assertTrue(fixed.contains("Пифагор"));
        assertTrue(fixed.contains("МГУ"));
        assertTrue(fixed.contains("РФ"));
    }

    @Test
    public void postProcessCleansTexAndCyrillicInOnePass() {
        String raw = "ФИЛОСОфия\nКорни $\\rho\\iota$ и «философія».";

        String processed = LiteRtLmInferenceEngine.postProcess(raw);

        assertFalse(processed.contains("$"));
        assertFalse(processed.contains("\\rho"));
        assertTrue(processed.contains("ФИЛОСОФИЯ"));
        assertTrue(processed.contains("философия"));
    }

    private static PageResult pageWith(
            int index,
            String text,
            float averageConfidence,
            int lowConfidenceLines,
            int lineCount
    ) {
        return new PageResult(
                index,
                "content://page/" + index,
                text,
                100,
                PageResult.Status.COMPLETED,
                "",
                averageConfidence,
                lineCount,
                averageConfidence,
                lowConfidenceLines,
                false
        );
    }
}