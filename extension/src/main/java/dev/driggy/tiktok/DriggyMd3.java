/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Дизайн-система Material You / Material 3 принадлежит Google LLC.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Компоненты Material 3 Expressive / Material You:
 * динамическая тональная палитра, выразительные геометрические фигуры (Scallop, Clover,
 * Gem, SoftHex, Squircle), группируемые карточки и анимированный M3 Switch с галочкой.
 */
final class DriggyMd3 {

    private DriggyMd3() {}

    private static final String TAG_UI = "DriggyUI";
    private static final int SNACKBAR_TAG_KEY = 0x4452534E; // "DRSN"
    private static WeakReference<Dialog> activeDialogRef = new WeakReference<>(null);

    static final class Palette {
        final boolean dark;
        final boolean expressive;
        final int seedAccent;
        final int primary;
        final int onPrimary;
        final int primaryContainer;
        final int onPrimaryContainer;
        final int secondaryContainer;
        final int onSecondaryContainer;
        final int tertiaryContainer;
        final int surface;
        final int surfaceContainerLow;
        final int surfaceContainer;
        final int surfaceContainerHigh;
        final int onSurface;
        final int onSurfaceVariant;
        final int outline;
        final int outlineVariant;
        final int inverseSurface;
        final int inverseOnSurface;
        final int inversePrimary;

        private Palette(
                boolean dark,
                boolean expressive,
                int seedAccent,
                int primary,
                int onPrimary,
                int primaryContainer,
                int onPrimaryContainer,
                int secondaryContainer,
                int onSecondaryContainer,
                int tertiaryContainer,
                int surface,
                int surfaceContainerLow,
                int surfaceContainer,
                int surfaceContainerHigh,
                int onSurface,
                int onSurfaceVariant,
                int outline,
                int outlineVariant,
                int inverseSurface,
                int inverseOnSurface,
                int inversePrimary
        ) {
            this.dark = dark;
            this.expressive = expressive;
            this.seedAccent = seedAccent;
            this.primary = primary;
            this.onPrimary = onPrimary;
            this.primaryContainer = primaryContainer;
            this.onPrimaryContainer = onPrimaryContainer;
            this.secondaryContainer = secondaryContainer;
            this.onSecondaryContainer = onSecondaryContainer;
            this.tertiaryContainer = tertiaryContainer;
            this.surface = surface;
            this.surfaceContainerLow = surfaceContainerLow;
            this.surfaceContainer = surfaceContainer;
            this.surfaceContainerHigh = surfaceContainerHigh;
            this.onSurface = onSurface;
            this.onSurfaceVariant = onSurfaceVariant;
            this.outline = outline;
            this.outlineVariant = outlineVariant;
            this.inverseSurface = inverseSurface;
            this.inverseOnSurface = inverseOnSurface;
            this.inversePrimary = inversePrimary;
        }

        static Palette build(Context context, boolean dark, int accent) {
            boolean expressive = DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU;
            boolean amoled = DriggyConfig.amoledDark();
            return buildForMode(context, dark, accent, expressive, amoled);
        }

        static Palette buildForMode(Context context, boolean dark, int accent, boolean expressive, boolean amoledSetting) {
            int cleanSeed = 0xFF000000 | accent;
            float[] hsl = new float[3];
            rgbToHsl(cleanSeed, hsl);
            float h = hsl[0];
            float s = Math.max(0.28f, hsl[1]);

            int wallNeutral = 0;
            int wallNeutralHigh = 0;
            int wallPrimary = 0;
            int wallPrimaryContainer = 0;
            int wallSecondaryContainer = 0;
            if (expressive && Build.VERSION.SDK_INT >= 31 && context != null &&
                    DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU &&
                    hsl[1] >= 0.16f) {
                wallNeutral = safeSysColor(context, dark
                        ? android.R.color.system_neutral1_900
                        : android.R.color.system_neutral1_50);
                wallNeutralHigh = safeSysColor(context, dark
                        ? android.R.color.system_neutral1_800
                        : android.R.color.system_neutral1_100);
                int sysAcc = safeSysColor(context, dark
                        ? android.R.color.system_accent1_200
                        : android.R.color.system_accent1_600);
                if (sysAcc != 0) {
                    float[] sysHsl = new float[3];
                    rgbToHsl(0xFF000000 | sysAcc, sysHsl);
                    if (sysHsl[1] >= 0.14f) {
                        wallPrimary = sysAcc;
                        wallPrimaryContainer = safeSysColor(context, dark
                                ? android.R.color.system_accent1_700
                                : android.R.color.system_accent1_100);
                        wallSecondaryContainer = safeSysColor(context, dark
                                ? android.R.color.system_accent2_700
                                : android.R.color.system_accent2_100);
                    }
                }
            }

            int primary = wallPrimary != 0
                    ? (0xFF000000 | wallPrimary)
                    : (dark ? hslToRgb(h, Math.min(0.86f, s), Math.max(0.66f, Math.min(0.78f, hsl[2] + 0.16f)))
                            : hslToRgb(h, Math.min(0.90f, s), Math.max(0.36f, Math.min(0.46f, hsl[2]))));

            if (wallPrimary == 0) {
                float lum = DriggyThemeSkin.luminance(cleanSeed);
                if (!dark && lum < 0.56f && lum > 0.14f) primary = cleanSeed;
                if (dark && lum > 0.36f && lum < 0.85f) primary = cleanSeed;
            }

            int onPrimary = pickReadableForeground(primary, 0xFF0D1411, 0xFFFFFFFF);
            if (contrastRatio(onPrimary, primary) < 4.5f) {
                primary = ensurePrimaryContrast(primary, onPrimary, dark);
            }

            int primaryContainer = wallPrimaryContainer != 0
                    ? (0xFF000000 | wallPrimaryContainer)
                    : (dark
                            ? hslToRgb(h, s * 0.48f, 0.24f)
                            : hslToRgb(h, Math.min(0.74f, s * 0.78f), 0.90f));
            int rawOnPrimaryContainer = dark
                    ? hslToRgb(h, Math.min(0.82f, s), 0.92f)
                    : hslToRgb(h, Math.min(0.85f, s), 0.15f);
            int onPrimaryContainer = ensureForegroundContrast(rawOnPrimaryContainer, primaryContainer, 4.5f);

            float hSec = (h + 24f) % 360f;
            float hTert = (h + 64f) % 360f;
            int secondaryContainer = wallSecondaryContainer != 0
                    ? (0xFF000000 | wallSecondaryContainer)
                    : (dark
                            ? hslToRgb(hSec, s * 0.34f, 0.22f)
                            : hslToRgb(hSec, Math.min(0.48f, s * 0.52f), 0.91f));
            int onSecondaryContainer = ensureForegroundContrast(
                    dark ? hslToRgb(hSec, 0.55f, 0.90f) : hslToRgb(hSec, 0.62f, 0.16f),
                    secondaryContainer,
                    4.5f
            );
            int tertiaryContainer = dark
                    ? hslToRgb(hTert, s * 0.42f, 0.25f)
                    : hslToRgb(hTert, Math.min(0.60f, s * 0.65f), 0.88f);

            boolean amoled = dark && expressive && amoledSetting;
            int basePage = wallNeutral != 0
                    ? (0xFF000000 | wallNeutral)
                    : (dark ? 0xFF111412 : 0xFFF7FBF8);
            int baseHigh = wallNeutralHigh != 0
                    ? (0xFF000000 | wallNeutralHigh)
                    : (dark ? 0xFF252A27 : 0xFFEAEFEC);
            int surface = amoled
                    ? 0xFF000000
                    : (expressive ? blend(basePage, cleanSeed, dark ? 0.03f : 0.025f) : (dark ? 0xFF000000 : 0xFFF5F5F5));
            int surfaceContainerLow = amoled
                    ? 0xFF0B0E0C
                    : (expressive
                    ? (dark ? blend(0xFF171B19, cleanSeed, 0.035f) : blend(0xFFFFFFFF, cleanSeed, 0.01f))
                    : (dark ? 0xFF1E1E1E : 0xFFFFFFFF));
            int surfaceContainer = amoled
                    ? 0xFF131815
                    : (expressive
                    ? (dark ? blend(0xFF1E2320, cleanSeed, 0.045f) : blend(0xFFF0F4F1, cleanSeed, 0.035f))
                    : (dark ? 0xFF26262B : 0xFFF0F1F4));
            int surfaceContainerHigh = amoled
                    ? 0xFF1C211E
                    : (expressive
                    ? blend(baseHigh, cleanSeed, dark ? 0.06f : 0.05f)
                    : (dark ? 0xFF2E3036 : 0xFFE6E8EC));

            primary = ensureForegroundContrast(primary, surface, 4.5f);
            primary = ensureForegroundContrast(primary, surfaceContainerLow, 4.5f);
            primary = ensureForegroundContrast(primary, surfaceContainerHigh, 4.5f);
            onPrimary = pickReadableForeground(primary, 0xFF0D1411, 0xFFFFFFFF);
            if (contrastRatio(onPrimary, primary) < 4.5f) {
                primary = ensurePrimaryContrast(primary, onPrimary, dark);
            }

            if (!expressive) {
                secondaryContainer = dark ? 0xFF272B33 : 0xFFEAECEF;
                onSecondaryContainer = ensureForegroundContrast(
                        dark ? 0xFFE6E9EF : 0xFF161823, secondaryContainer, 4.5f);
                tertiaryContainer = dark ? 0xFF242830 : 0xFFE6E8EC;
            }

            int onSurface = ensureForegroundContrast(dark ? 0xFFE6E8EC : 0xFF191C1E, surfaceContainerLow, 7.0f);
            int onSurfaceVariant = ensureForegroundContrast(dark ? 0xFFB8C0C7 : 0xFF454B52, surfaceContainerLow, 4.5f);
            onSurfaceVariant = ensureForegroundContrast(onSurfaceVariant, surface, 4.5f);
            int outline = dark ? 0xFF8C939A : 0xFF72787F;
            int outlineVariant = amoled ? 0xFF252B27 : (dark ? 0xFF3A4046 : 0xFFCACFD6);

            int inverseSurface = dark ? 0xFFE3E6EA : 0xFF2E3135;
            int inverseOnSurface = ensureForegroundContrast(dark ? 0xFF191C1E : 0xFFF2F4F7, inverseSurface, 4.5f);
            int inversePrimary = ensureForegroundContrast(
                    dark ? hslToRgb(h, s, 0.42f) : hslToRgb(h, s, 0.78f),
                    inverseSurface,
                    3.2f
            );

            return new Palette(
                    dark, expressive, cleanSeed, primary, onPrimary,
                    primaryContainer, onPrimaryContainer,
                    secondaryContainer, onSecondaryContainer,
                    tertiaryContainer,
                    surface, surfaceContainerLow, surfaceContainer, surfaceContainerHigh,
                    onSurface, onSurfaceVariant, outline, outlineVariant,
                    inverseSurface, inverseOnSurface, inversePrimary
            );
        }

