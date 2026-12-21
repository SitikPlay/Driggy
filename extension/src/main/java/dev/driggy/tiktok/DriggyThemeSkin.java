/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея определения тёмной/светлой полярности экрана настроек TikTok вдохновлена проектом MargyT
 * (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Определение по Drawable/системной конфигурации и векторная эмблема написаны для Driggy отдельно.
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

/**
 * Определяет активную светлую или тёмную тему интерфейса с опорой на системную тему
 * и фон окна TikTok, а также предоставляет согласованные токены поверхности.
 */
final class DriggyThemeSkin {

    final int page;
    final int card;
    final int stroke;
    final int text;
    final int mutedText;
    final int marginPx;
    final int radiusPx;
    final boolean dark;

    private DriggyThemeSkin(int page, int card, boolean dark, int marginPx, int radiusPx) {
        this.page = page;
        this.dark = dark;
        this.card = normalizeSurfaceCard(card, dark);
        this.text = dark ? 0xFFF2F3F5 : 0xFF161823;
        this.mutedText = dark ? 0xFF8E9099 : 0xFF6B6D76;
        this.stroke = dark ? 0xFF2B2C32 : 0xFFE5E6EB;
        this.marginPx = marginPx;
        this.radiusPx = radiusPx;
    }

    private static int normalizeSurfaceCard(int candidate, boolean dark) {
        int solid = 0xFF000000 | candidate;
        float lum = luminance(solid);
        if (!dark && lum < 0.78f) return 0xFFFFFFFF;
        if (dark && lum > 0.34f) return 0xFF1E1E1E;
        return solid;
    }

    static boolean isSystemDark(Context context) {
        if (context == null) return false;
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    static DriggyThemeSkin fallback(Context context) {
        return forPolarity(context, isSystemDark(context));
    }

    static DriggyThemeSkin forPolarity(Context context, boolean dark) {
        float d = context != null ? context.getResources().getDisplayMetrics().density : 3f;
        int pageColor = dark ? 0xFF000000 : 0xFFF5F5F5;
        int cardColor = dark ? 0xFF1E1E1E : 0xFFFFFFFF;
        return new DriggyThemeSkin(pageColor, cardColor, dark, Math.round(16 * d), Math.round(12 * d));
    }

    static DriggyThemeSkin remembered(Context context) {
        if (context == null) return forPolarity(null, false);
        try {
            SharedPreferences sp = DriggyConfig.prefs();
            boolean systemDark = isSystemDark(context);
            if (sp != null && sp.contains("skin_dark")) {
                boolean detectedDark = sp.getBoolean("skin_dark", systemDark);
                float d = context.getResources().getDisplayMetrics().density;
                int p = sp.getInt("skin_page", detectedDark ? 0xFF000000 : 0xFFF5F5F5);
                int c = sp.getInt("skin_card", detectedDark ? 0xFF1E1E1E : 0xFFFFFFFF);
                return new DriggyThemeSkin(
                        p, c, detectedDark,
                        sp.getInt("skin_margin", Math.round(16 * d)),
                        sp.getInt("skin_radius", Math.round(12 * d))
                );
            }
        } catch (Throwable ignored) {
        }
        return fallback(context);
    }

    static DriggyThemeSkin sampleAndSave(Context context, View settingsRoot) {
        if (context == null) return forPolarity(null, false);
        try {
            Integer detectedBg = inspectOpaqueBackground(settingsRoot, 0);
            boolean dark = detectedBg != null ? (luminance(detectedBg) < 0.5f) : isSystemDark(context);
            float d = context.getResources().getDisplayMetrics().density;
            int pageColor = detectedBg != null
                    ? (0xFF000000 | detectedBg)
                    : (dark ? 0xFF000000 : 0xFFF5F5F5);
            int cardColor = dark ? 0xFF1E1E1E : 0xFFFFFFFF;
            int textColor = dark ? 0xFFF2F3F5 : 0xFF161823;
            int margin = Math.round(16 * d);
            int radius = Math.round(12 * d);

            DriggyConfig.saveSkin(pageColor, cardColor, textColor, margin, radius);
            SharedPreferences sp = DriggyConfig.prefs();
            if (sp != null) {
                sp.edit().putBoolean("skin_dark", dark).apply();
            }
            return new DriggyThemeSkin(pageColor, cardColor, dark, margin, radius);
        } catch (Throwable ignored) {
            return fallback(context);
        }
    }

    private static Integer inspectOpaqueBackground(View view, int depth) {
        if (view == null || depth > 5) return null;
        Drawable bg = view.getBackground();
        if (bg instanceof ColorDrawable) {
            int col = ((ColorDrawable) bg).getColor();
            if (Color.alpha(col) >= 220) {
                return col;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                Integer childBg = inspectOpaqueBackground(vg.getChildAt(i), depth + 1);
                if (childBg != null) return childBg;
            }
        }
        return null;
    }

    static float luminance(int color) {
        return (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f;
    }

    static View createEmblemView(Context context, final int dotColor) {
        return new View(context) {
            @Override
            protected void onDraw(Canvas canvas) {
                float s = Math.min(getWidth(), getHeight());
                if (s <= 0f) return;
                drawEmblem(canvas, (getWidth() - s) * 0.5f, (getHeight() - s) * 0.5f, s, dotColor, 255);
            }
        };
    }

    static void drawEmblem(Canvas canvas, float left, float top, float s, int dotColor, int alpha) {
        if (canvas == null || s <= 0f) return;
        int clampedAlpha = Math.max(0, Math.min(255, alpha));
        canvas.save();
        canvas.translate(left, top);

        RectF bounds = new RectF(0f, 0f, s, s);
        float rx = s * 0.242f;
        Path clip = new Path();
        clip.addRoundRect(bounds, rx, rx, Path.Direction.CW);
        canvas.clipPath(clip);

        // Изумрудный фон и нижняя глубокая дуга из базовой иконки Driggy
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF268158);
        p.setAlpha(clampedAlpha);
        canvas.drawRect(bounds, p);

        p.setColor(0xFF13573A);
        p.setAlpha(clampedAlpha);
        canvas.drawCircle(s * 0.14f, s * 1.14f, s * 0.50f, p);

        p.setColor(0xFFAAEEC8);
        p.setAlpha(Math.round(clampedAlpha * 0.48f));
        canvas.drawCircle(s * 0.845f, s * 0.355f, s * 0.032f, p);
        canvas.drawCircle(s * 0.185f, s * 0.775f, s * 0.024f, p);

        // 10-лепестковый волнистый бейдж Material 3 Expressive
        float cx = s * 0.50f;
        float cy = s * 0.50f;
        float avgR = s * 0.325f;
        float amp = s * 0.026f;
        Path cookie = new Path();
        for (int i = 0; i <= 90; i++) {
            double theta = (2.0 * Math.PI * i) / 90.0;
            double r = avgR + amp * Math.cos(10.0 * theta);
            float x = (float) (cx + r * Math.cos(theta));
            float y = (float) (cy + r * Math.sin(theta));
            if (i == 0) cookie.moveTo(x, y);
            else cookie.lineTo(x, y);
        }
        cookie.close();

        canvas.save();
        canvas.translate(0f, s * 0.022f);
        p.setColor(0xFF0A3520);
        p.setAlpha(Math.round(clampedAlpha * 0.18f));
        canvas.drawPath(cookie, p);
        canvas.restore();

        p.setColor(0xFFEAFBF0);
        p.setAlpha(clampedAlpha);
        canvas.drawPath(cookie, p);

        // Тёмно-изумрудная литера D с мягким круглым вырезом
        float h = s * 0.405f;
        float dTop = cy - h * 0.50f;
        float dBot = cy + h * 0.50f;
        float dLeft = cx - s * 0.195f;
        float arcCx = cx + s * 0.015f;
        float rOuter = h * 0.50f;
        float cr = s * 0.038f;

        Path letter = new Path();
        letter.setFillType(Path.FillType.EVEN_ODD);
        letter.moveTo(dLeft + cr, dTop);
        letter.lineTo(arcCx, dTop);
        letter.arcTo(new RectF(arcCx - rOuter, dTop, arcCx + rOuter, dBot), -90f, 180f, false);
        letter.lineTo(dLeft + cr, dBot);
        letter.quadTo(dLeft, dBot, dLeft, dBot - cr);
        letter.quadTo(dLeft - s * 0.012f, cy, dLeft, dTop + cr);
        letter.quadTo(dLeft, dTop, dLeft + cr, dTop);
        letter.close();

        letter.addCircle(cx + s * 0.016f, cy, s * 0.104f, Path.Direction.CCW);

        p.setColor(0xFF0E4B31);
        p.setAlpha(clampedAlpha);
        canvas.drawPath(letter, p);

        canvas.restore();
    }
}
