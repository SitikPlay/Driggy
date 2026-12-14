/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея перехвата View с PorterDuffXfermode / setProgressBarInfo основана на проекте MargyT
 * (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Реализация переписана с нуля для Driggy: вместо растрового пробующего Bitmap используется
 * неаллоцирующий перехватывающий Canvas и кривые Безье для морфинга фигур Material.
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Заменяет штатные двойные шарики загрузки TikTok на плавно трансформирующиеся
 * геометрические фигуры Material 3 в активном акцентном цвете.
 */
public final class LoadingHook {

    private static final int KEYFRAME_MS = 1600;
    private static final int SPIN_PERIOD_MS = 3200;
    private static final float MAX_CONTROL_EXTENT = 2048f;

    // 4 ключевых контура по 12 управляющих точек кубических Безье (четырёхдуговой суперкруг):
    // индексы: 0..1 - круг/сквиркл, 1..2 - 4-лепестковый цветок, 2..3 - мягкий ромб, 3..0 - капсула.
    private static final float[] SHAPE_RADII_FACTORS = {
        // [radiusScaleX, radiusScaleY, handleScale, lobeDepth]
        0.95f, 0.95f, 0.62f, 0.00f,  // Скруглённый суперэллипс
        0.96f, 0.96f, 0.70f, 0.22f,  // Мягкий клевер
        0.90f, 0.90f, 0.34f, -0.14f, // Мягкий бриллиант / щит
        1.00f, 0.72f, 0.56f, 0.00f,  // Горизонтальная пилюля
    };

    private static final Set<String> UNSUPPORTED_CLASSES = Collections.newSetFromMap(
            new ConcurrentHashMap<String, Boolean>()
    );
    private static final ConcurrentHashMap<Class<?>, Method> DRAW_METHOD_CACHE =
            new ConcurrentHashMap<Class<?>, Method>();
    private static final ThreadLocal<Boolean> DRY_RUN_GUARD = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final Path WORK_PATH = new Path();
    private static final Paint FILL_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static ProbeCanvas sharedProbeCanvas;

    static {
        FILL_PAINT.setStyle(Paint.Style.FILL);
    }

    private LoadingHook() {}

    public static boolean draw(View targetView, Canvas targetCanvas) {
        if (Boolean.TRUE.equals(DRY_RUN_GUARD.get())) {
            return false;
        }
        try {
            if (!isEligibleLoader(targetView, targetCanvas)) {
                return false;
            }
            int w = targetView.getWidth();
            int h = targetView.getHeight();
            if (!originalWouldRender(targetView, w, h)) {
                // Штатный индикатор скрыт/остановлен — оставляем управление без нашего рисунка,
                // подавляя оригинальный пустой вызов.
                return true;
            }
            drawExpressiveSpinner(
                    targetCanvas,
                    w * 0.5f,
                    h * 0.5f,
                    Math.min(w, h) * 0.36f,
                    AccentHook.colour()
            );
            if (targetView.isShown()) {
                targetView.postInvalidateOnAnimation();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isEligibleLoader(View view, Canvas canvas) {
        if (view == null || canvas == null || !DriggyConfig.loadingShapes()) {
            return false;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return false;
        }
        if (!view.isAttachedToWindow() || view.getVisibility() != View.VISIBLE) {
            return false;
        }
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 0 || h <= 0 || w > MAX_CONTROL_EXTENT || h > MAX_CONTROL_EXTENT) {
            return false;
        }
        return !UNSUPPORTED_CLASSES.contains(view.getClass().getName());
    }

    private static boolean originalWouldRender(View view, int w, int h) {
        ProbeCanvas probe = sharedProbeCanvas;
        if (probe == null) {
            probe = new ProbeCanvas();
            sharedProbeCanvas = probe;
        }
        probe.prepare(w, h);

        Method onDrawMethod = resolveOnDraw(view.getClass());
        if (onDrawMethod == null) {
            UNSUPPORTED_CLASSES.add(view.getClass().getName());
            return false;
        }
        DRY_RUN_GUARD.set(Boolean.TRUE);
        int restorePoint = probe.save();
        try {
            onDrawMethod.invoke(view, probe);
        } catch (Throwable ignored) {
            UNSUPPORTED_CLASSES.add(view.getClass().getName());
            return false;
        } finally {
            DRY_RUN_GUARD.set(Boolean.FALSE);
            try {
                probe.restoreToCount(restorePoint);
            } catch (Throwable ignored2) {
            }
        }
        return probe.didEmitVisiblePrimitive();
    }

    private static Method resolveOnDraw(Class<?> cls) {
        Method cached = DRAW_METHOD_CACHE.get(cls);
        if (cached != null) return cached;
        Class<?> cur = cls;
        while (cur != null && View.class.isAssignableFrom(cur)) {
            try {
                Method m = cur.getDeclaredMethod("onDraw", Canvas.class);
                m.setAccessible(true);
                DRAW_METHOD_CACHE.put(cls, m);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    static void drawExpressiveSpinner(Canvas canvas, float cx, float cy, float baseRadius, int color) {
        long now = SystemClock.uptimeMillis();
        float cyclePos = (now % (KEYFRAME_MS * 4L)) / (float) KEYFRAME_MS;
        int fromIdx = ((int) cyclePos) % 4;
        int toIdx = (fromIdx + 1) % 4;
        float t = cyclePos - (int) cyclePos;
        // Кубическая кривая ускорения/замедления без резкого скачка
        float smooth = t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) * 0.5f;

        float sx = lerp(SHAPE_RADII_FACTORS[fromIdx * 4], SHAPE_RADII_FACTORS[toIdx * 4], smooth);
        float sy = lerp(SHAPE_RADII_FACTORS[fromIdx * 4 + 1], SHAPE_RADII_FACTORS[toIdx * 4 + 1], smooth);
        float handle = lerp(SHAPE_RADII_FACTORS[fromIdx * 4 + 2], SHAPE_RADII_FACTORS[toIdx * 4 + 2], smooth);
        float depth = lerp(SHAPE_RADII_FACTORS[fromIdx * 4 + 3], SHAPE_RADII_FACTORS[toIdx * 4 + 3], smooth);

        float angleDeg = (now % SPIN_PERIOD_MS) / (float) SPIN_PERIOD_MS * 360f;
        float breath = 0.94f + 0.06f * (float) Math.cos(now / 280.0);

        buildFourArcMorphPath(WORK_PATH, baseRadius * sx * breath, baseRadius * sy * breath, handle, depth);

        int save = canvas.save();
        canvas.translate(cx, cy);
        canvas.rotate(angleDeg);
        FILL_PAINT.setColor(0xFF000000 | color);
        canvas.drawPath(WORK_PATH, FILL_PAINT);
        canvas.restoreToCount(save);
    }

    private static void buildFourArcMorphPath(
            Path out,
            float rx,
            float ry,
            float handleScale,
            float diagonalPinch
    ) {
        out.reset();
        float diagR = 1f - diagonalPinch;
        float ctrlX = rx * handleScale;
        float ctrlY = ry * handleScale;
        float midX = rx * 0.7071f * diagR;
        float midY = ry * 0.7071f * diagR;

        if (Math.abs(diagonalPinch) < 0.005f) {
            out.moveTo(0f, -ry);
            out.cubicTo(ctrlX, -ry, rx, -ctrlY, rx, 0f);
            out.cubicTo(rx, ctrlY, ctrlX, ry, 0f, ry);
            out.cubicTo(-ctrlX, ry, -rx, ctrlY, -rx, 0f);
            out.cubicTo(-rx, -ctrlY, -ctrlX, -ry, 0f, -ry);
        } else {
            // 8-сегментная кубическая кривая через осевые вершины и диагональные перемычки
            float dCtrl = handleScale * 0.42f;
            out.moveTo(0f, -ry);
            out.cubicTo(rx * dCtrl, -ry, midX - rx * dCtrl * 0.5f, -midY - ry * dCtrl * 0.5f, midX, -midY);
            out.cubicTo(midX + rx * dCtrl * 0.5f, -midY + ry * dCtrl * 0.5f, rx, -ry * dCtrl, rx, 0f);
            out.cubicTo(rx, ry * dCtrl, midX + rx * dCtrl * 0.5f, midY - ry * dCtrl * 0.5f, midX, midY);
            out.cubicTo(midX - rx * dCtrl * 0.5f, midY + ry * dCtrl * 0.5f, rx * dCtrl, ry, 0f, ry);
            out.cubicTo(-rx * dCtrl, ry, -midX + rx * dCtrl * 0.5f, midY + ry * dCtrl * 0.5f, -midX, midY);
            out.cubicTo(-midX - rx * dCtrl * 0.5f, midY - ry * dCtrl * 0.5f, -rx, ry * dCtrl, -rx, 0f);
            out.cubicTo(-rx, -ry * dCtrl, -midX - rx * dCtrl * 0.5f, -midY + ry * dCtrl * 0.5f, -midX, -midY);
            out.cubicTo(-midX + rx * dCtrl * 0.5f, -midY - ry * dCtrl * 0.5f, -rx * dCtrl, -ry, 0f, -ry);
        }
        out.close();
    }

    private static float lerp(float a, float b, float f) {
        return a + (b - a) * f;
    }

    /**
     * Неаллоцирующий пробный Canvas: фиксирует факт видимой векторной/растровой отрисовки
     * оригинального View без создания промежуточного Bitmap и чтения пикселей.
     */
    private static final class ProbeCanvas extends Canvas {
        private int width;
        private int height;
        private boolean emitted;

        void prepare(int w, int h) {
            this.width = w;
            this.height = h;
            this.emitted = false;
        }

        boolean didEmitVisiblePrimitive() {
            return emitted;
        }

        private void markIfVisible(Paint paint) {
            if (!emitted && (paint == null || paint.getAlpha() > 0)) {
                emitted = true;
            }
        }

        private void markColor(int color) {
            if (!emitted && (color >>> 24) > 0) {
                emitted = true;
            }
        }

        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public void drawColor(int color) { markColor(color); }
        @Override public void drawColor(int color, android.graphics.PorterDuff.Mode mode) { markColor(color); }
        @Override public void drawPaint(Paint paint) { markIfVisible(paint); }
        @Override public void drawCircle(float cx, float cy, float radius, Paint paint) {
            if (radius > 0f) markIfVisible(paint);
        }
        @Override public void drawOval(float l, float t, float r, float b, Paint paint) {
            if (r > l && b > t) markIfVisible(paint);
        }
        @Override public void drawOval(RectF oval, Paint paint) {
            if (oval != null && !oval.isEmpty()) markIfVisible(paint);
        }
        @Override public void drawArc(float l, float t, float r, float b, float s, float sw, boolean uc, Paint paint) {
            if (r > l && b > t && Math.abs(sw) > 0f) markIfVisible(paint);
        }
        @Override public void drawArc(RectF oval, float s, float sw, boolean uc, Paint paint) {
            if (oval != null && !oval.isEmpty() && Math.abs(sw) > 0f) markIfVisible(paint);
        }
        @Override public void drawRect(float l, float t, float r, float b, Paint paint) {
            if (r > l && b > t) markIfVisible(paint);
        }
        @Override public void drawRect(RectF rect, Paint paint) {
            if (rect != null && !rect.isEmpty()) markIfVisible(paint);
        }
        @Override public void drawRect(android.graphics.Rect r, Paint paint) {
            if (r != null && !r.isEmpty()) markIfVisible(paint);
        }
        @Override public void drawRoundRect(float l, float t, float r, float b, float rx, float ry, Paint paint) {
            if (r > l && b > t) markIfVisible(paint);
        }
        @Override public void drawRoundRect(RectF rect, float rx, float ry, Paint paint) {
            if (rect != null && !rect.isEmpty()) markIfVisible(paint);
        }
        @Override public void drawPath(Path path, Paint paint) {
            if (path != null && !path.isEmpty()) markIfVisible(paint);
        }
        @Override public void drawLine(float sx, float sy, float ex, float ey, Paint paint) { markIfVisible(paint); }
        @Override public void drawLines(float[] pts, int offset, int count, Paint paint) {
            if (pts != null && count > 0) markIfVisible(paint);
        }
        @Override public void drawPoint(float x, float y, Paint paint) { markIfVisible(paint); }
        @Override public void drawPoints(float[] pts, int offset, int count, Paint paint) {
            if (pts != null && count > 0) markIfVisible(paint);
        }
        @Override public void drawBitmap(Bitmap bitmap, float left, float top, Paint paint) {
            if (bitmap != null && !bitmap.isRecycled()) markIfVisible(paint);
        }
        @Override public void drawBitmap(Bitmap bitmap, android.graphics.Rect src, RectF dst, Paint paint) {
            if (bitmap != null && !bitmap.isRecycled()) markIfVisible(paint);
        }
        @Override public void drawBitmap(Bitmap bitmap, android.graphics.Rect src, android.graphics.Rect dst, Paint paint) {
            if (bitmap != null && !bitmap.isRecycled()) markIfVisible(paint);
        }
        @Override public void drawBitmap(Bitmap bitmap, Matrix matrix, Paint paint) {
            if (bitmap != null && !bitmap.isRecycled()) markIfVisible(paint);
        }
    }

    static final class MorphingSpinnerView extends View {
        private int accentColor;
        private boolean animating = true;

        MorphingSpinnerView(Context context, int accentColor) {
            super(context);
            this.accentColor = accentColor;
        }

        void setAccentColor(int color) {
            this.accentColor = color;
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            animating = true;
            postInvalidateOnAnimation();
        }

        @Override
        protected void onDetachedFromWindow() {
            animating = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float radius = Math.min(getWidth(), getHeight()) * 0.42f;
            drawExpressiveSpinner(canvas, getWidth() * 0.5f, getHeight() * 0.5f, radius, accentColor);
            if (animating) {
                postInvalidateOnAnimation();
            }
        }
    }
}
