/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Концепция перекраски акцента (#FE2C55) и цвета системных обоев основана на
 * MargyT (https://git.narez.xyz/narezany/MargyT, @narezany); перехватчик
 * Compose-палитр, TuxIconDrawable, TuxAlertBadgeLayout и Lottie переписан и расширен в Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bytedance.tux.badge.TuxAlertBadgeLayout;
import com.bytedance.tux.drawable.TuxIconDrawable;
import com.bytedance.tux.icon.TuxIconView;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Комплексная подмена акцентного цвета интерфейса TikTok:
 * перекрашивает розово-коралловые акценты (#FE2C55 / #FF4C3A / #F1204A),
 * сине-бирюзовые переключатели и бейджи (#0075FA / #20D5EC / #00F1C8),
 * Tux-атрибуты, Tux Compose темы, Stateful ColorStateList, растровые иконки
 * лайка/репоста/профильного плюса и Lottie-анимации.
 */
public final class AccentHook {

    private AccentHook() {}

    public static final int TIKTOK_PINK = 0xFFFE2C55;

    public static final int[] PRESETS = {
        TIKTOK_PINK, // Оригинальный TikTok
        0xFF1BBF7E,  // Driggy Mint
        0xFF10B981,  // Яркий изумруд
        0xFF2E7D32,  // Тёмно-зелёный
        0xFF0B57D0,  // Океан синий
        0xFF6750A4,  // Индиго M3
        0xFFD97706,  // Янтарь
        0xFFE11D48   // Рубин
    };

    public static final String[] PRESET_NAMES = {
        "TikTok",
        "Мята",
        "Изумруд",
        "Тёмно-зелёный",
        "Океан",
        "Индиго",
        "Янтарь",
        "Рубин"
    };

    private static volatile int cachedAccent;
    private static volatile long lastPair;
    private static final AtomicLongArray CACHE = new AtomicLongArray(512);

    private static final ThreadLocal<Boolean> IN_LOOKUP = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static volatile boolean cslFieldsResolved;
    private static Field cslStateSpecsField;
    private static Field cslColorsField;
    private static volatile boolean tuxIconFieldsResolved;
    private static volatile Field tuxTintField;
    private static volatile Field tuxDrawableField;

    private static final ConcurrentHashMap<Integer, Boolean> ICON_RES_ACCENT_ELIGIBLE =
            new ConcurrentHashMap<Integer, Boolean>();
    private static final ConcurrentHashMap<String, Bitmap> ICON_RES_BITMAP_CACHE =
            new ConcurrentHashMap<String, Bitmap>();
    private static final Map<Bitmap, CachedLottieBitmap> LOTTIE_BITMAP_CACHE =
            Collections.synchronizedMap(new WeakHashMap<Bitmap, CachedLottieBitmap>());
    private static final Map<Object, PaletteSnapshot> COMPOSE_PALETTE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<Object, PaletteSnapshot>());
    private static final ConcurrentHashMap<Class<?>, Field> SHARE_HOLDER_IMAGE_FIELDS =
            new ConcurrentHashMap<Class<?>, Field>();

    private static final class CachedLottieBitmap {
        final int accent;
        final Bitmap bitmap;

        CachedLottieBitmap(int accent, Bitmap bitmap) {
            this.accent = accent;
            this.bitmap = bitmap;
        }
    }

    private static final class PaletteSnapshot {
        final Field[] fields;
        final long[] origValues;
        volatile int appliedAccent = TIKTOK_PINK;

        PaletteSnapshot(Field[] fields, long[] origValues) {
            this.fields = fields;
            this.origValues = origValues;
        }
    }

    public static void invalidateCache() {
        cachedAccent = 0;
        lastPair = 0L;
        for (int i = 0; i < CACHE.length(); i++) {
            CACHE.set(i, 0L);
        }
        ICON_RES_BITMAP_CACHE.clear();
        synchronized (LOTTIE_BITMAP_CACHE) {
            LOTTIE_BITMAP_CACHE.clear();
        }
    }

    public static int wallpaperColor() {
        Context context = AppContext.get();
        if (context == null || Build.VERSION.SDK_INT < 27) return 0;
        if (Boolean.TRUE.equals(IN_LOOKUP.get())) return 0;
        IN_LOOKUP.set(Boolean.TRUE);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                int[] ids = new int[] {
                    android.R.color.system_accent1_400,
                    android.R.color.system_accent1_500,
                    android.R.color.system_accent3_400
                };
                for (int id : ids) {
                    try {
                        int c = context.getResources().getColor(id, context.getTheme());
                        if (isColorful(c)) return c;
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(context);
                if (wm != null) {
                    android.app.WallpaperColors wc = wm.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
                    if (wc != null) {
                        int[] cands = new int[] {
                            wc.getPrimaryColor().toArgb(),
                            wc.getSecondaryColor() != null ? wc.getSecondaryColor().toArgb() : 0,
                            wc.getTertiaryColor() != null ? wc.getTertiaryColor().toArgb() : 0
                        };
                        for (int c : cands) {
                            if (c != 0 && isColorful(c)) return c;
                        }
                        return wc.getPrimaryColor().toArgb();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (Build.VERSION.SDK_INT >= 31) {
                return context.getResources().getColor(android.R.color.system_accent1_400, context.getTheme());
            }
            return 0;
        } catch (Throwable ignored) {
            return 0;
        } finally {
            IN_LOOKUP.set(Boolean.FALSE);
        }
    }

    private static boolean isColorful(int color) {
        if ((color >>> 24) == 0) return false;
        float[] hsv = new float[3];
        Color.colorToHSV(0xFF000000 | color, hsv);
        return hsv[1] >= 0.18f;
    }

    public static int materialYouSeedForPreview() {
        if (DriggyConfig.prefs() == null) return DriggyConfig.DEFAULT_ACCENT;
        int resolved = 0;
        try {
            if (DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU) {
                resolved = wallpaperColor();
            }
            if (resolved == 0) {
                resolved = DriggyConfig.storedAccentColor();
            }
        } catch (Throwable ignored) {
        }
        if (resolved == 0 || resolved == TIKTOK_PINK) {
            resolved = DriggyConfig.DEFAULT_ACCENT;
        }
        return 0xFF000000 | resolved;
    }

    public static int colour() {
        int c = cachedAccent;
        if (c != 0) return c;
        if (DriggyConfig.prefs() == null) return TIKTOK_PINK;
        if (DriggyConfig.uiThemeMode() == DriggyConfig.THEME_BASE) {
            cachedAccent = TIKTOK_PINK;
            return TIKTOK_PINK;
        }

        int resolved = 0;
        try {
            if (DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU) {
                resolved = wallpaperColor();
            }
            if (resolved == 0) {
                resolved = DriggyConfig.storedAccentColor();
            }
        } catch (Throwable ignored) {
        }
        if (resolved == 0) {
            resolved = DriggyConfig.DEFAULT_ACCENT;
        }
        resolved |= 0xFF000000;
        cachedAccent = resolved;
        return resolved;
    }

    /** Точка входа для подменённых констант {@code 0xFFFE2C55} в байткоде. */
    public static int accent() {
        return colour();
    }

    /** Точка входа для любых прочих акцентных констант в байткоде (сохраняя оригинальную прозрачность/тон). */
    public static int swapConst(int origColor) {
        return swap(origColor);
    }

    public static int swap(int color) {
        int chosen = colour();
        if (chosen == TIKTOK_PINK || color == 0) return color;
        if ((color & 0x00FFFFFF) == (chosen & 0x00FFFFFF)) return color;

        long fast = lastPair;
        if ((int) (fast >>> 32) == color) return (int) fast;

        int slot = (color ^ (color >>> 16)) & 511;
        long bucket = CACHE.get(slot);
        int translated;
        if ((int) (bucket >>> 32) == color) {
            translated = (int) bucket;
        } else {
            translated = remapIfAccentFamily(color, chosen, false);
            CACHE.set(slot, ((long) color << 32) | (translated & 0xFFFFFFFFL));
        }
        lastPair = ((long) color << 32) | (translated & 0xFFFFFFFFL);
        return translated;
    }

    private static int remapIfAccentFamily(int color, int accent, boolean includeRepostGold) {
        if ((color & 0x00FFFFFF) == (accent & 0x00FFFFFF)) return color;
        int alpha = color >>> 24;
        if (alpha == 0) return color;

        int rgb = color & 0x00FFFFFF;
        // Прямые фирменные цвета TikTok: розовые/красные/коралловые + сине-бирюзовые переключатели и бейджи
        if (isExactBrandAccentRgb(rgb) || (includeRepostGold && isExactRepostGoldRgb(rgb))) {
            return (alpha << 24) | (accent & 0x00FFFFFF);
        }

        float[] hsv = new float[3];
        Color.colorToHSV(0xFF000000 | rgb, hsv);
        float hue = hsv[0];
        float sat = hsv[1];
        float val = hsv[2];

        boolean inPinkRedBand = (hue >= 324f || hue <= 16f) && sat >= 0.40f && val >= 0.30f;
        boolean inCyanBlueBand = (hue >= 164f && hue <= 232f) && sat >= 0.60f && val >= 0.40f;
        boolean inGoldRepostBand = includeRepostGold && (hue >= 36f && hue <= 56f) && sat >= 0.65f && val >= 0.70f;
        if (!inPinkRedBand && !inCyanBlueBand && !inGoldRepostBand) {
            return color;
        }

        float[] targetHsv = new float[3];
        Color.colorToHSV(accent | 0xFF000000, targetHsv);
        if (val < 0.86f) {
            targetHsv[2] = Math.min(1f, Math.max(0.28f, targetHsv[2] * (val / 0.94f)));
        }
        return Color.HSVToColor(alpha, targetHsv);
    }

    private static boolean isExactBrandAccentRgb(int rgb) {
        switch (rgb) {
            // Розово-красное семейство TikTok (кнопки, бейджи, лайки, точки уведомлений)
            case 0xFE2C55:
            case 0xFF2C55:
            case 0xEA284E:
            case 0xFF0050:
            case 0xE10543:
            case 0xF1204A:
            case 0xDC2750:
            case 0xFD2B54:
            case 0xFF2B54:
            case 0xFA2C54:
            case 0xF82C54:
            case 0xFE2E58:
            case 0xFC335D:
            case 0xFD345D:
            case 0xFF3B5C:
            case 0xFF4C3A:
            case 0xFF1764:
            case 0xFF5252:
            case 0xB50030:
            // Сине-бирюзовое семейство (переключатели Tux/Compose, обводки историй, ссылки)
            case 0x20D5EC:
            case 0x25F4EE:
            case 0x10A2C5:
            case 0x00A2C9:
            case 0x0075FA:
            case 0x0075FF:
            case 0x0094FF:
            case 0x00FFA3:
            case 0x00F1C8:
            case 0x00EDEA:
            case 0x00F1DD:
            case 0x008192:
            case 0x00BAD0:
            case 0x008568:
            case 0x008388:
            case 0x21C1C8:
            case 0x006674:
            case 0x006951:
            case 0x1BC3DB:
            case 0x25BEFF:
            case 0x3298F6:
            case 0x35E1E1:
            case 0x3D6AF2:
            case 0x1780FF:
            case 0x02B7FF:
            case 0x1A8FFF:
            case 0x1DAEED:
            case 0x22A9F2:
            case 0xFACE15:
                return true;
            default:
                return false;
        }
    }

    private static boolean isExactRepostGoldRgb(int rgb) {
        return rgb == 0xFACE15 || rgb == 0xFACD1D || rgb == 0xFAD015 || rgb == 0xFFD600;
    }

    // --------------------------------------------------- Перехват UI, Tux и ресурсов

    public static void setColor(Paint paint, int color) {
        if (paint == null) return;
        paint.setColor(swap(color));
    }

    public static void setColor(GradientDrawable drawable, int color) {
        if (drawable == null) return;
        drawable.setColor(swap(color));
    }

    public static void setColors(GradientDrawable drawable, int[] colors) {
        if (drawable == null) return;
        if (colors != null && colors.length > 0) {
            int[] mapped = new int[colors.length];
            for (int i = 0; i < colors.length; i++) {
                mapped[i] = swap(colors[i]);
            }
            drawable.setColors(mapped);
            return;
        }
        drawable.setColors(colors);
    }

    public static void setTint(Drawable drawable, int color) {
        if (drawable == null) return;
        drawable.setTint(swap(color));
    }

    public static void setTintList(Drawable drawable, ColorStateList tint) {
        if (drawable == null) return;
        drawable.setTintList(swapStateList(tint));
    }

    public static void setTextColor(TextView view, int color) {
        if (view == null) return;
        view.setTextColor(swap(color));
    }

    public static void setTextColor(TextView view, ColorStateList colors) {
        if (view == null) return;
        view.setTextColor(swapStateList(colors));
    }

    public static void setHintTextColor(TextView view, int color) {
        if (view == null) return;
        view.setHintTextColor(swap(color));
    }

    public static void setHintTextColor(TextView view, ColorStateList colors) {
        if (view == null) return;
        view.setHintTextColor(swapStateList(colors));
    }

    public static void setTextColorRes(TextView view, int resId) {
        if (view == null) return;
        try {
            int raw = getColor(view.getContext(), resId);
            view.setTextColor(raw);
        } catch (Throwable ignored) {
            if (view instanceof com.bytedance.tux.input.TuxTextView) {
                ((com.bytedance.tux.input.TuxTextView) view).setTextColorRes(resId);
            }
        }
    }

    public static void setBackgroundColor(View view, int color) {
        if (view == null) return;
        view.setBackgroundColor(swap(color));
    }

    public static void setBackground(View view, Drawable drawable) {
        if (view == null) return;
        view.setBackground(swapDrawable(drawable));
    }

    public static void setBackgroundDrawable(View view, Drawable drawable) {
        if (view == null) return;
        view.setBackgroundDrawable(swapDrawable(drawable));
    }

    public static void setBackgroundResource(View view, int resId) {
        if (view == null) return;
        view.setBackgroundResource(resId);
        if (resId == 0 || colour() == TIKTOK_PINK) return;
        try {
            Drawable bg = view.getBackground();
            Drawable updated = swapDrawable(bg);
            if (updated != null && updated != bg) {
                view.setBackground(updated);
            } else if (bg != null) {
                bg.invalidateSelf();
                view.invalidate();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onShareActionBound(Object viewHolder) {
        if (viewHolder == null) return;
        int chosen = colour();
        if (chosen == TIKTOK_PINK) return;
        try {
            ImageView iv = resolveShareHolderImageView(viewHolder);
            if (iv == null || ShareHook.SHARE_BADGE_VIEW_TAG.equals(iv.getTag())) {
                return;
            }
            Drawable d = iv.getDrawable();
            if (!(d instanceof LayerDrawable)) {
                return;
            }
            LayerDrawable ld = (LayerDrawable) d;
            int count = ld.getNumberOfLayers();
            if (count < 2) return;

            GradientDrawable circleBg = null;
            TuxIconDrawable tuxIcon = null;
            for (int i = 0; i < count; i++) {
                Drawable layer = ld.getDrawable(i);
                if (circleBg == null && layer instanceof GradientDrawable) {
                    circleBg = (GradientDrawable) layer;
                } else if (tuxIcon == null && layer instanceof TuxIconDrawable) {
                    tuxIcon = (TuxIconDrawable) layer;
                }
            }
            if (tuxIcon == null) return;

            DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(iv.getContext());
            int targetCircleColor = DriggyUiTheme.blendColors(spec.cardAlt, spec.accent, 0.16f);
            if (circleBg != null) {
                GradientDrawable mutBg = (GradientDrawable) circleBg.mutate();
                if (Build.VERSION.SDK_INT >= 24 && mutBg.getColor() != null) {
                    int origColor = mutBg.getColor().getDefaultColor();
                    if ((origColor >>> 24) > 0) {
                        targetCircleColor = DriggyUiTheme.blendColors(origColor, spec.accent, 0.16f);
                    }
                }
                mutBg.setColor(targetCircleColor);
            }

            int fgTint = DriggyUiTheme.contrastRatio(spec.accent, targetCircleColor) >= 3.0f
                    ? spec.accent
                    : spec.onPrimaryContainer;
            tuxIcon.LJFF(fgTint);
            ld.invalidateSelf();
            iv.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static ImageView resolveShareHolderImageView(Object viewHolder) {
        Class<?> cls = viewHolder.getClass();
        Field cached = SHARE_HOLDER_IMAGE_FIELDS.get(cls);
        if (cached == null) {
            Field found = null;
            try {
                found = cls.getDeclaredField("LL");
                if (!ImageView.class.isAssignableFrom(found.getType())) {
                    found = null;
                }
            } catch (Throwable ignored) {
            }
            if (found == null) {
                for (Field f : cls.getDeclaredFields()) {
                    if (ImageView.class.isAssignableFrom(f.getType())) {
                        found = f;
                        break;
                    }
                }
            }
            if (found != null) {
                try {
                    found.setAccessible(true);
                } catch (Throwable ignored) {
                }
                SHARE_HOLDER_IMAGE_FIELDS.put(cls, found);
                cached = found;
            }
        }
        if (cached == null) return null;
        try {
            Object val = cached.get(viewHolder);
            return val instanceof ImageView ? (ImageView) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void setBackgroundTintList(View view, ColorStateList tint) {
        if (view == null) return;
        view.setBackgroundTintList(swapStateList(tint));
    }

    public static void setButtonTintList(CompoundButton button, ColorStateList tint) {
        if (button == null) return;
        button.setButtonTintList(swapStateList(tint));
    }

    public static void setTrackTintList(Switch sw, ColorStateList tint) {
        if (sw == null) return;
        if (Build.VERSION.SDK_INT >= 23) {
            sw.setTrackTintList(swapStateList(tint));
        }
    }

    public static void setThumbTintList(Switch sw, ColorStateList tint) {
        if (sw == null) return;
        if (Build.VERSION.SDK_INT >= 23) {
            sw.setThumbTintList(swapStateList(tint));
        }
    }

    public static void setTintColor(TuxIconView icon, int color) {
        if (icon == null) return;
        icon.setTintColor(swap(color));
    }

    public static void setTintColorRes(TuxIconView icon, int resId) {
        if (icon == null) return;
        try {
            int raw = getColor(icon.getContext(), resId);
            if (raw != 0) {
                icon.setTintColor(raw);
                return;
            }
        } catch (Throwable ignored) {
        }
        icon.setTintColorRes(resId);
    }

    public static void setColor(TuxIconView icon, int color) {
        if (icon == null) return;
        icon.setColor(swap(color));
    }

    public static void setColorFilter(ImageView view, int color) {
        if (view == null) return;
        view.setColorFilter(swap(color));
    }

    public static void setColorFilter(ImageView view, int color, PorterDuff.Mode mode) {
        if (view == null) return;
        view.setColorFilter(swap(color), mode);
    }

    public static void setImageTintList(ImageView view, ColorStateList tint) {
        if (view == null) return;
        view.setImageTintList(swapStateList(tint));
    }

    public static void setStatusBarColor(Window window, int color) {
        if (window == null) return;
        window.setStatusBarColor(swap(color));
    }

    public static void setNavigationBarColor(Window window, int color) {
        if (window == null) return;
        window.setNavigationBarColor(swap(color));
    }

    public static void setBadgeBackgroundColor(TuxAlertBadgeLayout badge, int color) {
        if (badge == null) return;
        badge.setBadgeBackgroundColor(swap(color));
    }

    public static void setTuxIconColor(TuxIconDrawable icon, int color) {
        if (icon == null) return;
        try {
            icon.LJFF(swap(color));
        } catch (Throwable ignored) {
        }
    }

    public static void setTuxIconColorFilter(Drawable drawable, int color) {
        if (drawable == null) return;
        try {
            TuxIconDrawable.LJIIIIZZ(drawable, swap(color));
        } catch (Throwable ignored) {
        }
    }

    /** Перехват обфусцированного читателя атрибутов Tux ({@code LX/02vA}). */
    public static Integer swapAttrColor(Integer raw) {
        if (raw == null) return null;
        int v = raw.intValue();
        int mapped = swap(v);
        return mapped == v ? raw : Integer.valueOf(mapped);
    }

    // --------------------------------------------------- TuxIconDrawable & Lottie растровые ассеты

    private static void ensureTuxIconFields(Context context, TuxIconDrawable sample) {
        if (tuxIconFieldsResolved) return;
        synchronized (AccentHook.class) {
            if (tuxIconFieldsResolved) return;
            String propTintName = null;
            String propDrawableName = null;
            if (context != null) {
                try (InputStream is = context.getAssets().open("driggy_runtime.properties")) {
                    Properties props = new Properties();
                    props.load(is);
                    propTintName = props.getProperty("tux_icon_tint_field");
                    propDrawableName = props.getProperty("tux_icon_drawable_field");
                } catch (Throwable ignored) {
                }
            }

            Field resolvedTint = resolveDeclaredField(TuxIconDrawable.class, propTintName, Integer.class);
            Field resolvedDrawable = resolveDeclaredField(TuxIconDrawable.class, propDrawableName, Drawable.class);

            if (resolvedTint == null || resolvedDrawable == null) {
                Field fallbackLastInt = null;
                Field fallbackFirstDrawable = null;
                Field fallbackNonNullDrawable = null;
                for (Field f : TuxIconDrawable.class.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> t = f.getType();
                    if (resolvedTint == null && t == Integer.class) {
                        fallbackLastInt = f;
                    } else if (resolvedDrawable == null && Drawable.class.isAssignableFrom(t)) {
                        if (fallbackFirstDrawable == null) fallbackFirstDrawable = f;
                        if (sample != null && fallbackNonNullDrawable == null) {
                            try {
                                f.setAccessible(true);
                                if (f.get(sample) != null) fallbackNonNullDrawable = f;
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                if (resolvedTint == null) resolvedTint = fallbackLastInt;
                if (resolvedDrawable == null) {
                    resolvedDrawable = fallbackNonNullDrawable != null ? fallbackNonNullDrawable : fallbackFirstDrawable;
                }
            }

            if (resolvedTint != null) {
                try { resolvedTint.setAccessible(true); } catch (Throwable ignored) {}
            }
            if (resolvedDrawable != null) {
                try { resolvedDrawable.setAccessible(true); } catch (Throwable ignored) {}
            }
            tuxTintField = resolvedTint;
            tuxDrawableField = resolvedDrawable;
            tuxIconFieldsResolved = true;
        }
    }

    private static Field resolveDeclaredField(Class<?> cls, String name, Class<?> expectedType) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (trimmed.isEmpty()) return null;
        try {
            Field f = cls.getDeclaredField(trimmed);
            if (!Modifier.isStatic(f.getModifiers()) && expectedType.isAssignableFrom(f.getType())) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Вызывается из конца конструктора {@code TuxIconDrawable(Context, int)}. */
    public static void onTuxIconCreated(TuxIconDrawable icon, Context context, int resId) {
        int chosen = colour();
        if (chosen == TIKTOK_PINK || icon == null || context == null || resId == 0) return;
        try {
            ensureTuxIconFields(context, icon);
            Field tintF = tuxTintField;
            if (tintF != null && tintF.get(icon) != null) return;
            Field drawF = tuxDrawableField;
            if (drawF == null) return;
            Object rawInner = drawF.get(icon);
            if (!(rawInner instanceof BitmapDrawable)) return;
            BitmapDrawable inner = (BitmapDrawable) rawInner;

            Boolean eligible = ICON_RES_ACCENT_ELIGIBLE.get(resId);
            if (eligible == null) {
                boolean match = false;
                try {
                    String entry = context.getResources().getResourceEntryName(resId);
                    if (entry != null) {
                        String low = entry.toLowerCase(Locale.ROOT);
                        if ((low.contains("like") || low.contains("heart") || low.contains("repost")
                                || low.contains("right_bottom_plus") || low.contains("tiktok_plus_entry_point")
                                || low.contains("story_circle") || low.contains("live_circle"))
                                && !low.contains("instagram") && !low.contains("kakao")
                                && !low.contains("facebook") && !low.contains("whatsapp")) {
                            match = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
                eligible = Boolean.valueOf(match);
                ICON_RES_ACCENT_ELIGIBLE.put(resId, eligible);
            }
            if (!eligible.booleanValue()) return;

            Bitmap src = inner.getBitmap();
            if (src == null || src.isRecycled()) return;
            String cacheKey = resId + ":" + Integer.toHexString(chosen);
            Bitmap remapped = ICON_RES_BITMAP_CACHE.get(cacheKey);
            if (remapped == null || remapped.isRecycled()) {
                remapped = remapSmallBitmapAccentPixels(src, chosen, true);
                if (remapped != src) {
                    ICON_RES_BITMAP_CACHE.put(cacheKey, remapped);
                }
            }
            if (remapped != null && remapped != src) {
                drawF.set(icon, new BitmapDrawable(context.getResources(), remapped));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Перекрашивает небольшие Lottie-иконки (сердечко лайка, репост), не затрагивая эффекты и видео. */
    public static Bitmap onLottieBitmap(Bitmap orig) {
        int chosen = colour();
        if (chosen == TIKTOK_PINK || orig == null || orig.isRecycled()) return orig;
        if (orig.getWidth() > 256 || orig.getHeight() > 256) return orig;

        CachedLottieBitmap cached = LOTTIE_BITMAP_CACHE.get(orig);
        if (cached != null && cached.accent == chosen) {
            if (cached.bitmap == null || !cached.bitmap.isRecycled()) {
                return cached.bitmap == null ? orig : cached.bitmap;
            }
        }

        Bitmap out = remapSmallBitmapAccentPixels(orig, chosen, true);
        LOTTIE_BITMAP_CACHE.put(orig, new CachedLottieBitmap(chosen, out == orig ? null : out));
        return out;
    }

    private static Bitmap remapSmallBitmapAccentPixels(Bitmap src, int accent, boolean includeGoldRepost) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0 || w > 320 || h > 320) return src;
        int total = w * h;
        int[] pixels = new int[total];
        try {
            src.getPixels(pixels, 0, w, 0, 0, w, h);
        } catch (Throwable ignored) {
            return src;
        }
        boolean anyChanged = false;
        for (int i = 0; i < total; i++) {
            int p = pixels[i];
            int a = p >>> 24;
            if (a < 8) continue;
            int mapped = remapIfAccentFamily(p, accent, includeGoldRepost);
            if (mapped != p) {
                pixels[i] = mapped;
                anyChanged = true;
            }
        }
        if (!anyChanged) return src;
        try {
            Bitmap copy = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            copy.setPixels(pixels, 0, w, 0, 0, w, h);
            return copy;
        } catch (Throwable ignored) {
            return src;
        }
    }

    // --------------------------------------------------- Jetpack Compose Color & Theme

    public static long swapComposeColor(long encodedColor) {
        int chosen = colour();
        if (chosen == TIKTOK_PINK || encodedColor == 0L) return encodedColor;
        if ((encodedColor & 0x3FL) != 0L) return encodedColor;
        int argb = (int) (encodedColor >>> 32);
        int mapped = swap(argb);
        if (mapped == argb) return encodedColor;
        return (((long) mapped) & 0xFFFFFFFFL) << 32;
    }

    /**
     * Обновляет поля {@code long}-палитры Tux Compose ({@code LX/0BKu}) обратимо при смене акцента
     * без перезапуска приложения.
     */
    public static void recolorComposePalette(Object palette) {
        if (palette == null) return;
        int chosen = colour();
        PaletteSnapshot snap = COMPOSE_PALETTE_CACHE.get(palette);
        if (snap == null) {
            snap = capturePaletteSnapshot(palette);
            if (snap == null) return;
            COMPOSE_PALETTE_CACHE.put(palette, snap);
        }
        if (snap.appliedAccent == chosen) return;

        synchronized (snap) {
            if (snap.appliedAccent == chosen) return;
            Field[] fields = snap.fields;
            long[] orig = snap.origValues;
            for (int i = 0; i < fields.length; i++) {
                long raw = orig[i];
                long target = raw;
                if (chosen != TIKTOK_PINK && raw != 0L && (raw & 0x3FL) == 0L) {
                    int argb = (int) (raw >>> 32);
                    int mapped = remapIfAccentFamily(argb, chosen, false);
                    if (mapped != argb) {
                        target = (((long) mapped) & 0xFFFFFFFFL) << 32;
                    }
                }
                try {
                    fields[i].setLong(palette, target);
                } catch (Throwable ignored) {
                }
            }
            snap.appliedAccent = chosen;
        }
    }

    private static PaletteSnapshot capturePaletteSnapshot(Object palette) {
        try {
            Field[] all = palette.getClass().getDeclaredFields();
            List<Field> longFields = new ArrayList<Field>();
            for (Field f : all) {
                if (f.getType() == long.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    longFields.add(f);
                }
            }
            if (longFields.isEmpty()) return null;
            Field[] fields = longFields.toArray(new Field[0]);
            long[] values = new long[fields.length];
            for (int i = 0; i < fields.length; i++) {
                values[i] = fields[i].getLong(palette);
            }
            return new PaletteSnapshot(fields, values);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // --------------------------------------------------- Ресурсы, ColorStateList & Drawable

    public static ColorStateList valueOf(int color) {
        return ColorStateList.valueOf(swap(color));
    }

    public static int getColor(Context context, int resId) {
        if (context == null) return 0;
        if (Boolean.TRUE.equals(IN_LOOKUP.get())) return context.getColor(resId);
        int raw = context.getColor(resId);
        return swap(raw);
    }

    public static int getColor(Resources res, int resId) {
        if (res == null) return 0;
        if (Boolean.TRUE.equals(IN_LOOKUP.get())) return res.getColor(resId);
        int raw = res.getColor(resId);
        return swap(raw);
    }

    public static int getColor(Resources res, int resId, Resources.Theme theme) {
        if (res == null) return 0;
        if (Boolean.TRUE.equals(IN_LOOKUP.get())) return res.getColor(resId, theme);
        int raw = res.getColor(resId, theme);
        return swap(raw);
    }

    public static int getColor(TypedArray array, int index, int defValue) {
        if (array == null) return defValue;
        int raw = array.getColor(index, defValue);
        return swap(raw);
    }

    public static ColorStateList getColorStateList(Context context, int resId) {
        if (context == null) return null;
        return swapStateList(context.getColorStateList(resId));
    }

    public static ColorStateList getColorStateList(Resources res, int resId) {
        if (res == null) return null;
        return swapStateList(res.getColorStateList(resId));
    }

    public static ColorStateList getColorStateList(Resources res, int resId, Resources.Theme theme) {
        if (res == null) return null;
        return swapStateList(res.getColorStateList(resId, theme));
    }

    public static ColorStateList getColorStateList(TypedArray array, int index) {
        if (array == null) return null;
        return swapStateList(array.getColorStateList(index));
    }

    public static int getCompatColor(Context context, int resId) {
        if (context == null) return 0;
        return swap(ContextCompat.getColor(context, resId));
    }

    public static ColorStateList getCompatColorStateList(Context context, int resId) {
        if (context == null) return null;
        return swapStateList(ContextCompat.getColorStateList(context, resId));
    }

    public static Drawable getCompatDrawable(Context context, int resId) {
        if (context == null) return null;
        return swapDrawable(ContextCompat.getDrawable(context, resId));
    }

    public static Drawable getDrawable(Resources res, int resId) {
        if (res == null) return null;
        return swapDrawable(res.getDrawable(resId));
    }

    public static Drawable getDrawable(Resources res, int resId, Resources.Theme theme) {
        if (res == null) return null;
        return swapDrawable(res.getDrawable(resId, theme));
    }

    public static Drawable getDrawable(Context context, int resId) {
        if (context == null) return null;
        return swapDrawable(context.getDrawable(resId));
    }

    public static ColorStateList swapStateList(ColorStateList list) {
        if (list == null) return null;
        int chosen = colour();
        if (chosen == TIKTOK_PINK) return list;

        if (!list.isStateful()) {
            int def = list.getDefaultColor();
            int mapped = swap(def);
            return mapped != def ? ColorStateList.valueOf(mapped) : list;
        }

        ensureCslFields();
        if (cslStateSpecsField != null && cslColorsField != null) {
            try {
                int[][] specs = (int[][]) cslStateSpecsField.get(list);
                int[] colors = (int[]) cslColorsField.get(list);
                if (specs != null && colors != null && specs.length == colors.length && colors.length > 0) {
                    boolean changed = false;
                    int[] swapped = new int[colors.length];
                    for (int i = 0; i < colors.length; i++) {
                        int orig = colors[i];
                        int m = swap(orig);
                        swapped[i] = m;
                        if (m != orig) changed = true;
                    }
                    return changed ? new ColorStateList(specs, swapped) : list;
                }
            } catch (Throwable ignored) {
            }
        }

        return swapStateListFallback(list);
    }

    private static void ensureCslFields() {
        if (cslFieldsResolved) return;
        cslFieldsResolved = true;
        try {
            Field specsF = ColorStateList.class.getDeclaredField("mStateSpecs");
            Field colorsF = ColorStateList.class.getDeclaredField("mColors");
            specsF.setAccessible(true);
            colorsF.setAccessible(true);
            cslStateSpecsField = specsF;
            cslColorsField = colorsF;
        } catch (Throwable ignored) {
        }
    }

    private static ColorStateList swapStateListFallback(ColorStateList list) {
        int def = list.getDefaultColor();
        int[][] probeSpecs = new int[][] {
            new int[] { -android.R.attr.state_enabled, android.R.attr.state_checked },
            new int[] { -android.R.attr.state_enabled },
            new int[] { android.R.attr.state_checked },
            new int[] { android.R.attr.state_selected },
            new int[] { android.R.attr.state_pressed },
            new int[] { android.R.attr.state_enabled },
            new int[0]
        };
        int[] outColors = new int[probeSpecs.length];
        boolean changed = false;
        for (int i = 0; i < probeSpecs.length; i++) {
            int orig = list.getColorForState(probeSpecs[i], def);
            int mapped = swap(orig);
            outColors[i] = mapped;
            if (mapped != orig) changed = true;
        }
        return changed ? new ColorStateList(probeSpecs, outColors) : list;
    }

    public static Drawable swapDrawable(Drawable drawable) {
        if (drawable == null) return null;
        int chosen = colour();
        if (chosen == TIKTOK_PINK) return drawable;
        return recolorDrawableInternal(drawable, 0);
    }

    private static Drawable recolorDrawableInternal(Drawable drawable, int depth) {
        if (drawable == null || depth > 6) return drawable;
        try {
            if (drawable instanceof ColorDrawable) {
                ColorDrawable cd = (ColorDrawable) drawable;
                int raw = cd.getColor();
                int mapped = swap(raw);
                if (mapped != raw) {
                    ColorDrawable mut = (ColorDrawable) cd.mutate();
                    mut.setColor(mapped);
                    return mut;
                }
                return drawable;
            }
            if (drawable instanceof GradientDrawable && Build.VERSION.SDK_INT >= 24) {
                GradientDrawable gd = (GradientDrawable) drawable;
                ColorStateList csl = gd.getColor();
                if (csl != null) {
                    ColorStateList swapped = swapStateList(csl);
                    if (swapped != csl) {
                        GradientDrawable mut = (GradientDrawable) gd.mutate();
                        mut.setColor(swapped);
                        return mut;
                    }
                }
                int[] cols = gd.getColors();
                if (cols != null && cols.length > 0) {
                    boolean changed = false;
                    int[] next = Arrays.copyOf(cols, cols.length);
                    for (int i = 0; i < next.length; i++) {
                        int m = swap(next[i]);
                        if (m != next[i]) {
                            next[i] = m;
                            changed = true;
                        }
                    }
                    if (changed) {
                        GradientDrawable mut = (GradientDrawable) gd.mutate();
                        mut.setColors(next);
                        return mut;
                    }
                }
                return drawable;
            }
            if (drawable instanceof ShapeDrawable) {
                ShapeDrawable sd = (ShapeDrawable) drawable;
                Paint p = sd.getPaint();
                if (p != null) {
                    int raw = p.getColor();
                    int mapped = swap(raw);
                    if (mapped != raw) {
                        ShapeDrawable mut = (ShapeDrawable) sd.mutate();
                        mut.getPaint().setColor(mapped);
                        return mut;
                    }
                }
                return drawable;
            }
            if (Build.VERSION.SDK_INT >= 23 && drawable instanceof DrawableWrapper) {
                DrawableWrapper dw = (DrawableWrapper) drawable.mutate();
                Drawable inner = dw.getDrawable();
                Drawable updated = recolorDrawableInternal(inner, depth + 1);
                if (updated != inner && updated != null) {
                    dw.setDrawable(updated);
                }
                return dw;
            }
            if (drawable instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) drawable.mutate();
                int count = ld.getNumberOfLayers();
                for (int i = 0; i < count; i++) {
                    Drawable child = ld.getDrawable(i);
                    Drawable updated = recolorDrawableInternal(child, depth + 1);
                    if (updated != child && updated != null) {
                        ld.setDrawable(i, updated);
                    }
                }
                return ld;
            }
            if (drawable instanceof DrawableContainer) {
                Drawable mut = drawable.mutate();
                Drawable.ConstantState cs = mut.getConstantState();
                if (cs instanceof DrawableContainer.DrawableContainerState) {
                    DrawableContainer.DrawableContainerState dcs =
                            (DrawableContainer.DrawableContainerState) cs;
                    Drawable[] children = dcs.getChildren();
                    int n = dcs.getChildCount();
                    for (int i = 0; i < n && children != null && i < children.length; i++) {
                        Drawable child = children[i];
                        Drawable updated = recolorDrawableInternal(child, depth + 1);
                        if (updated != child && updated != null) {
                            children[i] = updated;
                        }
                    }
                }
                Drawable current = mut.getCurrent();
                if (current != null && current != mut) {
                    recolorDrawableInternal(current, depth + 1);
                }
                return mut;
            }
        } catch (Throwable ignored) {
        }
        return drawable;
    }

    public static Drawable wrapColorDrawable(Drawable drawable) {
        return swapDrawable(drawable);
    }
}
