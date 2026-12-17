package com.example.ptt.ocr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Геометрическая фильтрация строк OCR.
 *
 * <p>На страницах с колонками, врезками и колонтитулами строки из разных
 * областей идут вперемешку: строка из врезки попадает между строками
 * основного текста — получаются обрывки вроде «Юго-В» и «правлен».
 * Отбрасываются подозрительно узкие строки (меньше
 * {@value #MIN_WIDTH_RATIO} от типичной ширины) и строки вне основной
 * горизонтальной полосы (колонтитулы).
 *
 * <p>Строки не удаляются молча: возвращаются оба списка — принятые
 * и отброшенные, чтобы вызывающий код мог записать это в отчёт.
 */
public final class OcrLayoutFilter {

    /** Строка уже этого отношения к типичной ширине считается врезкой. */
    private static final double MIN_WIDTH_RATIO = 0.45;

    /**
     * Пересечение по вертикали с широкой строкой, чтобы считать узкую
     * строку фрагментом той же визуальной строки (номер пункта, слово).
     */
    private static final double SAME_LINE_OVERLAP_RATIO = 0.5;

    /**
     * Максимальный горизонтальный зазор до широкой строки той же
     * визуальной строки, в долях высоты узкой строки.
     */
    private static final double SAME_LINE_GAP_RATIO = 2.0;

    /**
     * Максимальный вертикальный зазор под широкой строкой, чтобы узкая
     * считалась её продолжением (короткая вторая строка абзаца/пункта).
     */
    private static final double CONTINUATION_GAP_RATIO = 1.2;

    /** Допустимое отношение высот ячеек одного ряда схемы. */
    private static final float CELL_HEIGHT_RATIO_MIN = 0.6f;
    private static final float CELL_HEIGHT_RATIO_MAX = 1.6f;

    /** Отступ от краёв блока для центра заголовка схемы (доля блока). */
    private static final float TITLE_CENTER_MARGIN = 0.3f;

    /** Минимум строк, чтобы статистика ширины была осмысленной. */
    private static final int MIN_LINES_FOR_STATISTICS = 5;

    /**
     * 8 % — запас на перспективные искажения при съёмке с рук:
     * фото страницы не бывает строго прямоугольным, строки у краёв смещаются.
     */
    private static final double MARGIN_TOLERANCE_RATIO = 0.08;

    /**
     * Строка уже этой доли ширины блока, прижатая к краю, считается
     * обрывком соседней страницы.
     */
    private static final double EDGE_FRAGMENT_WIDTH_RATIO = 0.35;

    /**
     * Перцентили 5 и 95 отсекают единичные выбросы (обрывки соседней
     * страницы), но не сжимают блок до одной колонки на двухколоночной вёрстке.
     */
    private static final double LOW_PERCENTILE = 5.0;
    private static final double HIGH_PERCENTILE = 95.0;

    private OcrLayoutFilter() {
    }

    public static final class Result {
        private final List<OcrLine> kept;
        private final List<OcrLine> removed;
        private final int medianWidth;

        Result(List<OcrLine> kept, List<OcrLine> removed, int medianWidth) {
            this.kept = Collections.unmodifiableList(kept);
            this.removed = Collections.unmodifiableList(removed);
            this.medianWidth = medianWidth;
        }

        public List<OcrLine> getKept() {
            return kept;
        }

        public List<OcrLine> getRemoved() {
            return removed;
        }

        public int getMedianWidth() {
            return medianWidth;
        }

        public boolean hasRemovals() {
            return !removed.isEmpty();
        }

        public String describe() {
            if (removed.isEmpty()) {
                return "строк " + kept.size()
                        + ", медианная ширина " + medianWidth
                        + ", все вписаны в поток";
            }
            StringBuilder text = new StringBuilder();
            text.append("строк ").append(kept.size() + removed.size())
                    .append(", медианная ширина ").append(medianWidth)
                    .append(", отброшено ").append(removed.size())
                    .append(", порог ")
                    .append(Math.round(medianWidth * MIN_WIDTH_RATIO));
            for (int i = 0; i < removed.size() && i < 8; i++) {
                OcrLine line = removed.get(i);
                text.append("\n  • «").append(line.getText())
                        .append("» ширина ").append(widthOf(line));
            }
            if (removed.size() > 8) {
                text.append("\n  • и ещё ").append(removed.size() - 8);
            }
            return text.toString();
        }
    }

    /**
     * Отсеивает обрывки соседней страницы на краях кадра и мусор на полях.
     *
     * <p>Отличие от {@link #filter(List)}: тот удаляет все узкие строки,
     * из-за чего пропадают заголовки («РАЗДЕЛ 1»), подписи врезок
     * («Вы узнаете:») и короткие последние строки абзацев. Здесь решение
     * по положению: строка отбрасывается, только если её центр вышел
     * за пределы текстового блока (медианные левая и правая границы всех
     * строк; медиана устойчива к выбросам).
     *
     * <p>Полностью узкая страница (оглавление, список) не должна быть
     * опустошена: если осталось меньше половины строк, возвращается исходный список.
     *
     * @param lines строки, возвращённые OCR; порядок сохраняется
     */
    public static List<OcrLine> filterByPageMargins(List<OcrLine> lines) {
        if (lines == null || lines.size() < MIN_LINES_FOR_STATISTICS) {
            return lines;
        }

        List<Float> lefts = new ArrayList<>(lines.size());
        List<Float> rights = new ArrayList<>(lines.size());
        for (OcrLine line : lines) {
            if (!line.hasGeometry()) {
                continue;
            }
            float minX = line.getLeft();
            float maxX = line.getRight();
            if (maxX > minX) {
                lefts.add(minX);
                rights.add(maxX);
            }
        }
        if (lefts.size() < MIN_LINES_FOR_STATISTICS) {
            return lines;
        }

        Collections.sort(lefts);
        Collections.sort(rights);

        // Границы нормального текста — по перцентилям всего распределения.
        //
        // Медианы left и right вычисляются независимо и разваливаются
        // на двухколоночной вёрстке: на реальной странице 42 это дало блок
        // 1677..1872 при ширине 1920 — фильтр отбросил половину текста.
        //
        // Перцентили, а не минимум/максимум: одна выбросная строка
        // не должна расширять диапазон на всю страницу.
        float leftEdge = percentile(lefts, LOW_PERCENTILE);
        float rightEdge = percentile(rights, HIGH_PERCENTILE);
        float bodyWidth = rightEdge - leftEdge;
        if (bodyWidth <= 0) {
            return lines;
        }

        float leftBound = leftEdge - bodyWidth * (float) MARGIN_TOLERANCE_RATIO;
        float rightBound = rightEdge + bodyWidth * (float) MARGIN_TOLERANCE_RATIO;

        // Строже границы для узких фрагментов.
        float fragmentLeftBound =
                leftEdge - bodyWidth * (float) MARGIN_TOLERANCE_RATIO * 2;
        float fragmentRightBound =
                rightEdge + bodyWidth * (float) MARGIN_TOLERANCE_RATIO * 2;

        List<OcrLine> filtered = new ArrayList<>(lines.size());
        for (OcrLine line : lines) {
            if (!line.hasGeometry()) {
                filtered.add(line);
                continue;
            }
            float minX = line.getLeft();
            float maxX = line.getRight();
            if (maxX <= minX) {
                filtered.add(line);
                continue;
            }
            float centerX = (minX + maxX) * 0.5f;
            float widthRatio = (maxX - minX) / bodyWidth;

            // Центр строки вне диапазона текста — обрывок соседней страницы.
            if (centerX < leftBound || centerX > rightBound) {
                continue;
            }

            // Узкий фрагмент, у которого край выходит за допуск.
            if (widthRatio < EDGE_FRAGMENT_WIDTH_RATIO
                    && (minX < fragmentLeftBound || maxX > fragmentRightBound)) {
                continue;
            }

            filtered.add(line);
        }

        // Защита от чрезмерного отсева.
        return filtered.size() * 2 >= lines.size() ? filtered : lines;
    }

    /**
     * Значение перцентиля в отсортированном списке (0..100).
     * Индекс округляется вниз: при 21 строке 95 % даёт 19.95, а округление
     * вверх попадает на индекс 20 — тот самый выброс, который надо отсеять.
     */
    private static float percentile(List<Float> sorted, double percent) {
        if (sorted.isEmpty()) {
            return 0f;
        }
        int index = (int) Math.floor(sorted.size() * percent / 100.0);
        index = Math.max(0, Math.min(sorted.size() - 1, index));
        return sorted.get(index);
    }

    /**
     * Фильтрует строки по геометрии.
     *
     * @param lines строки, возвращённые OCR; порядок сохраняется
     */
    public static Result filter(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return new Result(
                    Collections.<OcrLine>emptyList(),
                    Collections.<OcrLine>emptyList(),
                    0
            );
        }

        List<Integer> widths = new ArrayList<>(lines.size());
        for (OcrLine line : lines) {
            int width = widthOf(line);
            if (width > 0) {
                widths.add(width);
            }
        }

        // Мало данных — статистика ненадёжна, ничего не отбрасываем.
        if (widths.size() < MIN_LINES_FOR_STATISTICS) {
            return new Result(new ArrayList<>(lines), new ArrayList<OcrLine>(), 0);
        }

        Collections.sort(widths);
        int medianWidth = widths.get(widths.size() / 2);
        double threshold = medianWidth * MIN_WIDTH_RATIO;

        List<OcrLine> wide = new ArrayList<>();
        List<OcrLine> narrow = new ArrayList<>();
        for (OcrLine line : lines) {
            if (!line.hasGeometry() || widthOf(line) <= 0) {
                continue;
            }
            if (widthOf(line) >= threshold) {
                wide.add(line);
            } else {
                narrow.add(line);
            }
        }

        List<OcrLine> kept = new ArrayList<>(lines.size());
        List<OcrLine> removed = new ArrayList<>();

        for (OcrLine line : lines) {
            int width = widthOf(line);
            // Строки без координат или пустые не оцениваем — оставляем.
            // Узкие в основном потоке (номера пунктов, продолжения абзацев),
            // ряды ячеек схем и центрированные заголовки тоже оставляем.
            if (width <= 0 || width >= threshold
                    || isPartOfMainFlow(line, wide)
                    || isRowOfCells(line, narrow)
                    || isCenteredTitle(line, wide)) {
                kept.add(line);
            } else {
                removed.add(line);
            }
        }

        // Защита от чрезмерной фильтрации: если отброшено больше половины
        // строк, значит страница состоит из узких строк (например,
        // оглавление или список) — фильтр ошибся.
        if (removed.size() * 2 > lines.size()) {
            return new Result(new ArrayList<>(lines), new ArrayList<OcrLine>(), medianWidth);
        }

        return new Result(kept, removed, medianWidth);
    }

    /**
     * Два признака (стр. 57: фильтр съедал номера пунктов и короткие вторые
     * строки вопросов «ализма?», «из этих школ?»): стоит на одной визуальной
     * строке с широкой (пересечение по вертикали и малый зазор) или является
     * продолжением широкой строки сразу под ней. Изолированные узкие «стопки»
     * (врезки, боковые подписи) под признаки не попадают и отбрасываются.
     */
    private static boolean isPartOfMainFlow(OcrLine narrow, List<OcrLine> wide) {
        if (!narrow.hasGeometry()) {
            return false;
        }
        float height = narrow.getBottom() - narrow.getTop();
        if (height <= 0f) {
            return false;
        }

        for (OcrLine broad : wide) {
            float overlapY = Math.min(broad.getBottom(), narrow.getBottom())
                    - Math.max(broad.getTop(), narrow.getTop());
            float gapX = Math.max(broad.getLeft(), narrow.getLeft())
                    - Math.min(broad.getRight(), narrow.getRight());
            if (overlapY >= SAME_LINE_OVERLAP_RATIO * height
                    && gapX <= SAME_LINE_GAP_RATIO * height) {
                return true;
            }

            float gapY = narrow.getTop() - broad.getBottom();
            float overlapX = Math.min(broad.getRight(), narrow.getRight())
                    - Math.max(broad.getLeft(), narrow.getLeft());
            if (gapY >= 0f
                    && gapY <= CONTINUATION_GAP_RATIO * height
                    && overlapX >= 0.3f * narrow.getWidth()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Рядом по горизонтали есть другая узкая строка той же визуальной строки
     * и сравнимой высоты. Изолированные узкие «стопки» (врезки, обрывки
     * соседней страницы) признака не получают. Стр. 14: ряды плашек
     * схемы «Типы мировоззрения».
     */
    private static boolean isRowOfCells(OcrLine cell, List<OcrLine> narrow) {
        if (!cell.hasGeometry()) {
            return false;
        }
        float height = cell.getBottom() - cell.getTop();
        if (height <= 0f) {
            return false;
        }
        for (OcrLine other : narrow) {
            if (other == cell || !other.hasGeometry()) {
                continue;
            }
            float otherHeight = other.getBottom() - other.getTop();
            if (otherHeight <= 0f) {
                continue;
            }
            float ratio = otherHeight / height;
            if (ratio < CELL_HEIGHT_RATIO_MIN || ratio > CELL_HEIGHT_RATIO_MAX) {
                continue;
            }
            float overlap = Math.min(other.getBottom(), cell.getBottom())
                    - Math.max(other.getTop(), cell.getTop());
            if (overlap < SAME_LINE_OVERLAP_RATIO * Math.min(height, otherHeight)) {
                continue;
            }
            float gap = Math.max(other.getLeft(), cell.getLeft())
                    - Math.min(other.getRight(), cell.getRight());
            if (gap >= -0.2f * height) {
                return true;
            }
        }
        return false;
    }

    /**
     * Узкая изолированная строка по центру текстового блока —
     * заголовок схемы или титул («Типы мировоззрения» белым по чёрному).
     * Боковые врезки и колонтитулы по центру не стоят.
     */
    private static boolean isCenteredTitle(OcrLine line, List<OcrLine> wide) {
        if (!line.hasGeometry() || wide.isEmpty()) {
            return false;
        }
        float left = Float.MAX_VALUE;
        float right = -Float.MAX_VALUE;
        for (OcrLine broad : wide) {
            left = Math.min(left, broad.getLeft());
            right = Math.max(right, broad.getRight());
        }
        float block = right - left;
        if (block <= 0f) {
            return false;
        }
        float center = (line.getLeft() + line.getRight()) * 0.5f;
        if (center < left + TITLE_CENTER_MARGIN * block
                || center > right - TITLE_CENTER_MARGIN * block) {
            return false;
        }
        float height = line.getBottom() - line.getTop();
        if (height <= 0f) {
            return false;
        }
        for (OcrLine broad : wide) {
            float overlap = Math.min(broad.getBottom(), line.getBottom())
                    - Math.max(broad.getTop(), line.getTop());
            if (overlap >= SAME_LINE_OVERLAP_RATIO * height) {
                return false;
            }
        }
        return true;
    }

    public static List<OcrLine> sortByPosition(List<OcrLine> lines) {
        List<OcrLine> sorted = new ArrayList<>(lines);
        Collections.sort(sorted, new Comparator<OcrLine>() {
            @Override
            public int compare(OcrLine first, OcrLine second) {
                float firstTop = topOf(first);
                float secondTop = topOf(second);
                if (Math.abs(firstTop - secondTop) > 10f) {
                    return Float.compare(firstTop, secondTop);
                }
                return Float.compare(leftOf(first), leftOf(second));
            }
        });
        return sorted;
    }

    static int widthOf(OcrLine line) {
        if (!line.hasGeometry()) {
            return 0;
        }
        return Math.round(line.getWidth());
    }

    private static float topOf(OcrLine line) {
        return line.hasGeometry() ? line.getTop() : 0f;
    }

    private static float leftOf(OcrLine line) {
        return line.hasGeometry() ? line.getLeft() : 0f;
    }
}