        private static int safeSysColor(Context context, int resId) {
            try {
                return context.getResources().getColor(resId, context.getTheme());
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    static float contrastRatio(int fg, int bg) {
        double l1 = relativeLuminance(0xFF000000 | fg);
        double l2 = relativeLuminance(0xFF000000 | bg);
        double hi = Math.max(l1, l2);
        double lo = Math.min(l1, l2);
        return (float) ((hi + 0.05) / (lo + 0.05));
    }

    private static double relativeLuminance(int color) {
        double r = linearChannel(Color.red(color) / 255.0);
        double g = linearChannel(Color.green(color) / 255.0);
        double b = linearChannel(Color.blue(color) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearChannel(double c) {
        return c <= 0.03928 ? (c / 12.92) : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int pickReadableForeground(int bg, int darkOption, int lightOption) {
        return contrastRatio(darkOption, bg) >= contrastRatio(lightOption, bg) ? darkOption : lightOption;
    }

    static int ensureForegroundContrast(int fg, int bg, float minRatio) {
        if (contrastRatio(fg, bg) >= minRatio) return fg;
        int best = pickReadableForeground(bg, 0xFF0E1113, 0xFFFDFEFF);
        for (int step = 1; step <= 12; step++) {
            int candidate = blend(fg, best, step / 12f);
            if (contrastRatio(candidate, bg) >= minRatio) return candidate;
        }
        return best;
    }

    private static int ensurePrimaryContrast(int primary, int onPrimary, boolean dark) {
        int anchor = dark ? 0xFFFFFFFF : 0xFF000000;
        for (int step = 1; step <= 10; step++) {
            int candidate = blend(primary, anchor, step * 0.06f);
            if (contrastRatio(onPrimary, candidate) >= 4.5f) return candidate;
        }
        return primary;
    }

    enum GlyphKind {
        NONE,
        CHECK,
        GLOBE,
        PALETTE,
        DOWNLOAD,
        SHIELD,
        PLAY,
        SPEED,
        MIC,
        IMAGE,
        EYE_OFF,
        LIVE,
        PHOTO,
        LINK,
        COPY,
        STAR,
        INFO,
        BACK,
        LOCK,
        UID,
        FEED,
        DISGUISE,
        HEART_OFF,
        MUTE,
        TIMER,
        CLIP_SHORT,
        REPOST,
        KEY,
        REFRESH,
        OPEN_IN_NEW,
        CODE,
        SMILE,
        CHAPTERS,
        FLAME,
        SEARCH,
        DELETE,
        PRIVACY,
        SLIDERS
    }

    /**
     * Строит выразительную геометрическую фигуру M3 Expressive в виде замкнутого Path.
     */
    /**
     * Аутентичный переключатель Material 3 (52x32dp, контур при OFF, 24dp thumb с галочкой при ON).
     */
    static final class M3SwitchView extends View {
        interface OnCheckedChangeListener {
            void onCheckedChanged(M3SwitchView view, boolean isChecked);
        }

        private boolean checked;
        private float progress; // 0f..1f
        private Palette palette;
        private OnCheckedChangeListener listener;
        private ValueAnimator animator;

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final Path checkPath = new Path();

        M3SwitchView(Context context, Palette palette, boolean initialChecked) {
            super(context);
            this.palette = palette;
            this.checked = initialChecked;
            this.progress = initialChecked ? 1f : 0f;
            setClickable(true);
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggle();
                }
            });
        }

        void setPalette(Palette palette) {
            this.palette = palette;
            invalidate();
        }

        boolean isChecked() {
            return checked;
        }

        void toggle() {
            setChecked(!checked, true);
        }

        void setChecked(boolean value, boolean animate) {
            if (this.checked == value) return;
            this.checked = value;
            if (listener != null) {
                listener.onCheckedChanged(this, value);
            }
            if (this.checked != value) return;
            float target = value ? 1f : 0f;
            if (!animate) {
                if (animator != null) animator.cancel();
                progress = target;
                invalidate();
                return;
            }
            if (animator != null) animator.cancel();
            animator = ValueAnimator.ofFloat(progress, target);
            animator.setDuration(190L);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    progress = ((Float) animation.getAnimatedValue()).floatValue();
                    invalidate();
                }
            });
            animator.start();
        }

        void setOnCheckedChangeListener(OnCheckedChangeListener l) {
            this.listener = l;
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(checked);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            float d = getResources().getDisplayMetrics().density;
            int w = Math.round(52 * d);
            int h = Math.round(32 * d);
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float h = getHeight();
            float strokeW = 1.8f * d;
            float inset = strokeW / 2f;
            trackRect.set(inset, inset, w - inset, h - inset);
            float corner = (h - strokeW) / 2f;

            int trackColor = blend(palette.surfaceContainerHigh, palette.primary, progress);
            trackPaint.setStyle(Paint.Style.FILL);
            trackPaint.setColor(trackColor);
            canvas.drawRoundRect(trackRect, corner, corner, trackPaint);

            if (progress < 0.99f) {
                int outColor = applyAlpha(palette.outline, 1f - progress);
                outlinePaint.setStyle(Paint.Style.STROKE);
                outlinePaint.setStrokeWidth(strokeW);
                outlinePaint.setColor(outColor);
                canvas.drawRoundRect(trackRect, corner, corner, outlinePaint);
            }

            float radiusOff = 8f * d;
            float radiusOn = 12f * d;
            float thumbRadius = radiusOff + (radiusOn - radiusOff) * progress;

            float cxOff = h / 2f;
            float cxOn = w - h / 2f;
            float thumbCx = cxOff + (cxOn - cxOff) * progress;
            float thumbCy = h / 2f;

            int thumbColor = blend(palette.outline, palette.onPrimary, progress);
            thumbPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(thumbColor);
            canvas.drawCircle(thumbCx, thumbCy, thumbRadius, thumbPaint);

            if (progress > 0.35f) {
                float checkAlpha = Math.min(1f, (progress - 0.35f) / 0.65f);
                checkPaint.setStyle(Paint.Style.STROKE);
                checkPaint.setStrokeWidth(2.1f * d);
                checkPaint.setStrokeCap(Paint.Cap.ROUND);
                checkPaint.setStrokeJoin(Paint.Join.ROUND);
                checkPaint.setColor(applyAlpha(palette.primary, checkAlpha));

                float s = thumbRadius * 0.56f;
                checkPath.reset();
                checkPath.moveTo(thumbCx - s * 0.75f, thumbCy + s * 0.05f);
                checkPath.lineTo(thumbCx - s * 0.15f, thumbCy + s * 0.65f);
                checkPath.lineTo(thumbCx + s * 0.85f, thumbCy - s * 0.55f);
                canvas.drawPath(checkPath, checkPaint);
            }
        }
    }

