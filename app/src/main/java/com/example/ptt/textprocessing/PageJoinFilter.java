package com.example.ptt.textprocessing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Связывает постранично распознанный текст в единый документ.
 *
 * <p>Модель эту задачу не решает: она видит каждую страницу отдельным
 * вызовом и не знает, чем кончилась предыдущая. Обрабатываются:
 * <ul>
 *   <li>перенос внутри слова через дефис: «фило-\nсофия» → «философия»;</li>
 *   <li>обрыв слова на границе страниц: последнее слово без знака
 *       препинания + следующая страница со строчной → склейка без пробела;</li>
 *   <li>разрыв предложения — соединение через пробел;</li>
 *   <li>номера страниц по краям (отдельные строки из цифр).</li>
 * </ul>
 *
 * <p>Модель не используется, время работы не зависит от размера документа.
 */
public final class PageJoinFilter {

    private static final int MIN_PAGE_NUMBER_LENGTH = 1;
    private static final int MAX_PAGE_NUMBER_LENGTH = 4;

    private static final int MIN_SPLIT_WORD_LENGTH = 2;

    /**
     * Доля страницы снизу, в которой ищутся подстрочные сноски.
     * По всей странице нельзя: под шаблон попадут строки на цифру
     * вроде «1. Что такое философия».
     */
    private static final double FOOTNOTE_ZONE_RATIO = 0.66;

    /**
     * Сколько последних непустых строк всегда считаются зоной сносок.
     * Одного процентного порога мало: он считается от числа строк вместе
     * с пустыми, а после OCR пустых строк много — граница зоны уезжает
     * выше реальной сноски.
     */
    private static final int FOOTNOTE_TAIL_LINES = 5;

    /**
     * Внутристраничный перенос по слогам: буква, дефис, перевод строки,
     * буква. «отобража-\nющих» → «отображающих».
     */
    private static final Pattern INTRA_PAGE_HYPHEN = Pattern.compile(
            "([а-яёa-z])-[ \\t]*\\R[ \\t]*([а-яёa-z])"
    );

    /**
     * Перенос строки внутри абзаца: в конце строки НЕ стоит знак конца
     * предложения или открывающая скобка. Хвостовые пробелы съедаются
     * {@code [ \t]*}: прежний вариант требовал пробел перед переводом
     * строки, и строки без хвостового пробела (обычный случай OCR)
     * не склеивались.
     */
    private static final Pattern SOFT_LINE_BREAK = Pattern.compile(
            "([^.!?:;\\n)}\\]])[ \\t]*\\R[ \\t]*([а-яёa-z])"
    );

    /**
     * Номер пункта списка отдельной строкой: детектор иногда отдаёт «5.»
     * своим регионом. Присоединяется к следующей строке через пробел.
     * Только ВНУТРИ страницы (lookbehind на перевод строки): номер страницы
     * первой или последней строкой убирает {@code prepare()} по краям текста.
     */
    private static final Pattern LIST_NUMBER_BREAK = Pattern.compile(
            "(?<=\\n)(\\d{1,2}[.)]?)[ \\t]*\\R[ \\t]*(?=\\S)"
    );

    /**
     * Строка подстрочной сноски: маркер (¹²³…, *, номер) и заглавная
     * буква. Пример: «¹ Кант, И. Сочинения: в 6 т.».
     */
    private static final Pattern FOOTNOTE_LINE = Pattern.compile(
            "^[¹²³⁴⁵⁶⁷⁸⁹⁰*]+\\s*[А-ЯЁA-Z].*"
    );

    private static final Pattern FOOTNOTE_NUMERIC = Pattern.compile(
            "^\\d{1,2}[.)]?\\s*[А-ЯЁA-Z][а-яёa-z]+,\\s*[А-ЯЁA-Z]\\."
    );

    /**
     * Библиографический указатель: том, страница, издание.
     * Примеры: «- М., 1964. - Т. 2. - С. 204.», «в 6 т. / И. Кант».
     * Применяется только в нижней зоне страницы и к коротким строкам,
     * чтобы не выхватить обычный текст.
     */
    private static final Pattern FOOTNOTE_BIBLIO = Pattern.compile(
            ".*(?:[–—-]\\s*С\\.\\s*\\d+|в\\s+\\d+\\s+т\\.|[–—-]\\s*Т\\.\\s*\\d+).*"
    );

