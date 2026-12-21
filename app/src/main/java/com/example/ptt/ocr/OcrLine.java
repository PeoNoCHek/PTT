package com.example.ptt.ocr;

import android.graphics.PointF;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OcrLine {

    private final String text;
    private final float confidence;
    private final List<PointF> points;

    /** Считаются один раз в конструкторе: геометрия нужна нескольким фильтрам. */
    private final float minX;
    private final float maxX;
    private final float minY;
    private final float maxY;

    public OcrLine(String text, float confidence, List<PointF> points) {
        this(text, confidence, points, coordinatesOf(points));
    }

    /** Конструктор с явными границами прямоугольника: {left, top, right, bottom}. */
    public OcrLine(
            String text,
            float confidence,
            List<PointF> points,
            float[] bounds
    ) {
        this.text = text;
        this.confidence = confidence;

        if (points == null) {
            this.points = Collections.emptyList();
        } else {
            List<PointF> copiedPoints = new ArrayList<>(points.size());
            for (PointF point : points) {
                copiedPoints.add(new PointF(point.x, point.y));
            }
            this.points = Collections.unmodifiableList(copiedPoints);
        }

        if (bounds != null && bounds.length >= 4) {
            this.minX = bounds[0];
            this.minY = bounds[1];
            this.maxX = bounds[2];
            this.maxY = bounds[3];
        } else {
            float[] computed = coordinatesOf(this.points);
            this.minX = computed == null ? 0f : computed[0];
            this.minY = computed == null ? 0f : computed[1];
            this.maxX = computed == null ? 0f : computed[2];
            this.maxY = computed == null ? 0f : computed[3];
        }
    }

    /** Границы {left, top, right, bottom} по точкам контура. */
    private static float[] coordinatesOf(List<PointF> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        float left = Float.MAX_VALUE;
        float top = Float.MAX_VALUE;
        float right = -Float.MAX_VALUE;
        float bottom = -Float.MAX_VALUE;
        for (PointF point : points) {
            left = Math.min(left, point.x);
            right = Math.max(right, point.x);
            top = Math.min(top, point.y);
            bottom = Math.max(bottom, point.y);
        }
        return new float[]{left, top, right, bottom};
    }

    public String getText() {
        return text;
    }

    public float getConfidence() {
        return confidence;
    }

    public List<PointF> getPoints() {
        return points;
    }

    public float getLeft() {
        return minX;
    }

    public float getRight() {
        return maxX;
    }

    public float getTop() {
        return minY;
    }

    public float getBottom() {
        return maxY;
    }

    public float getWidth() {
        return Math.max(0f, maxX - minX);
    }

    /** Проверяется ненулевая ширина или высота, а не список точек. */
    public boolean hasGeometry() {
        return maxX > minX || maxY > minY;
    }
}