    /**
     * Выразительные скругления группируемых карточек M3 Expressive
     * (22dp внешние края группы, 6dp внутренние стыки).
     */
    static GradientDrawable groupedCardDrawable(
            int index,
            int count,
            int fillColor,
            int strokeColor,
            float density
    ) {
        return groupedCardDrawable(index, count, fillColor, strokeColor, density, 22f, 6f);
    }

    static GradientDrawable groupedCardDrawable(
            int index,
            int count,
            int fillColor,
            int strokeColor,
            float density,
            float outerDp,
            float innerDp
    ) {
        float outer = outerDp * density;
        float inner = innerDp * density;
        float topR = (index == 0) ? outer : inner;
        float botR = (index == count - 1) ? outer : inner;

        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadii(new float[]{
                topR, topR, topR, topR,
                botR, botR, botR, botR
        });
        if ((strokeColor >>> 24) != 0) {
            gd.setStroke(Math.max(1, Math.round(1f * density)), strokeColor);
        }
        return gd;
    }

    static void drawGlyph(Canvas c, GlyphKind kind, float cx, float cy, float r, int color, Paint p) {
        p.reset();
        p.setAntiAlias(true);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(Math.max(2f, r * 0.22f));

        switch (kind) {
            case CHECK: {
                Path path = new Path();
                path.moveTo(cx - r * 0.65f, cy + r * 0.05f);
                path.lineTo(cx - r * 0.12f, cy + r * 0.58f);
                path.lineTo(cx + r * 0.72f, cy - r * 0.52f);
                c.drawPath(path, p);
                break;
            }
            case BACK: {
                c.drawLine(cx + r * 0.65f, cy, cx - r * 0.55f, cy, p);
                Path arrow = new Path();
                arrow.moveTo(cx - r * 0.05f, cy - r * 0.55f);
                arrow.lineTo(cx - r * 0.60f, cy);
                arrow.lineTo(cx - r * 0.05f, cy + r * 0.55f);
                c.drawPath(arrow, p);
                break;
            }
            case GLOBE: {
                c.drawCircle(cx, cy, r * 0.80f, p);
                c.drawLine(cx - r * 0.80f, cy, cx + r * 0.80f, cy, p);
                RectF oval = new RectF(cx - r * 0.36f, cy - r * 0.80f, cx + r * 0.36f, cy + r * 0.80f);
                c.drawOval(oval, p);
                break;
            }
            case PALETTE: {
                // Кисть / палитра Material: аккуратная сетка тем 2x2 из мягких скруглённых плиток
                float gap = r * 0.14f;
                float cell = r * 0.64f;
                float corner = r * 0.22f;
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(new RectF(cx - gap - cell, cy - gap - cell, cx - gap, cy - gap), corner, corner, p);
                c.drawRoundRect(new RectF(cx + gap, cy - gap - cell, cx + gap + cell, cy - gap), corner, corner, p);
                c.drawRoundRect(new RectF(cx - gap - cell, cy + gap, cx - gap, cy + gap + cell), corner, corner, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx + gap + cell * 0.5f, cy + gap + cell * 0.5f, cell * 0.45f, p);
                break;
            }
            case DOWNLOAD: {
                c.drawLine(cx, cy - r * 0.72f, cx, cy + r * 0.28f, p);
                Path head = new Path();
                head.moveTo(cx - r * 0.38f, cy - r * 0.08f);
                head.lineTo(cx, cy + r * 0.32f);
                head.lineTo(cx + r * 0.38f, cy - r * 0.08f);
                c.drawPath(head, p);
                Path tray = new Path();
                tray.moveTo(cx - r * 0.72f, cy + r * 0.42f);
                tray.lineTo(cx - r * 0.72f, cy + r * 0.68f);
                tray.lineTo(cx + r * 0.72f, cy + r * 0.68f);
                tray.lineTo(cx + r * 0.72f, cy + r * 0.42f);
                c.drawPath(tray, p);
                break;
            }
            case SHIELD:
            case STAR: {
                // Симметричная иконка значка / щита с галочкой
                Path badge = new Path();
                badge.moveTo(cx, cy - r * 0.84f);
                badge.lineTo(cx + r * 0.68f, cy - r * 0.54f);
                badge.lineTo(cx + r * 0.62f, cy + r * 0.14f);
                badge.cubicTo(cx + r * 0.52f, cy + r * 0.56f, cx + r * 0.20f, cy + r * 0.76f, cx, cy + r * 0.86f);
                badge.cubicTo(cx - r * 0.20f, cy + r * 0.76f, cx - r * 0.52f, cy + r * 0.56f, cx - r * 0.62f, cy + r * 0.14f);
                badge.lineTo(cx - r * 0.68f, cy - r * 0.54f);
                badge.close();
                c.drawPath(badge, p);
                Path chk = new Path();
                chk.moveTo(cx - r * 0.28f, cy + r * 0.02f);
                chk.lineTo(cx - r * 0.06f, cy + r * 0.24f);
                chk.lineTo(cx + r * 0.32f, cy - r * 0.18f);
                c.drawPath(chk, p);
                break;
            }
            case PLAY: {
                // Аккуратная рамка видео с символом Play внутри
                c.drawRoundRect(new RectF(cx - r * 0.80f, cy - r * 0.66f, cx + r * 0.80f, cy + r * 0.66f),
                        r * 0.28f, r * 0.28f, p);
                p.setStyle(Paint.Style.FILL);
                Path tri = new Path();
                tri.moveTo(cx - r * 0.20f, cy - r * 0.34f);
                tri.lineTo(cx + r * 0.38f, cy);
                tri.lineTo(cx - r * 0.20f, cy + r * 0.34f);
                tri.close();
                c.drawPath(tri, p);
                break;
            }
            case SPEED: {
                // Символ ускорения » (двойная стрелка)
                Path s1 = new Path();
                s1.moveTo(cx - r * 0.60f, cy - r * 0.48f);
                s1.lineTo(cx - r * 0.06f, cy);
                s1.lineTo(cx - r * 0.60f, cy + r * 0.48f);
                c.drawPath(s1, p);
                Path s2 = new Path();
                s2.moveTo(cx + r * 0.04f, cy - r * 0.48f);
                s2.lineTo(cx + r * 0.58f, cy);
                s2.lineTo(cx + r * 0.04f, cy + r * 0.48f);
                c.drawPath(s2, p);
                break;
            }
            case MIC: {
                RectF cap = new RectF(cx - r * 0.28f, cy - r * 0.76f, cx + r * 0.28f, cy + r * 0.10f);
                c.drawRoundRect(cap, r * 0.28f, r * 0.28f, p);
                RectF cup = new RectF(cx - r * 0.56f, cy - r * 0.30f, cx + r * 0.56f, cy + r * 0.42f);
                c.drawArc(cup, 0f, 180f, false, p);
                c.drawLine(cx, cy + r * 0.42f, cx, cy + r * 0.78f, p);
                break;
            }
            case IMAGE:
            case PHOTO: {
                RectF box = new RectF(cx - r * 0.74f, cy - r * 0.62f, cx + r * 0.74f, cy + r * 0.62f);
                c.drawRoundRect(box, r * 0.22f, r * 0.22f, p);
                Path hill = new Path();
                hill.moveTo(cx - r * 0.58f, cy + r * 0.40f);
                hill.lineTo(cx - r * 0.14f, cy - r * 0.04f);
                hill.lineTo(cx + r * 0.16f, cy + r * 0.24f);
                hill.lineTo(cx + r * 0.40f, cy + r * 0.02f);
                hill.lineTo(cx + r * 0.60f, cy + r * 0.40f);
                c.drawPath(hill, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx + r * 0.34f, cy - r * 0.26f, r * 0.12f, p);
                break;
            }
            case FEED: {
                // Карточка ленты со слайдами (без «знака запрета»)
                c.drawRoundRect(new RectF(cx - r * 0.56f, cy - r * 0.76f, cx + r * 0.56f, cy + r * 0.76f),
                        r * 0.24f, r * 0.24f, p);
                c.drawLine(cx - r * 0.82f, cy - r * 0.36f, cx - r * 0.82f, cy + r * 0.36f, p);
                c.drawLine(cx + r * 0.82f, cy - r * 0.36f, cx + r * 0.82f, cy + r * 0.36f, p);
                break;
            }
            case EYE_OFF: {
                // Миндалевидный глаз + аккуратный штрих
                Path eye = new Path();
                eye.moveTo(cx - r * 0.84f, cy);
                eye.quadTo(cx, cy - r * 0.64f, cx + r * 0.84f, cy);
                eye.quadTo(cx, cy + r * 0.64f, cx - r * 0.84f, cy);
                c.drawPath(eye, p);
                c.drawCircle(cx, cy, r * 0.22f, p);
                c.drawLine(cx - r * 0.58f, cy + r * 0.58f, cx + r * 0.58f, cy - r * 0.58f, p);
                break;
            }
            case LIVE: {
                // Эфирные дуги LIVE
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, r * 0.16f, p);
                p.setStyle(Paint.Style.STROKE);
                c.drawArc(new RectF(cx - r * 0.46f, cy - r * 0.46f, cx + r * 0.46f, cy + r * 0.46f), -42f, 84f, false, p);
                c.drawArc(new RectF(cx - r * 0.46f, cy - r * 0.46f, cx + r * 0.46f, cy + r * 0.46f), 138f, 84f, false, p);
                c.drawArc(new RectF(cx - r * 0.80f, cy - r * 0.80f, cx + r * 0.80f, cy + r * 0.80f), -46f, 92f, false, p);
                c.drawArc(new RectF(cx - r * 0.80f, cy - r * 0.80f, cx + r * 0.80f, cy + r * 0.80f), 134f, 92f, false, p);
                break;
            }
            case LOCK: {
                // Замок приватности
                c.drawRoundRect(new RectF(cx - r * 0.58f, cy - r * 0.08f, cx + r * 0.58f, cy + r * 0.74f),
                        r * 0.20f, r * 0.20f, p);
                c.drawArc(new RectF(cx - r * 0.36f, cy - r * 0.76f, cx + r * 0.36f, cy - r * 0.02f),
                        180f, 180f, false, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + r * 0.33f, r * 0.14f, p);
                break;
            }
            case UID: {
                // Профиль / ID бейдж
                c.drawCircle(cx, cy - r * 0.34f, r * 0.28f, p);
                Path shoulders = new Path();
                shoulders.moveTo(cx - r * 0.62f, cy + r * 0.68f);
                shoulders.cubicTo(cx - r * 0.62f, cy + r * 0.24f, cx + r * 0.62f, cy + r * 0.24f, cx + r * 0.62f, cy + r * 0.68f);
                c.drawPath(shoulders, p);
                break;
            }
            case LINK: {
                // Диагональная цепь 45° (не похожа на горизонтальный пластырь)
                c.save();
                c.rotate(-45f, cx, cy);
                c.drawRoundRect(new RectF(cx - r * 0.84f, cy - r * 0.26f, cx + r * 0.04f, cy + r * 0.26f), r * 0.26f, r * 0.26f, p);
                c.drawRoundRect(new RectF(cx - r * 0.04f, cy - r * 0.26f, cx + r * 0.84f, cy + r * 0.26f), r * 0.26f, r * 0.26f, p);
                c.restore();
                break;
            }
            case COPY: {
                RectF back = new RectF(cx - r * 0.60f, cy - r * 0.66f, cx + r * 0.22f, cy + r * 0.24f);
                RectF front = new RectF(cx - r * 0.22f, cy - r * 0.24f, cx + r * 0.60f, cy + r * 0.66f);
                c.drawRoundRect(back, r * 0.16f, r * 0.16f, p);
                c.drawRoundRect(front, r * 0.16f, r * 0.16f, p);
                break;
            }
            case INFO: {
                c.drawCircle(cx, cy, r * 0.80f, p);
                c.drawLine(cx, cy - r * 0.06f, cx, cy + r * 0.42f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy - r * 0.40f, Math.max(2f, r * 0.12f), p);
                break;
            }
            case DISGUISE: {
                // Маска / подмена ярлыка: маска с прорезями глаз
                Path mask = new Path();
                mask.moveTo(cx - r * 0.80f, cy - r * 0.24f);
                mask.quadTo(cx, cy - r * 0.54f, cx + r * 0.80f, cy - r * 0.24f);
                mask.cubicTo(cx + r * 0.82f, cy + r * 0.28f, cx + r * 0.44f, cy + r * 0.56f, cx, cy + r * 0.36f);
                mask.cubicTo(cx - r * 0.44f, cy + r * 0.56f, cx - r * 0.82f, cy + r * 0.28f, cx - r * 0.80f, cy - r * 0.24f);
                mask.close();
                c.drawPath(mask, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - r * 0.30f, cy - r * 0.02f, Math.max(2f, r * 0.11f), p);
                c.drawCircle(cx + r * 0.30f, cy - r * 0.02f, Math.max(2f, r * 0.11f), p);
                break;
            }
            case HEART_OFF: {
                Path heart = new Path();
                heart.moveTo(cx, cy + r * 0.64f);
                heart.cubicTo(cx - r * 0.90f, cy + r * 0.08f, cx - r * 0.78f, cy - r * 0.68f, cx, cy - r * 0.28f);
                heart.cubicTo(cx + r * 0.78f, cy - r * 0.68f, cx + r * 0.90f, cy + r * 0.08f, cx, cy + r * 0.64f);
                c.drawPath(heart, p);
                c.drawLine(cx - r * 0.62f, cy + r * 0.62f, cx + r * 0.62f, cy - r * 0.62f, p);
                break;
            }
            case MUTE: {
                Path spk = new Path();
                spk.moveTo(cx - r * 0.68f, cy - r * 0.24f);
                spk.lineTo(cx - r * 0.30f, cy - r * 0.24f);
                spk.lineTo(cx + r * 0.12f, cy - r * 0.60f);
                spk.lineTo(cx + r * 0.12f, cy + r * 0.60f);
                spk.lineTo(cx - r * 0.30f, cy + r * 0.24f);
                spk.lineTo(cx - r * 0.68f, cy + r * 0.24f);
                spk.close();
                c.drawPath(spk, p);
                c.drawLine(cx + r * 0.36f, cy - r * 0.22f, cx + r * 0.76f, cy + r * 0.22f, p);
                c.drawLine(cx + r * 0.76f, cy - r * 0.22f, cx + r * 0.36f, cy + r * 0.22f, p);
                break;
            }
            case TIMER: {
                c.drawCircle(cx, cy + r * 0.08f, r * 0.66f, p);
                c.drawLine(cx - r * 0.26f, cy - r * 0.78f, cx + r * 0.26f, cy - r * 0.78f, p);
                c.drawLine(cx, cy + r * 0.08f, cx, cy - r * 0.26f, p);
                c.drawLine(cx, cy + r * 0.08f, cx + r * 0.26f, cy + r * 0.22f, p);
                break;
            }
            case CLIP_SHORT: {
                // Короткий отрезок плёнки / времени с молнией
                c.drawRoundRect(new RectF(cx - r * 0.76f, cy - r * 0.56f, cx + r * 0.76f, cy + r * 0.56f),
                        r * 0.22f, r * 0.22f, p);
                c.drawLine(cx - r * 0.26f, cy - r * 0.56f, cx - r * 0.26f, cy + r * 0.56f, p);
                c.drawLine(cx + r * 0.26f, cy - r * 0.56f, cx + r * 0.26f, cy + r * 0.56f, p);
                break;
            }
            case REPOST: {
                Path topArr = new Path();
                topArr.moveTo(cx - r * 0.64f, cy - r * 0.24f);
                topArr.lineTo(cx + r * 0.58f, cy - r * 0.24f);
                topArr.lineTo(cx + r * 0.28f, cy - r * 0.54f);
                c.drawPath(topArr, p);
                Path botArr = new Path();
                botArr.moveTo(cx + r * 0.64f, cy + r * 0.24f);
                botArr.lineTo(cx - r * 0.58f, cy + r * 0.24f);
                botArr.lineTo(cx - r * 0.28f, cy + r * 0.54f);
                c.drawPath(botArr, p);
                break;
            }
            case KEY: {
                c.drawCircle(cx - r * 0.34f, cy, r * 0.36f, p);
                c.drawLine(cx + r * 0.02f, cy, cx + r * 0.80f, cy, p);
                c.drawLine(cx + r * 0.56f, cy, cx + r * 0.56f, cy + r * 0.36f, p);
                c.drawLine(cx + r * 0.80f, cy, cx + r * 0.80f, cy + r * 0.28f, p);
                break;
            }
            case REFRESH: {
                RectF arc = new RectF(cx - r * 0.66f, cy - r * 0.66f, cx + r * 0.66f, cy + r * 0.66f);
                c.drawArc(arc, -50f, 275f, false, p);
                Path arr = new Path();
                arr.moveTo(cx + r * 0.30f, cy - r * 0.72f);
                arr.lineTo(cx + r * 0.68f, cy - r * 0.42f);
                arr.lineTo(cx + r * 0.26f, cy - r * 0.24f);
                c.drawPath(arr, p);
                break;
            }
            case OPEN_IN_NEW: {
                c.drawRoundRect(new RectF(cx - r * 0.72f, cy - r * 0.48f, cx + r * 0.48f, cy + r * 0.72f),
                        r * 0.16f, r * 0.16f, p);
                c.drawLine(cx - r * 0.06f, cy + r * 0.06f, cx + r * 0.72f, cy - r * 0.72f, p);
                c.drawLine(cx + r * 0.26f, cy - r * 0.72f, cx + r * 0.72f, cy - r * 0.72f, p);
                c.drawLine(cx + r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy - r * 0.26f, p);
                break;
            }
            case CODE: {
                Path left = new Path();
                left.moveTo(cx - r * 0.26f, cy - r * 0.46f);
                left.lineTo(cx - r * 0.72f, cy);
                left.lineTo(cx - r * 0.26f, cy + r * 0.46f);
                c.drawPath(left, p);
                Path right = new Path();
                right.moveTo(cx + r * 0.26f, cy - r * 0.46f);
                right.lineTo(cx + r * 0.72f, cy);
                right.lineTo(cx + r * 0.26f, cy + r * 0.46f);
                c.drawPath(right, p);
                break;
            }
            case SMILE: {
                c.drawCircle(cx, cy, r * 0.78f, p);
                c.drawLine(cx - r * 0.28f, cy - r * 0.22f, cx - r * 0.28f, cy - r * 0.14f, p);
                c.drawLine(cx + r * 0.28f, cy - r * 0.22f, cx + r * 0.28f, cy - r * 0.14f, p);
                RectF mouth = new RectF(cx - r * 0.40f, cy - r * 0.24f, cx + r * 0.40f, cy + r * 0.42f);
                c.drawArc(mouth, 20f, 140f, false, p);
                break;
            }
            case CHAPTERS: {
                c.drawLine(cx - r * 0.80f, cy, cx + r * 0.80f, cy, p);
                Paint dotP = new Paint(p);
                dotP.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - r * 0.48f, cy, r * 0.20f, dotP);
                c.drawCircle(cx + r * 0.04f, cy, r * 0.24f, dotP);
                c.drawCircle(cx + r * 0.56f, cy, r * 0.20f, dotP);
                break;
            }
            case FLAME: {
                Path outer = new Path();
                outer.moveTo(cx + r * 0.04f, cy - r * 0.84f);
                outer.cubicTo(
                        cx + r * 0.58f, cy - r * 0.34f,
                        cx + r * 0.68f, cy + r * 0.16f,
                        cx + r * 0.44f, cy + r * 0.54f
                );
                outer.cubicTo(
                        cx + r * 0.24f, cy + r * 0.82f,
                        cx - r * 0.28f, cy + r * 0.82f,
                        cx - r * 0.48f, cy + r * 0.50f
                );
                outer.cubicTo(
                        cx - r * 0.68f, cy + r * 0.16f,
                        cx - r * 0.44f, cy - r * 0.28f,
                        cx - r * 0.14f, cy - r * 0.42f
                );
                outer.cubicTo(
                        cx - r * 0.08f, cy - r * 0.58f,
                        cx - r * 0.04f, cy - r * 0.72f,
                        cx + r * 0.04f, cy - r * 0.84f
                );
                c.drawPath(outer, p);

                Path inner = new Path();
                inner.moveTo(cx + r * 0.02f, cy + r * 0.04f);
                inner.cubicTo(
                        cx + r * 0.22f, cy + r * 0.22f,
                        cx + r * 0.20f, cy + r * 0.52f,
                        cx, cy + r * 0.56f
                );
                inner.cubicTo(
                        cx - r * 0.20f, cy + r * 0.52f,
                        cx - r * 0.20f, cy + r * 0.22f,
                        cx + r * 0.02f, cy + r * 0.04f
                );
                c.drawPath(inner, p);
                break;
            }
            case SEARCH: {
                c.drawCircle(cx - r * 0.14f, cy - r * 0.14f, r * 0.56f, p);
                c.drawLine(cx + r * 0.28f, cy + r * 0.28f, cx + r * 0.76f, cy + r * 0.76f, p);
                break;
            }
            case DELETE: {
                c.drawLine(cx - r * 0.68f, cy - r * 0.48f, cx + r * 0.68f, cy - r * 0.48f, p);
                c.drawLine(cx - r * 0.26f, cy - r * 0.48f, cx - r * 0.20f, cy - r * 0.74f, p);
                c.drawLine(cx - r * 0.20f, cy - r * 0.74f, cx + r * 0.20f, cy - r * 0.74f, p);
                c.drawLine(cx + r * 0.20f, cy - r * 0.74f, cx + r * 0.26f, cy - r * 0.48f, p);
                c.drawRoundRect(new RectF(cx - r * 0.52f, cy - r * 0.34f, cx + r * 0.52f, cy + r * 0.74f),
                        r * 0.16f, r * 0.16f, p);
                c.drawLine(cx - r * 0.20f, cy - r * 0.04f, cx - r * 0.20f, cy + r * 0.44f, p);
                c.drawLine(cx + r * 0.20f, cy - r * 0.04f, cx + r * 0.20f, cy + r * 0.44f, p);
                break;
            }
            case PRIVACY: {
                // Глаз / обзор данных
                Path eye = new Path();
                eye.moveTo(cx - r * 0.84f, cy);
                eye.quadTo(cx, cy - r * 0.68f, cx + r * 0.84f, cy);
                eye.quadTo(cx, cy + r * 0.68f, cx - r * 0.84f, cy);
                eye.close();
                c.drawPath(eye, p);
                c.drawCircle(cx, cy, r * 0.28f, p);
                break;
            }
            case SLIDERS: {
                c.drawLine(cx - r * 0.76f, cy - r * 0.36f, cx + r * 0.76f, cy - r * 0.36f, p);
                c.drawLine(cx - r * 0.76f, cy + r * 0.36f, cx + r * 0.76f, cy + r * 0.36f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - r * 0.22f, cy - r * 0.36f, r * 0.22f, p);
                c.drawCircle(cx + r * 0.26f, cy + r * 0.36f, r * 0.22f, p);
                break;
            }
            default:
                break;
        }
    }

    // ------------------- Компоненты Material 3 (48dp+ цели нажатия, кнопки, диалоги, Snackbar)

    static int dp(Context context, float valueDp) {
        float d = context != null ? context.getResources().getDisplayMetrics().density : 3f;
        return Math.max(1, Math.round(valueDp * d));
    }

    static TextView makeFilledButton(Context context, Palette m3, String label, View.OnClickListener listener) {
        return makeM3Button(context, m3, label, m3.primary, m3.onPrimary, 0, listener);
    }

    static TextView makeTonalButton(Context context, Palette m3, String label, View.OnClickListener listener) {
        return makeM3Button(context, m3, label, m3.secondaryContainer, m3.onSecondaryContainer, 0, listener);
    }

    static TextView makeOutlinedButton(Context context, Palette m3, String label, View.OnClickListener listener) {
        return makeM3Button(context, m3, label, Color.TRANSPARENT, m3.primary, m3.outline, listener);
    }

    static TextView makeTextButton(Context context, Palette m3, String label, View.OnClickListener listener) {
        return makeM3Button(context, m3, label, Color.TRANSPARENT, m3.primary, 0, listener);
    }

    private static TextView makeM3Button(
            Context context,
            Palette m3,
            String label,
            int bgColor,
            int fgColor,
            int strokeColor,
            View.OnClickListener listener
    ) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(false);
        btn.setMaxLines(2);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setMinHeight(dp(context, 48));
        btn.setMinimumWidth(dp(context, 64));
        btn.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(context, 999));
        if ((strokeColor >>> 24) != 0) {
            bg.setStroke(dp(context, 1), strokeColor);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(context, 999));
        int rippleColor = applyAlpha((bgColor >>> 24) != 0 ? fgColor : m3.onSurface, 0.14f);
        btn.setBackground(makeRippleDrawable(bg, mask, rippleColor));
        if (listener != null) btn.setOnClickListener(listener);
        attachPressMotion(btn);
        return btn;
    }

    static Drawable makeRippleDrawable(Drawable content, Drawable mask, int rippleColor) {
        if (Build.VERSION.SDK_INT >= 21) {
            return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
        }
        return content;
    }

    static Activity findActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            if (cur instanceof ContextWrapper) {
                cur = ((ContextWrapper) cur).getBaseContext();
            } else {
                break;
            }
        }
        return DriggySettingsInjector.currentTopActivity();
    }

    static Palette currentPalette(Context context) {
        Context c = context != null ? context : AppContext.get();
        boolean dark = DriggyThemeSkin.remembered(c).dark;
        return Palette.build(c, dark, AccentHook.colour());
    }

    static void showOverlaySnackbar(Context context, String message, String actionLabel, final Runnable action) {
        if (context == null || message == null || message.trim().isEmpty()) return;
        final Activity host = findActivity(context);
        if (host == null || host.isFinishing() || host.isDestroyed()) {
            Log.i(TAG_UI, "Snackbar (без Activity): " + message);
            return;
        }
        host.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    FrameLayout targetFrame = resolveSnackbarHost(host);
                    if (targetFrame == null) return;
                    final FrameLayout hostFrame = targetFrame;
                    removeExistingSnackbar(hostFrame);
                    final boolean insideDialog = hostFrame != host.findViewById(android.R.id.content);

                    DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(host);
                    DriggyMd3.Palette m3 = spec.palette;
                    int barBg = spec.standard ? (spec.dark ? 0xFF25262C : 0xFF161823) : m3.inverseSurface;
                    int barFg = spec.standard ? 0xFFF5F6FA : m3.inverseOnSurface;
                    int barAction = spec.standard ? AccentHook.TIKTOK_PINK : m3.inversePrimary;

                    final LinearLayout bar = new LinearLayout(host);
                    bar.setTag(SNACKBAR_TAG_KEY);
                    bar.setOrientation(LinearLayout.HORIZONTAL);
                    bar.setGravity(Gravity.CENTER_VERTICAL);
                    bar.setMinimumHeight(dp(host, 48));
                    bar.setPadding(dp(host, 16), dp(host, 10), dp(host, actionLabel != null ? 8 : 16), dp(host, 10));
                    bar.setElevation(dp(host, 8));

                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(barBg);
                    bg.setCornerRadius(dp(host, spec.standard ? 10 : 12));
                    bar.setBackground(bg);

                    TextView tv = new TextView(host);
                    tv.setText(message);
                    tv.setTextColor(barFg);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    bar.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    if (actionLabel != null && !actionLabel.trim().isEmpty()) {
                        TextView act = makeTextButton(host, m3, actionLabel, new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                dismissSnackbarView(hostFrame, bar);
                                if (action != null) action.run();
                            }
                        });
                        act.setTextColor(barAction);
                        bar.addView(act);
                    }
                    DriggyFontManager.applyToViewTree(bar, DriggyFontManager.resolveFontPair(host));

                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.gravity = Gravity.BOTTOM;
                    int margin = dp(host, insideDialog ? 12 : 16);
                    int bottomInset = insideDialog ? dp(host, 12) : dp(host, 20) + resolveBottomOverlayInset(host, hostFrame);
                    lp.setMargins(margin, 0, margin, bottomInset);
                    bar.setAlpha(0f);
                    bar.setTranslationY(dp(host, 24));
                    hostFrame.addView(bar, lp);

                    bar.animate().alpha(1f).translationY(0f).setDuration(180L).start();
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            dismissSnackbarView(hostFrame, bar);
                        }
                    }, 2800L);
                } catch (Throwable t) {
                    Log.w(TAG_UI, "Не удалось показать Material 3 Snackbar", t);
                }
            }
        });
    }

    private static void removeExistingSnackbar(FrameLayout hostFrame) {
        for (int i = hostFrame.getChildCount() - 1; i >= 0; i--) {
            View child = hostFrame.getChildAt(i);
            if (child.getTag() != null && child.getTag().equals(SNACKBAR_TAG_KEY)) {
                hostFrame.removeViewAt(i);
            }
        }
    }

    private static void dismissSnackbarView(final FrameLayout hostFrame, final View bar) {
        if (bar.getParent() != hostFrame) return;
        bar.animate().alpha(0f).translationY(dp(hostFrame.getContext(), 16))
                .setDuration(150L)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (bar.getParent() == hostFrame) {
                            hostFrame.removeView(bar);
                        }
                    }
                }).start();
    }

    static Dialog showM3Dialog(
            Context context,
            Palette m3,
            View headerVisual,
            String title,
            String bodyText,
            View customBody,
            String primaryLabel,
            final OnDialogClickListener primaryAction,
            String secondaryLabel,
            final OnDialogClickListener secondaryAction
    ) {
        final Activity host = findActivity(context);
        if (host == null || host.isFinishing() || host.isDestroyed()) {
            Log.w(TAG_UI, "Пропущен диалог без Activity: " + title);
            return null;
        }
        try {
            final Dialog dialog = new Dialog(host);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            int screenW = host.getResources().getDisplayMetrics().widthPixels;
            int dialogWidth = Math.min(Math.max(dp(host, 280), screenW - dp(host, 24)), dp(host, 480));

            FrameLayout wrapper = new FrameLayout(host);
            int outerPad = dp(host, 12);
            wrapper.setPadding(outerPad, outerPad, outerPad, outerPad);

            LinearLayout card = new LinearLayout(host);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setMinimumWidth(Math.max(dp(host, 260), dialogWidth - outerPad * 2));
            card.setPadding(dp(host, 22), dp(host, 22), dp(host, 22), dp(host, 18));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(m3.surfaceContainerHigh);
            bg.setCornerRadius(dp(host, 28));
            card.setBackground(bg);
            card.setElevation(dp(host, 6));

            if (headerVisual != null) {
                LinearLayout iconHolder = new LinearLayout(host);
                iconHolder.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams ihLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ihLp.bottomMargin = dp(host, 16);
                iconHolder.addView(headerVisual);
                card.addView(iconHolder, ihLp);
            }

            if (title != null && !title.isEmpty()) {
                TextView tvTitle = new TextView(host);
                tvTitle.setText(title);
                tvTitle.setTextColor(m3.onSurface);
                tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, title.length() > 26 ? 19f : 21f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                if (Build.VERSION.SDK_INT >= 23) {
                    tvTitle.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
                    tvTitle.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
                }
                if (headerVisual != null) tvTitle.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlLp.bottomMargin = dp(host, 12);
                card.addView(tvTitle, tlLp);
            }

            boolean hasScrollableBody = (bodyText != null && !bodyText.isEmpty()) || customBody != null;
            if (hasScrollableBody) {
                LinearLayout bodyStack = new LinearLayout(host);
                bodyStack.setOrientation(LinearLayout.VERTICAL);

                if (bodyText != null && !bodyText.isEmpty()) {
                    TextView tvBody = new TextView(host);
                    tvBody.setText(bodyText);
                    tvBody.setTextColor(m3.onSurfaceVariant);
                    tvBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    tvBody.setLineSpacing(0f, 1.25f);
                    if (Build.VERSION.SDK_INT >= 23) {
                        tvBody.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
                    }
                    if (headerVisual != null && !bodyText.contains("• ") && !bodyText.contains("\n")) {
                        tvBody.setGravity(Gravity.CENTER_HORIZONTAL);
                    }
                    LinearLayout.LayoutParams bdLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (customBody != null) bdLp.bottomMargin = dp(host, 14);
                    bodyStack.addView(tvBody, bdLp);
                }

                if (customBody != null) {
                    if (customBody.getParent() instanceof ViewGroup) {
                        ((ViewGroup) customBody.getParent()).removeView(customBody);
                    }
                    bodyStack.addView(customBody, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }

                int screenH = host.getResources().getDisplayMetrics().heightPixels;
                final int maxBodyH = Math.max(dp(host, 180), Math.round(screenH * 0.56f));
                ScrollView bodyScroller = new ScrollView(host) {
                    @Override
                    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                        int mode = MeasureSpec.getMode(heightMeasureSpec);
                        int size = MeasureSpec.getSize(heightMeasureSpec);
                        int capped = (mode == MeasureSpec.UNSPECIFIED || size <= 0)
                                ? maxBodyH
                                : Math.min(size, maxBodyH);
                        super.onMeasure(
                                widthMeasureSpec,
                                MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST)
                        );
                    }
                };
                bodyScroller.setFillViewport(false);
                bodyScroller.setVerticalScrollBarEnabled(false);
                bodyScroller.addView(bodyStack, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cbLp.bottomMargin = dp(host, 20);
                card.addView(bodyScroller, cbLp);
            }

            LinearLayout actions = new LinearLayout(host);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

            if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
                TextView secBtn = makeTextButton(host, m3, secondaryLabel, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (secondaryAction == null || secondaryAction.onClick(dialog)) {
                            dialog.dismiss();
                        }
                    }
                });
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.rightMargin = dp(host, 8);
                actions.addView(secBtn, sLp);
            }

            String priText = (primaryLabel == null || primaryLabel.isEmpty()) ? "Закрыть" : primaryLabel;
            TextView priBtn = makeFilledButton(host, m3, priText, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (primaryAction == null || primaryAction.onClick(dialog)) {
                        dialog.dismiss();
                    }
                }
            });
            actions.addView(priBtn);
            card.addView(actions);

            wrapper.addView(card, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            DriggyFontManager.applyToViewTree(wrapper, DriggyFontManager.resolveFontPair(host));
            dialog.setContentView(wrapper, new ViewGroup.LayoutParams(
                    dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            DriggyUiTheme.attachDialogDismissKeyboardCleanup(dialog);
            dialog.show();
            activeDialogRef = new WeakReference<>(dialog);
            Window win = dialog.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setGravity(Gravity.CENTER);
                win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams wlp = win.getAttributes();
                wlp.width = dialogWidth;
                wlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                wlp.dimAmount = 0.50f;
                win.setAttributes(wlp);
                win.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            return dialog;
        } catch (Throwable t) {
            Log.e(TAG_UI, "Ошибка отображения M3 Dialog", t);
            return null;
        }
    }

    private static final class SwipeSheetLayout extends LinearLayout {
        private final Dialog dialog;
        private final float dismissDragPx;
        private final int touchSlop;
        private ScrollView scroller;
        private float headerBottomPx;
        private float startRawY;
        private float lastRawY;
        private float lastDy;
        private boolean dragging;
        private boolean dismissing;
        private VelocityTracker velocityTracker;

        SwipeSheetLayout(Context context, Dialog dialog) {
            super(context);
            this.dialog = dialog;
            this.dismissDragPx = dp(context, 78);
            this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        void bindScrollContent(ScrollView scroller, float headerBottomPx) {
            this.scroller = scroller;
            this.headerBottomPx = headerBottomPx;
        }

        private boolean canStartDragDown(MotionEvent ev, float dy) {
            if (dy <= touchSlop) return false;
            if (ev.getY() <= headerBottomPx) return true;
            return scroller == null || scroller.getScrollY() <= 0;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (dismissing) return true;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startRawY = ev.getRawY();
                    lastRawY = startRawY;
                    lastDy = 0f;
                    dragging = false;
                    trackVelocity(ev);
                    break;
                case MotionEvent.ACTION_MOVE:
                    trackVelocity(ev);
                    float dy = ev.getRawY() - startRawY;
                    if (canStartDragDown(ev, dy)) {
                        dragging = true;
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    recycleVelocity();
                    dragging = false;
                    break;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (dismissing) return true;
            trackVelocity(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startRawY = ev.getRawY();
                    lastRawY = startRawY;
                    lastDy = 0f;
                    dragging = ev.getY() <= headerBottomPx;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float rawY = ev.getRawY();
                    float dy = Math.max(0f, rawY - startRawY);
                    if (!dragging && dy > touchSlop) {
                        dragging = true;
                    }
                    if (dragging) {
                        lastDy = dy;
                        lastRawY = rawY;
                        setTranslationY(dy);
                        float h = Math.max(dp(getContext(), 220), getHeight());
                        setAlpha(Math.max(0.55f, 1f - 0.45f * (dy / h)));
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float velY = 0f;
                    if (velocityTracker != null) {
                        velocityTracker.computeCurrentVelocity(1000);
                        velY = velocityTracker.getYVelocity();
                    }
                    recycleVelocity();
                    if (dragging) {
                        dragging = false;
                        float threshold = Math.min(dismissDragPx, Math.max(dp(getContext(), 56), getHeight() * 0.24f));
                        if (lastDy > threshold || (velY > 900f && lastDy > dp(getContext(), 24))) {
                            dismissing = true;
                            float targetY = Math.max(dp(getContext(), 280), getHeight() + dp(getContext(), 32));
                            animate().translationY(targetY).alpha(0f).setDuration(170L)
                                    .setInterpolator(new DecelerateInterpolator())
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                if (dialog.isShowing()) dialog.cancel();
                                            } catch (Throwable ignored) {}
                                        }
                                    }).start();
                        } else {
                            animate().translationY(0f).alpha(1f).setDuration(180L)
                                    .setInterpolator(new DecelerateInterpolator()).start();
                        }
                        return true;
                    }
                    break;
                }
            }
            return super.onTouchEvent(ev);
        }

        private void trackVelocity(MotionEvent ev) {
            if (velocityTracker == null) {
                velocityTracker = VelocityTracker.obtain();
            }
            MotionEvent copy = MotionEvent.obtain(ev);
            copy.setLocation(ev.getRawX(), ev.getRawY());
            velocityTracker.addMovement(copy);
            copy.recycle();
        }

        private void recycleVelocity() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }

    static Dialog showM3BottomSheet(Context context, Palette m3, String title, View contentView) {
        final Activity host = findActivity(context);
        if (host == null || host.isFinishing() || host.isDestroyed()) return null;
        try {
            final Dialog dialog = new Dialog(host);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);

            final int screenW = host.getResources().getDisplayMetrics().widthPixels;
            final int screenH = host.getResources().getDisplayMetrics().heightPixels;
            final int sheetWidth = Math.min(screenW, dp(host, 600));
            final int navBottom = resolveNavBarBottomInset(host);

            final SwipeSheetLayout sheet = new SwipeSheetLayout(host, dialog);
            sheet.setOrientation(LinearLayout.VERTICAL);
            sheet.setMinimumWidth(sheetWidth);
            sheet.setPadding(dp(host, 20), dp(host, 12), dp(host, 20), dp(host, 16) + navBottom);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(m3.surfaceContainerLow);
            float r = dp(host, 28);
            bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            sheet.setBackground(bg);

            View handle = new View(host);
            GradientDrawable hBg = new GradientDrawable();
            hBg.setColor(m3.outlineVariant);
            hBg.setCornerRadius(dp(host, 999));
            handle.setBackground(hBg);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(host, 36), dp(host, 4));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            boolean hasTitle = title != null && !title.isEmpty();
            hLp.bottomMargin = dp(host, hasTitle ? 14 : 10);
            sheet.addView(handle, hLp);

            if (hasTitle) {
                TextView tv = new TextView(host);
                tv.setText(title);
                tv.setTextColor(m3.onSurface);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.bottomMargin = dp(host, 12);
                sheet.addView(tv, tLp);
            }

            ScrollView scrollerRef = null;
            if (contentView != null) {
                if (contentView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) contentView.getParent()).removeView(contentView);
                }
                final int maxScrollH = Math.max(dp(host, 240), Math.round(screenH * 0.74f));
                ScrollView scroller = new ScrollView(host) {
                    @Override
                    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                        int mode = MeasureSpec.getMode(heightMeasureSpec);
                        int size = MeasureSpec.getSize(heightMeasureSpec);
                        int capped = (mode == MeasureSpec.UNSPECIFIED || size <= 0)
                                ? maxScrollH
                                : Math.min(size, maxScrollH);
                        super.onMeasure(
                                widthMeasureSpec,
                                MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST)
                        );
                    }
                };
                scroller.setFillViewport(false);
                scroller.setVerticalScrollBarEnabled(false);
                scroller.addView(contentView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                sheet.addView(scroller, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                scrollerRef = scroller;
            }
            sheet.bindScrollContent(scrollerRef, dp(host, hasTitle ? 92 : 44));

            sheet.setTranslationY(dp(host, 140));
            sheet.setAlpha(0f);
            DriggyFontManager.applyToViewTree(sheet, DriggyFontManager.resolveFontPair(host));
            dialog.setContentView(sheet, new ViewGroup.LayoutParams(
                    sheetWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            DriggyUiTheme.attachDialogDismissKeyboardCleanup(dialog);
            dialog.show();
            activeDialogRef = new WeakReference<>(dialog);
            Window win = dialog.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams wlp = win.getAttributes();
                wlp.width = sheetWidth;
                wlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                wlp.dimAmount = 0.50f;
                win.setAttributes(wlp);
                win.setLayout(sheetWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            sheet.animate().translationY(0f).alpha(1f).setDuration(220L)
                    .setInterpolator(new DecelerateInterpolator()).start();
            return dialog;
        } catch (Throwable t) {
            Log.e(TAG_UI, "Ошибка отображения M3 BottomSheet", t);
            return null;
        }
    }

    private static FrameLayout resolveSnackbarHost(Activity host) {
        if (host == null) return null;
        try {
            Dialog active = activeDialogRef.get();
            if (active != null && active.isShowing() && findActivity(active.getContext()) == host) {
                Window dWin = active.getWindow();
                if (dWin != null) {
                    View dContent = dWin.findViewById(android.R.id.content);
                    if (dContent instanceof FrameLayout) {
                        return (FrameLayout) dContent;
                    }
                    View dDecor = dWin.getDecorView();
                    if (dDecor instanceof FrameLayout) {
                        return (FrameLayout) dDecor;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        View root = host.findViewById(android.R.id.content);
        return root instanceof FrameLayout ? (FrameLayout) root : null;
    }

    static void hideSoftInput(View view) {
        if (view == null) return;
        try {
            InputMethodManager imm = (InputMethodManager)
                    view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && view.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    static void hideSoftInput(Dialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        hideSoftInput(dialog.getWindow().getDecorView());
    }

    static int resolveBottomOverlayInset(Activity activity, View anchor) {
        int base = resolveNavBarBottomInset(activity);
        if (activity == null) return base;
        try {
            View target = anchor != null ? anchor : activity.getWindow().getDecorView();
            if (Build.VERSION.SDK_INT >= 30 && target != null) {
                WindowInsets insets = target.getRootWindowInsets();
                if (insets != null) {
                    int b = insets.getInsets(
                            WindowInsets.Type.navigationBars() | WindowInsets.Type.ime()
                    ).bottom;
                    if (b > base) return b;
                }
            } else if (Build.VERSION.SDK_INT >= 23 && target != null) {
                WindowInsets insets = target.getRootWindowInsets();
                if (insets != null && insets.getSystemWindowInsetBottom() > base) {
                    return insets.getSystemWindowInsetBottom();
                }
            }
        } catch (Throwable ignored) {
        }
        return base;
    }

    private static int resolveNavBarBottomInset(Activity activity) {
        if (activity == null) return 0;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
                if (insets != null && insets.getSystemWindowInsetBottom() > 0) {
                    return insets.getSystemWindowInsetBottom();
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static Dialog showBadgeDetailsDialog(Context context, BadgeHook.BadgeDef badge) {
        if (context == null || badge == null) return null;
        Activity host = findActivity(context);
        Context themeCtx = host != null ? host : context;
        DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(themeCtx);

        FrameLayout badgeContainer = new FrameLayout(themeCtx);
        int outerSize = dp(themeCtx, 76);
        GradientDrawable containerBg = new GradientDrawable();
        containerBg.setColor(spec.secondaryContainer);
        if (!spec.standard) {
            containerBg.setShape(GradientDrawable.OVAL);
        } else {
            containerBg.setCornerRadius(dp(themeCtx, 14));
        }
        badgeContainer.setBackground(containerBg);
        badgeContainer.setLayoutParams(new LinearLayout.LayoutParams(outerSize, outerSize));

        Bitmap iconBmp = BadgeHook.loadBadgeBitmap(themeCtx, badge, dp(themeCtx, 52));
        if (iconBmp != null) {
            ImageView img = new ImageView(themeCtx);
            img.setImageBitmap(iconBmp);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(themeCtx, 48), dp(themeCtx, 48));
            ivLp.gravity = Gravity.CENTER;
            badgeContainer.addView(img, ivLp);
        }

        String desc = (badge.text != null && !badge.text.trim().isEmpty())
                ? badge.text.trim()
                : "Официальный значок сообщества Driggy.";
        String closeText = (badge.button != null && !badge.button.trim().isEmpty())
                ? badge.button.trim()
                : "Закрыть";

        return DriggyUiTheme.showDialog(
                themeCtx,
                spec,
                badgeContainer,
                badge.title,
                desc,
                null,
                closeText,
                null,
                null,
                null
        );
    }

    interface OnDialogClickListener {
        boolean onClick(Dialog dialog);
    }

    static void attachPressMotion(final View target) {
        if (target == null) return;
        target.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.972f).scaleY(0.972f).setDuration(90L)
                            .setInterpolator(new DecelerateInterpolator()).start();
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170L)
                            .setInterpolator(new OvershootInterpolator(1.3f)).start();
                }
                return false;
            }
        });
    }

    static int blend(int from, int to, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(a, r, g, b);
    }

    static int applyAlpha(int color, float alphaFraction) {
        int baseA = Color.alpha(color);
        int a = Math.max(0, Math.min(255, Math.round(baseA * alphaFraction)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private static void rgbToHsl(int color, float[] outHsl) {
        float r = Color.red(color) / 255f;
        float g = Color.green(color) / 255f;
        float b = Color.blue(color) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float d = max - min;
        float l = (max + min) / 2f;
        float s = (d == 0f) ? 0f : d / (1f - Math.abs(2f * l - 1f));
        float h = 0f;
        if (d > 0f) {
            if (max == r) h = 60f * (((g - b) / d) % 6f);
            else if (max == g) h = 60f * (((b - r) / d) + 2f);
            else h = 60f * (((r - g) / d) + 4f);
            if (h < 0f) h += 360f;
        }
        outHsl[0] = h;
        outHsl[1] = s;
        outHsl[2] = l;
    }

    private static int hslToRgb(float h, float s, float l) {
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = l - c / 2f;
        float r1, g1, b1;
        if (h < 60f) { r1 = c; g1 = x; b1 = 0f; }
        else if (h < 120f) { r1 = x; g1 = c; b1 = 0f; }
        else if (h < 180f) { r1 = 0f; g1 = c; b1 = x; }
        else if (h < 240f) { r1 = 0f; g1 = x; b1 = c; }
        else if (h < 300f) { r1 = x; g1 = 0f; b1 = c; }
        else { r1 = c; g1 = 0f; b1 = x; }

        int r = Math.max(0, Math.min(255, Math.round((r1 + m) * 255f)));
        int g = Math.max(0, Math.min(255, Math.round((g1 + m) * 255f)));
        int b = Math.max(0, Math.min(255, Math.round((b1 + m) * 255f)));
        return Color.rgb(r, g, b);
    }
}