    /**
     * Максимальная длина строки, которая может считаться сноской
     * по библиографическому признаку. Сноска — одна-две строки набора;
     * длиннее — это абзац, где ссылка на том встретилась случайно.
     */
    private static final int MAX_BIBLIO_FOOTNOTE_LENGTH = 160;

    private static final Pattern MISSING_SPACE_AFTER_PUNCT = Pattern.compile(
            "([,;:])([А-ЯЁA-Zа-яёa-z])"
    );

    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile(
            "[ \\t]+([,.;:!?])"
    );

    /**
     * Пропущенный пробел после точки предложения: строчная буква
     * (возможно с закрывающей кавычкой), точка, заглавная
     * («цивилизация».Можно»). Аббревиатуры не трогаются:
     * «т.е.» (строчная после точки) и «И. Кант» (заглавная до точки).
     */
    private static final Pattern SENTENCE_PERIOD_SPACE = Pattern.compile(
            "([а-яё][»\"]?)\\.([А-ЯЁ])"
    );

    /**
     * Пропущенный пробел после тире: «философии -общепринятый»,
     * «Мировоззрение -это:». Дефисы внутри слов («конфуционно-китайская»)
     * не трогаются: там перед дефисом нет пробела.
     */
    private static final Pattern DASH_MISSING_SPACE = Pattern.compile(
            "(?<= )-(?=[а-яёa-z])"
    );

    /**
     * Тире без пробелов с обеих сторон перед служебным словом:
     * «Мировоззрение-это:». Частицы («кто-то», «что-либо») не трогаются:
     * в списке только слова, которые не бывают дефисными частицами.
     */
    private static final Pattern DASH_BEFORE_FUNCTION_WORD = Pattern.compile(
            "([а-яё])-(это|вот|тут|там|значит|однако|поэтому|следовательно)"
                    + "(?=[а-яё:.!,?])"
    );

    private static final Pattern MULTIPLE_SPACES = Pattern.compile("[ \\t]{2,}");

    /**
     * Хвостовые пробелы строки. Невидимы в просмотре, но при склейке
     * строк дают двойные пробелы на стыках.
     */
    private static final Pattern TRAILING_LINE_SPACES = Pattern.compile(
            "[ \\t]+(?=\\n)"
    );

    /**
     * Чужая «i» внутри кириллического слова: «философія», «мудрості».
     * Здесь не только латинская {@code i}, но и украинская {@code і}
     * (U+0456): визуально неотличимы от русской «и», в русском слове
     * появиться не могут.
     */
    private static final Pattern LATIN_I_IN_CYRILLIC = Pattern.compile(
            "([А-ЯЁа-яё])[i\u0456І]|[i\u0456І]([А-ЯЁа-яё])"
    );

    /**
     * Слово со сбитым регистром: две и более заглавных в начале, строчные
     * в конце: «ФИЛОСОфия». Границы слова заданы явно — {@code \b} в Java
     * по умолчанию не считает кириллицу словесными символами.
     */
    private static final Pattern BROKEN_CAPS_WORD = Pattern.compile(
            "(?<![А-ЯЁа-яё])([А-ЯЁ]{2,})([а-яё]+)(?![А-ЯЁа-яё])"
    );

    private PageJoinFilter() {
    }

    /**
     * Нормализует текст страницы ДО связывания стыков.
     *
     * <p>Четыре задачи:
     * <ul>
     *   <li><b>Вынос подстрочных сносок.</b> Сноска внизу страницы встаёт
     *       ровно на стык и ломает склейку: страница кончается на
     *       «...народа на на-», следующая начинается с «шей планете», а между ними
     *       «¹ Кант, И. Сочинения». Сноски переносятся в конец.</li>
     *   <li><b>Внутристраничные переносы:</b> «отобража-\nющих» → «отображающих».</li>
     *   <li><b>Мягкие разрывы строк:</b> перенос внутри абзаца → пробел.</li>
     *   <li><b>Пробелы вокруг пунктуации.</b></li>
     * </ul>
     *
     * @param pageText текст страницы; {@code null} допустим
     */
    public static String normalizePageText(String pageText) {
        if (pageText == null || pageText.isEmpty()) {
            return "";
        }

        String text = pageText
                .replace("\r\n", "\n")
                .replace('\r', '\n');

        // Перенос по слогам внутри страницы: буква + дефис + перевод строки.
        text = INTRA_PAGE_HYPHEN.matcher(text).replaceAll("$1$2");

        // Мягкий разрыв строки внутри абзаца: заменяем пробелом.
        text = SOFT_LINE_BREAK.matcher(text).replaceAll("$1 $2");

        // Номер пункта отдельной строкой присоединяется к продолжению.
        text = LIST_NUMBER_BREAK.matcher(text).replaceAll("$1 ");

        return normalizeCyrillicArtifacts(normalizeSpaces(text));
    }

    /**
     * Нормализует пробелы и пунктуацию, НЕ трогая структуру строк.
     *
     * <p>В отличие от {@link #normalizePageText(String)} не склеивает строки:
     * постраничный текст должен сохранить построчную разбивку — по ней
     * {@code OcrQualityAssessor} считает статистику коротких строк, а модель
     * видит структуру страницы.
     */
    public static String normalizeSpaces(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        String result = TRAILING_LINE_SPACES.matcher(text).replaceAll("");
        result = SPACE_BEFORE_PUNCT.matcher(result).replaceAll("$1");
        result = MISSING_SPACE_AFTER_PUNCT.matcher(result).replaceAll("$1 $2");
        result = SENTENCE_PERIOD_SPACE.matcher(result).replaceAll("$1. $2");
        result = DASH_MISSING_SPACE.matcher(result).replaceAll("- ");
        result = DASH_BEFORE_FUNCTION_WORD.matcher(result).replaceAll("$1 - $2");
        result = MULTIPLE_SPACES.matcher(result).replaceAll(" ");
        return result.trim();
    }

    /**
     * Типовые артефакты кириллицы: латинская {@code i} внутри русского слова
     * → «и» («философія» → «философия»); слово со сбитым регистром →
     * целиком заглавными («ФИЛОСОфия» → «ФИЛОСОФИЯ»). Второе правило узкое:
     * «Пифагор», «МГУ», «РФ» под шаблон не подходят.
     */
    public static String normalizeCyrillicArtifacts(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }

        // StringBuffer, а не StringBuilder: перегрузки Matcher для
        // StringBuilder появились только в API 34, здесь minSdk 31.
        Matcher latinI = LATIN_I_IN_CYRILLIC.matcher(text);
        StringBuffer withCyrillicI = new StringBuffer(text.length());
        while (latinI.find()) {
            String replacement = latinI.group(1) != null
                    ? latinI.group(1) + "и"
                    : "и" + latinI.group(2);
            latinI.appendReplacement(
                    withCyrillicI,
                    Matcher.quoteReplacement(replacement)
            );
        }
        latinI.appendTail(withCyrillicI);

        Matcher caps = BROKEN_CAPS_WORD.matcher(withCyrillicI.toString());
        StringBuffer result = new StringBuffer(withCyrillicI.length());
        while (caps.find()) {
            String word = (caps.group(1) + caps.group(2)).toUpperCase(
                    Locale.ROOT
            );
            caps.appendReplacement(
                    result,
                    Matcher.quoteReplacement(word)
            );
        }
        caps.appendTail(result);
        return result.toString();
    }

    /**
     * Строка похожа на подстрочную сноску: маркер {@code ¹²³} или {@code *}
     * с заглавной буквой; номер с точкой; библиографический указатель
     * (на случай, когда надстрочный маркер потерян при OCR:
     * «Кант, И. Сочинения: в 6 т. / И. Кант. – М., 1964. – Т. 2. – С. 204.»).
     * Библиографический признак опасен для обычного текста, поэтому строка
     * ограничена по длине и проверяется только в нижней зоне страницы.
     */
    public static boolean isFootnoteLine(String line) {
        String value = line.trim();
        if (value.isEmpty()) {
            return false;
        }
        return FOOTNOTE_LINE.matcher(value).matches()
                || FOOTNOTE_NUMERIC.matcher(value).matches()
                || isBibliographyLine(value);
    }

    /**
     * Строка — библиографический указатель тома, страницы или издания.
     */
    private static boolean isBibliographyLine(String value) {
        if (value.length() > MAX_BIBLIO_FOOTNOTE_LENGTH) {
            return false;
        }
        return FOOTNOTE_BIBLIO.matcher(value).matches();
    }

    /**
     * Начало библиографической сноски внутри строки: фамилия и инициалы.
     * Реальный случай со страницы 13: OCR склеил конец абзаца и сноску
     * в одну строку («народа на Квант, И. Сочинения: в 6 т. ... – С. 204.»).
     * Вырезать строку целиком нельзя — потеряется «народа на»;
     * отделяется только хвост с «Фамилия, И.».
     */
    private static final Pattern BIBLIO_TAIL = Pattern.compile(
            "\\s+([А-ЯЁ][а-яё]+,\\s*[А-ЯЁ]\\.\\s)"
    );

    /**
     * Сноска хранится отдельно от тела: при склейке стыков соединять нужно
     * именно тела страниц, а сноски собирать в конце документа. Иначе сноска
     * встаёт на стык и склейка идёт с ней.
     */
    private static final class PageParts {
        private final String body;
        private final List<String> footnotes;

        PageParts(String body, List<String> footnotes) {
            this.body = body;
            this.footnotes = footnotes;
        }
    }

    /**
     * Разделяет страницу на тело и подстрочные сноски.
     * Вызывается ДО любой склейки: иначе перенос «на на-» уже соединится
     * со сноской и вырезать её будет нечем.
     *
     * <p>Зона поиска — более широкое из двух: нижняя треть строк страницы
     * или последние {@value #FOOTNOTE_TAIL_LINES} непустых строк (одного
     * процентного порога мало, граница уезжает выше реальной сноски).
     * Сноска вырезается, только если перед ней есть непустой текст.
     */
    private static PageParts splitFootnotes(String pageText) {
        if (pageText == null || pageText.isEmpty()) {
            return new PageParts("", new ArrayList<String>());
        }

        String normalized = pageText
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        String[] rawLines = normalized.split("\n", -1);

        int zoneByRatio = (int) (rawLines.length * FOOTNOTE_ZONE_RATIO);
        int zoneByTail = footnoteTailStart(rawLines);
        int footnoteZoneStart = Math.min(zoneByRatio, zoneByTail);

        List<String> bodyLines = new ArrayList<>(rawLines.length);
        List<String> footnotes = new ArrayList<>();
        for (int i = 0; i < rawLines.length; i++) {
            String line = rawLines[i];
            String trimmed = line.trim();
            if (i >= footnoteZoneStart
                    && !trimmed.isEmpty()
                    && hasBodyText(bodyLines)) {
                // Вся строка — сноска.
                if (isFootnoteLine(trimmed)) {
                    footnotes.add(trimmed);
                    continue;
                }
                // Сноска приклеена к концу абзаца одной строкой.
                String[] split = splitGluedFootnote(trimmed);
                if (split != null) {
                    bodyLines.add(split[0]);
                    footnotes.add(split[1]);
                    continue;
                }
            }
            bodyLines.add(line);
        }

        return new PageParts(
                normalizePageText(String.join("\n", bodyLines)),
                footnotes
        );
    }

    /**
     * Индекс строки, с которой начинаются последние
     * {@value #FOOTNOTE_TAIL_LINES} непустых строк.
     *
     * @return индекс в массиве строк; 0, если непустых строк меньше
     */
    private static int footnoteTailStart(String[] lines) {
        int counted = 0;
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].trim().isEmpty()) {
                continue;
            }
            counted++;
            if (counted >= FOOTNOTE_TAIL_LINES) {
                return i;
            }
        }
        return 0;
    }

    /**
     * Отделяет сноску, приклеенную OCR к концу строки основного текста:
     * «народа на Квант, И. Сочинения: ... – С. 204.» → тело «народа на» +
     * сноска «Квант, И. Сочинения: ...». Фамилия «Квант» вместо «Кант» —
     * след слипшегося с предлогом «на» надстрочного маркера «¹»; для
     * склейки стыков это не важно.
     *
     * @return {@code {тело, сноска}} или {@code null}, если хвоста нет
     */
    private static String[] splitGluedFootnote(String line) {
        Matcher matcher = BIBLIO_TAIL.matcher(line);
        if (!matcher.find() || matcher.start() == 0) {
            return null;
        }
        String body = line.substring(0, matcher.start()).trim();
        String note = line.substring(matcher.start()).trim();
        if (body.isEmpty() || !isBibliographyLine(note)) {
            return null;
        }
        return new String[]{body, note};
    }

    private static boolean hasBodyText(List<String> lines) {
        for (String line : lines) {
            if (!line.trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Связывает страницы в единый текст.
     *
     * @param pages тексты страниц по порядку; {@code null} допустим
     * @return связный текст
     */
    public static String join(List<String> pages) {
        if (pages == null || pages.isEmpty()) {
            return "";
        }

        List<String> cleaned = new ArrayList<>(pages.size());
        List<String> allFootnotes = new ArrayList<>();

        for (String page : pages) {
            PageParts parts = splitFootnotes(page);
            allFootnotes.addAll(parts.footnotes);

            String prepared = prepare(parts.body);
            if (!prepared.isEmpty()) {
                cleaned.add(prepared);
            }
        }

        String result;
        if (cleaned.isEmpty()) {
            result = "";
        } else if (cleaned.size() == 1) {
            result = cleaned.get(0);
        } else {
            StringBuilder builder = new StringBuilder(cleaned.get(0));
            for (int i = 1; i < cleaned.size(); i++) {
                appendJoined(builder, cleaned.get(i));
            }
            result = builder.toString();
        }

        // Сноски собраны в конце документа: на стыке страниц они рвали
        // основной поток и ломали склейку разорванных слов.
        if (!allFootnotes.isEmpty()) {
            StringBuilder withFootnotes = new StringBuilder(result.trim());
            if (withFootnotes.length() > 0) {
                withFootnotes.append("\n\n");
            }
            withFootnotes.append(String.join("\n", allFootnotes));
            return withFootnotes.toString();
        }

        return result;
    }

    /**
     * Готовит тело страницы: убирает номера страниц по краям.
     * Вынос сносок и нормализация переносов уже выполнены в
     * {@link #splitFootnotes(String)} и {@link #normalizePageText(String)}.
     */
    private static String prepare(String body) {
        if (body == null) {
            return "";
        }

        String text = body.trim();
        if (text.isEmpty()) {
            return "";
        }

        String[] lines = text.split("\n", -1);
        int start = 0;
        int end = lines.length - 1;

        // Номера страниц в начале.
        while (start <= end && isPageNumber(lines[start])) {
            start++;
        }
        // Номера страниц в конце.
        while (end >= start && isPageNumber(lines[end])) {
            end--;
        }

        if (start > end) {
            return "";
        }

        StringBuilder builder = new StringBuilder();
        for (int i = start; i <= end; i++) {
            String line = lines[i];
            if (builder.length() > 0) {
                // Перенос слова через дефис внутри страницы:
                // «филосо-» на одной строке, «софия» на следующей.
                int last = builder.length() - 1;
                if (builder.charAt(last) == '-'
                        && !line.isEmpty()
                        && Character.isLowerCase(line.charAt(0))) {
                    builder.setLength(last);
                    builder.append(line);
                    continue;
                }
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.toString().trim();
    }

    /**
     * Присоединяет новую страницу к результату, выбирая способ соединения
     * по последнему символу предыдущей и первому символу следующей.
     */
    private static void appendJoined(StringBuilder result, String next) {
        if (next.isEmpty()) {
            return;
        }

        String current = result.toString();
        int tailIndex = lastNonSpaceIndex(current);
        if (tailIndex < 0) {
            result.append(next);
            return;
        }

        char tail = current.charAt(tailIndex);
        char head = next.charAt(0);

        // Случай 1: слово разорвано дефисом на конце предыдущей страницы.
        if (tail == '-') {
            // Убираем дефис и приклеиваем без пробела только если
            // продолжение начинается со строчной буквы.
            if (Character.isLowerCase(head)) {
                result.setLength(tailIndex);
                result.append(next);
                return;
            }
        }

        // Последнее слово предыдущей страницы.
        String lastWord = lastWordOf(current, tailIndex);

        // Случай 2: слово обрывается на границе страниц.
        // Признак: последнее слово достаточно длинное, не заканчивается
        // знаком препинания, а следующая страница начинается со строчной.
        if (Character.isLowerCase(head)
                && !isSentenceEnd(tail)
                && isLikelyBrokenWord(lastWord)) {
            result.append(next);
            return;
        }

        // Случай 3: граница предложения или абзаца.
        // Если следующая страница начинается с заглавной буквы —
        // это новая мысль, ставим перевод строки. Если со строчной —
        // продолжаем текст через пробел.
        if (Character.isLowerCase(head)) {
            result.append(' ').append(next);
            return;
        }

        result.append('\n').append(next);
    }

    /**
     * Может ли последнее слово быть началом слова, продолженного
     * на следующей странице. Признаки обрыва: слово достаточно длинное,
     * не заканчивается на гласную и не содержит знаков препинания.
     */
    private static boolean isLikelyBrokenWord(String word) {
        if (word.length() < MIN_SPLIT_WORD_LENGTH) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            char symbol = word.charAt(i);
            if (!Character.isLetter(symbol) && symbol != '-') {
                return false;
            }
        }
        char last = word.charAt(word.length() - 1);
        return !isVowel(last);
    }

    private static boolean isVowel(char symbol) {
        char lower = Character.toLowerCase(symbol);
        return lower == 'а' || lower == 'е' || lower == 'ё'
                || lower == 'и' || lower == 'о' || lower == 'у'
                || lower == 'ы' || lower == 'э' || lower == 'ю'
                || lower == 'я'
                || lower == 'a' || lower == 'e' || lower == 'i'
                || lower == 'o' || lower == 'u' || lower == 'y';
    }

    /**
     * Только точка, восклицательный и вопросительный знаки. Двоеточие,
     * точка с запятой и скобка — внутренняя пунктуация: после них
     * предложение обычно продолжается.
     */
    private static boolean isSentenceEnd(char symbol) {
        return symbol == '.' || symbol == '!' || symbol == '?';
    }

    private static int lastNonSpaceIndex(String text) {
        for (int i = text.length() - 1; i >= 0; i--) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static String lastWordOf(String text, int tailIndex) {
        int start = tailIndex;
        while (start > 0) {
            char symbol = text.charAt(start - 1);
            if (Character.isWhitespace(symbol) || symbol == '\n') {
                break;
            }
            start--;
        }
        return text.substring(start, tailIndex + 1);
    }

    /**
     * Является ли строка номером страницы: только цифры,
     * возможно с точками или дефисами по краям.
     */
    static boolean isPageNumber(String line) {
        String value = line.trim();
        if (value.isEmpty()
                || value.length() > MAX_PAGE_NUMBER_LENGTH + 2
                || value.length() < MIN_PAGE_NUMBER_LENGTH) {
            return false;
        }

        // Отбрасываем обрамляющие точки и дефисы: «18», «— 18 —», «18.».
        int start = 0;
        int end = value.length() - 1;
        while (start <= end && isNumberDecoration(value.charAt(start))) {
            start++;
        }
        while (end >= start && isNumberDecoration(value.charAt(end))) {
            end--;
        }
        if (start > end) {
            return false;
        }

        String digits = value.substring(start, end + 1);
        if (digits.isEmpty() || digits.length() > MAX_PAGE_NUMBER_LENGTH) {
            return false;
        }
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNumberDecoration(char symbol) {
        return symbol == '.' || symbol == ',' || symbol == '-'
                || symbol == '—' || symbol == '–' || symbol == '·'
                || symbol == '|' || symbol == '(' || symbol == ')';
    }
}
