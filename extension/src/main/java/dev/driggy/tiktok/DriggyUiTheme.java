/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Единая расширяемая система тем Driggy («Стандартная» и «Material You»).
 * Все экраны, подэкраны, мастер настройки, диалоги, нижние шторки и уведомления
 * используют только этот слой без прямых обращений к отдельным стилям.
 */
final class DriggyUiTheme {

    private static final String TAG = "DriggyThemeLayer";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<WeakReference<Runnable>> THEME_LISTENERS =
            new CopyOnWriteArrayList<WeakReference<Runnable>>();

    interface ThemeProvider {
        Spec buildSpec(Context ctx, DriggyThemeSkin skin);
    }

    private static final Map<Integer, ThemeProvider> THEME_PROVIDERS =
            new LinkedHashMap<Integer, ThemeProvider>();

    static {
        registerTheme(DriggyConfig.THEME_BASE, new ThemeProvider() {
            @Override
            public Spec buildSpec(Context ctx, DriggyThemeSkin skin) {
                return Spec.buildStandard(skin, DriggyMd3.Palette.build(ctx, skin.dark, AccentHook.TIKTOK_PINK));
            }
        });
        registerTheme(DriggyConfig.THEME_MATERIAL_YOU, new ThemeProvider() {
            @Override
            public Spec buildSpec(Context ctx, DriggyThemeSkin skin) {
                return Spec.buildMaterialYou(skin, DriggyMd3.Palette.build(ctx, skin.dark, AccentHook.colour()));
            }
        });
    }

    static void registerTheme(int themeId, ThemeProvider provider) {
        if (provider != null) {
            THEME_PROVIDERS.put(Integer.valueOf(themeId), provider);
        }
    }

    static void addThemeListener(Runnable listener) {
        if (listener == null) return;
        for (WeakReference<Runnable> ref : THEME_LISTENERS) {
            if (ref.get() == listener) return;
        }
        THEME_LISTENERS.add(new WeakReference<Runnable>(listener));
    }

    static void removeThemeListener(Runnable listener) {
        if (listener == null) return;
        for (WeakReference<Runnable> ref : THEME_LISTENERS) {
            Runnable item = ref.get();
            if (item == null || item == listener) {
                THEME_LISTENERS.remove(ref);
            }
        }
    }

    static void notifyThemeChanged() {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                for (WeakReference<Runnable> ref : THEME_LISTENERS) {
                    Runnable listener = ref.get();
                    if (listener == null) {
                        THEME_LISTENERS.remove(ref);
                    } else {
                        try {
                            listener.run();
                        } catch (Throwable t) {
                            Log.w(TAG, "Ошибка обновления темы открытого экрана", t);
                        }
                    }
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            MAIN_HANDLER.post(task);
        }
    }

    enum BannerKind {
        INFO,
        WARNING,
        DANGER,
        SUCCESS
    }

    enum IconKind {
        FLAME,
        CLOCK,
        STICKER,
        CHECK,
        WARNING,
        GROUP,
        USER,
        LOG,
        REFRESH,
        STOP,
        LOCK,
        SEARCH,
        GLOBE,
        PALETTE,
        PLAY,
        FEED,
        INFO,
        SHIELD,
        DOWNLOAD,
        SPEED,
        HEART_OFF,
        MUTE,
        TIMER,
        CHAPTERS,
        EYE_OFF,
        CLIP_SHORT,
        REPOST,
        PHOTO,
        LIVE,
        LINK,
        COPY,
        MIC,
        SMILE,
        UID,
        BACK,
        DISGUISE,
        DELETE,
        PRIVACY,
        KEY,
        SLIDERS,
        OPEN_IN_NEW,
        CODE,
        STAR
    }

    interface ToggleListener {
        void onChanged(boolean checked);
    }

    interface DialogAction {
        /** @return true — закрыть диалог; false — оставить открытым. */
        boolean onClick(Dialog dialog);
    }

    interface TimePickedListener {
        void onTimePicked(int hour, int minute);
    }

    interface SearchListener {
        void onQueryChanged(String query);
    }

    static final class Spec {
        final boolean standard;
        final boolean dark;
        final DriggyMd3.Palette palette;

        final int accent;
        final int textAccent;
        final int onAccent;
        final int surface;
        final int card;
        final int cardAlt;
        final int divider;
        final int stroke;
        final int text;
        final int mutedText;
        final int subtleText;
        final int sectionHeaderColor;

        final int primaryContainer;
        final int onPrimaryContainer;
        final int secondaryContainer;
        final int onSecondaryContainer;

        final int infoBg;
        final int infoFg;
        final int infoStroke;
        final int warnBg;
        final int warnFg;
        final int warnStroke;
        final int dangerBg;
        final int dangerFg;
        final int dangerStroke;
        final int okBg;
        final int okFg;
        final int okStroke;

        final int cardRadiusDp;
        final int smallRadiusDp;
        final int buttonRadiusDp;
        final int groupOuterRadiusDp;
        final int groupInnerRadiusDp;
        final int rowGapDp;

        private Spec(
                boolean standard,
                boolean dark,
                DriggyMd3.Palette palette,
                int accent,
                int surface,
                int card,
                int cardAlt,
                int divider,
                int stroke,
                int text,
                int mutedText,
                int subtleText,
                int sectionHeaderColor,
                int primaryContainer,
                int onPrimaryContainer,
                int secondaryContainer,
                int onSecondaryContainer,
                int cardRadiusDp,
                int smallRadiusDp,
                int buttonRadiusDp,
                int groupOuterRadiusDp,
                int groupInnerRadiusDp,
                int rowGapDp
        ) {
            this.standard = standard;
            this.dark = dark;
            this.palette = palette;
            this.accent = accent;
            int adjAccent = DriggyMd3.ensureForegroundContrast(accent, card, 4.5f);
            this.textAccent = DriggyMd3.ensureForegroundContrast(adjAccent, surface, 4.5f);
            this.onAccent = DriggyThemeSkin.luminance(accent) > 0.56f ? 0xFF101317 : 0xFFFFFFFF;
            this.surface = surface;
            this.card = card;
            this.cardAlt = cardAlt;
            this.divider = divider;
            this.stroke = stroke;
            this.text = text;
            int safeMuted = DriggyMd3.ensureForegroundContrast(mutedText, card, 4.5f);
            this.mutedText = DriggyMd3.ensureForegroundContrast(safeMuted, surface, 4.5f);
            this.subtleText = DriggyMd3.ensureForegroundContrast(subtleText, card, 3.6f);
            this.sectionHeaderColor = DriggyMd3.ensureForegroundContrast(
                    DriggyMd3.ensureForegroundContrast(sectionHeaderColor, surface, 4.5f),
                    card,
                    4.5f
            );
            this.primaryContainer = primaryContainer;
            this.onPrimaryContainer = onPrimaryContainer;
            this.secondaryContainer = secondaryContainer;
            this.onSecondaryContainer = onSecondaryContainer;
            this.cardRadiusDp = cardRadiusDp;
            this.smallRadiusDp = smallRadiusDp;
            this.buttonRadiusDp = buttonRadiusDp;
            this.groupOuterRadiusDp = groupOuterRadiusDp;
            this.groupInnerRadiusDp = groupInnerRadiusDp;
            this.rowGapDp = rowGapDp;

            if (dark) {
                this.infoBg = standard ? 0xFF19222E : DriggyMd3.blend(card, 0xFF60A5FA, 0.18f);
                this.infoFg = DriggyMd3.ensureForegroundContrast(0xFFBFDBFE, this.infoBg, 4.5f);
                this.infoStroke = 0x4460A5FA;

                this.warnBg = standard ? 0xFF281F13 : DriggyMd3.blend(card, 0xFFF59E0B, 0.18f);
                this.warnFg = DriggyMd3.ensureForegroundContrast(0xFFFDE68A, this.warnBg, 4.5f);
                this.warnStroke = 0x48F59E0B;

                this.dangerBg = standard ? 0xFF2A1619 : DriggyMd3.blend(card, 0xFFEF4444, 0.20f);
                this.dangerFg = DriggyMd3.ensureForegroundContrast(0xFFFECACA, this.dangerBg, 4.5f);
                this.dangerStroke = 0x55EF4444;

                this.okBg = standard ? 0xFF14271D : DriggyMd3.blend(card, 0xFF22C55E, 0.18f);
                this.okFg = DriggyMd3.ensureForegroundContrast(0xFFBBF7D0, this.okBg, 4.5f);
                this.okStroke = 0x4822C55E;
            } else {
                this.infoBg = standard ? 0xFFEFF6FF : DriggyMd3.blend(surface, 0xFF2563EB, 0.10f);
                this.infoFg = DriggyMd3.ensureForegroundContrast(0xFF1E3A8A, this.infoBg, 4.5f);
                this.infoStroke = 0x332563EB;

                this.warnBg = standard ? 0xFFFFF7ED : DriggyMd3.blend(surface, 0xFFD97706, 0.11f);
                this.warnFg = DriggyMd3.ensureForegroundContrast(0xFF78350F, this.warnBg, 4.5f);
                this.warnStroke = 0x3CD97706;

                this.dangerBg = standard ? 0xFFFEF2F2 : DriggyMd3.blend(surface, 0xFFDC2626, 0.11f);
                this.dangerFg = DriggyMd3.ensureForegroundContrast(0xFF7F1D1D, this.dangerBg, 4.5f);
                this.dangerStroke = 0x44DC2626;

                this.okBg = standard ? 0xFFF0FDF4 : DriggyMd3.blend(surface, 0xFF16A34A, 0.10f);
                this.okFg = DriggyMd3.ensureForegroundContrast(0xFF14532D, this.okBg, 4.5f);
                this.okStroke = 0x3616A34A;
            }
        }

        static Spec buildStandard(DriggyThemeSkin skin, DriggyMd3.Palette palette) {
            boolean dark = skin.dark;
            int accent = AccentHook.TIKTOK_PINK;
            int cardAlt = dark
                    ? DriggyMd3.blend(skin.card, 0xFFFFFFFF, 0.07f)
                    : DriggyMd3.blend(skin.card, 0xFF000000, 0.04f);
            int divider = dark ? 0xFF2A2B31 : 0xFFEAECEF;
            int primContainer = DriggyMd3.blend(skin.card, accent, dark ? 0.24f : 0.12f);
            int onPrimContainer = dark ? 0xFFF7F8FA : DriggyMd3.blend(accent, 0xFF0F1115, 0.45f);
            return new Spec(
                    true,
                    dark,
                    palette,
                    accent,
                    skin.page,
                    skin.card,
                    cardAlt,
                    divider,
                    skin.stroke,
                    skin.text,
                    skin.mutedText,
                    DriggyMd3.applyAlpha(skin.mutedText, 0.85f),
                    skin.mutedText,
                    primContainer,
                    onPrimContainer,
                    cardAlt,
                    skin.text,
                    12,
                    8,
                    8,
                    12,
                    0,
                    0
            );
        }

        static Spec buildMaterialYou(DriggyThemeSkin skin, DriggyMd3.Palette palette) {
            return new Spec(
                    false,
                    skin.dark,
                    palette,
                    palette.primary,
                    palette.surface,
                    palette.surfaceContainerLow,
                    palette.surfaceContainer,
                    0,
                    palette.outlineVariant,
                    palette.onSurface,
                    palette.onSurfaceVariant,
                    DriggyMd3.applyAlpha(palette.onSurfaceVariant, 0.86f),
                    palette.primary,
                    palette.primaryContainer,
                    palette.onPrimaryContainer,
                    palette.secondaryContainer,
                    palette.onSecondaryContainer,
                    22,
                    14,
                    999,
                    22,
                    6,
                    3
            );
        }
    }

    private DriggyUiTheme() {}

    static Spec resolve(Context ctx) {
        Context safeCtx = ctx != null ? ctx : AppContext.get();
        DriggyThemeSkin skin = DriggyThemeSkin.remembered(safeCtx);
        int mode = DriggyConfig.uiThemeMode();
        ThemeProvider provider = THEME_PROVIDERS.get(Integer.valueOf(mode));
        if (provider == null) {
            provider = THEME_PROVIDERS.get(Integer.valueOf(DriggyConfig.THEME_BASE));
        }
        if (provider == null) {
            return Spec.buildStandard(skin, DriggyMd3.Palette.build(safeCtx, skin.dark, AccentHook.TIKTOK_PINK));
        }
        return provider.buildSpec(safeCtx, skin);
    }

    static Spec resolveForPreview(Context ctx, int themeMode) {
        Context safeCtx = ctx != null ? ctx : AppContext.get();
        DriggyThemeSkin skin = DriggyThemeSkin.remembered(safeCtx);
        if (themeMode == DriggyConfig.THEME_MATERIAL_YOU) {
            DriggyMd3.Palette pal = DriggyMd3.Palette.buildForMode(
                    safeCtx, skin.dark, AccentHook.materialYouSeedForPreview(), true, DriggyConfig.amoledDark());
            return Spec.buildMaterialYou(skin, pal);
        }
        DriggyMd3.Palette stdPal = DriggyMd3.Palette.buildForMode(
                safeCtx, skin.dark, AccentHook.TIKTOK_PINK, false, false);
        return Spec.buildStandard(skin, stdPal);
    }

    static void applySelectedFont(Context ctx, View root) {
        if (root == null) return;
        try {
            DriggyFontManager.FontPair fp = DriggyFontManager.resolveFontPair(ctx);
            DriggyFontManager.applyToViewTree(root, fp);
        } catch (Throwable ignored) {
        }
    }

    static void attachFavoriteLongPress(
            final View target,
            final String settingTitle,
            final String settingId,
            final Runnable afterToggle
    ) {
        if (target == null || settingId == null || settingId.trim().isEmpty()) return;
        final String cleanId = settingId.trim();
        target.setLongClickable(true);
        target.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                try {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                } catch (Throwable ignored) {
                }
                boolean added = DriggyConfig.toggleFavoriteSetting(cleanId);
                String name = (settingTitle != null && !settingTitle.trim().isEmpty())
                        ? ("«" + settingTitle.trim() + "» ") : "Настройка ";
                showSnackbar(v.getContext(),
                        added ? (name + "добавлена в избранное") : (name + "убрана из избранного"));
                if (afterToggle != null) {
                    afterToggle.run();
                }
                return true;
            }
        });
    }

    static int dp(Context ctx, int value) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
        return Math.max(0, Math.round(value * d));
    }

    static float dpF(Context ctx, float value) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
        return value * d;
    }

    static void configureSystemBars(Activity activity, Spec spec) {
        if (activity == null || spec == null) return;
        Window window = activity.getWindow();
        if (window == null) return;
        window.setStatusBarColor(spec.surface);
        window.setNavigationBarColor(spec.surface);
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = window.getDecorView();
            int vis = decor.getSystemUiVisibility();
            if (!spec.dark) {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    vis &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(vis);
        }
    }

    static String resolveTikTokVersion(Context ctx) {
        if (ctx == null) return "?";
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null && pi.versionName != null) return pi.versionName;
        } catch (Throwable ignored) {
        }
        return "?";
    }

    /**
     * Обёртка экрана: для «Стандартной» — компактная шапка в стиле TikTok,
     * для «Material You» — большая сворачивающаяся шапка + адаптивная ширина контента.
     */
    static FrameLayout buildScreenScaffold(
            Activity activity,
            Spec spec,
            String title,
            boolean showBack,
            View.OnClickListener backClick,
            View topTrailingView,
            boolean useLargeCollapsibleHeader,
            LinearLayout contentBody,
            int initialScrollY,
            ScrollView[] scrollOut
    ) {
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(spec.surface);
        root.setFitsSystemWindows(true);

        LinearLayout shell = new LinearLayout(activity);
        shell.setOrientation(LinearLayout.VERTICAL);

        final TextView compactTitle = new TextView(activity);
        final TextView largeTitle = new TextView(activity);
        final LinearLayout largeHeaderWrap = new LinearLayout(activity);
        final View hairline = new View(activity);

        // Верхняя панель инструментов (48dp+ кнопка назад)
        LinearLayout toolbar = new LinearLayout(activity);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setMinimumHeight(dp(activity, 52));
        toolbar.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 12), dp(activity, 4));
        toolbar.setBackgroundColor(spec.surface);

        if (showBack) {
            FrameLayout backSlot = new FrameLayout(activity);
            backSlot.setMinimumWidth(dp(activity, 48));
            backSlot.setMinimumHeight(dp(activity, 48));
            if (!spec.standard) {
                GradientDrawable bbBg = new GradientDrawable();
                bbBg.setColor(spec.cardAlt);
                bbBg.setShape(GradientDrawable.OVAL);
                backSlot.setBackground(bbBg);
            }
            View arrow = makeIconBadge(activity, spec, IconKind.BACK, Color.TRANSPARENT, spec.text, 22);
            FrameLayout.LayoutParams aLp = new FrameLayout.LayoutParams(dp(activity, 22), dp(activity, 22));
            aLp.gravity = Gravity.CENTER;
            backSlot.addView(arrow, aLp);
            if (backClick != null) backSlot.setOnClickListener(backClick);
            DriggyMd3.attachPressMotion(backSlot);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48));
            bLp.rightMargin = dp(activity, 4);
            toolbar.addView(backSlot, bLp);
        } else {
            View leadSpace = new View(activity);
            toolbar.addView(leadSpace, new LinearLayout.LayoutParams(dp(activity, 8), 1));
        }

        compactTitle.setText(title);
        compactTitle.setTextColor(spec.text);
        compactTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.standard ? 18.5f : 20f);
        compactTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        compactTitle.setSingleLine(true);
        compactTitle.setEllipsize(TextUtils.TruncateAt.END);
        compactTitle.setAlpha((!spec.standard && useLargeCollapsibleHeader) ? 0f : 1f);
        if (spec.standard && showBack) {
            compactTitle.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        }
        toolbar.addView(compactTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (topTrailingView != null) {
            toolbar.addView(topTrailingView);
        }
        shell.addView(toolbar);

        hairline.setBackgroundColor(spec.standard ? spec.divider : spec.stroke);
        hairline.setAlpha(spec.standard ? 1f : 0f);
        shell.addView(hairline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(activity, 1))));

        // Скролл с опциональным сворачивающимся крупным заголовком для Material You
        LinearLayout scrollContent = new LinearLayout(activity);
        scrollContent.setOrientation(LinearLayout.VERTICAL);
        scrollContent.setGravity(Gravity.CENTER_HORIZONTAL);

        int maxContentW = dp(activity, 600);
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int targetW = Math.min(screenW, maxContentW);

        LinearLayout adaptiveCol = new LinearLayout(activity);
        adaptiveCol.setOrientation(LinearLayout.VERTICAL);
        adaptiveCol.setPadding(dp(activity, 16), dp(activity, 4), dp(activity, 16), dp(activity, 28));

        if (!spec.standard && useLargeCollapsibleHeader) {
            largeHeaderWrap.setOrientation(LinearLayout.VERTICAL);
            largeHeaderWrap.setPadding(dp(activity, 4), dp(activity, 2), dp(activity, 4), dp(activity, 10));
            largeTitle.setText(title);
            largeTitle.setTextColor(spec.text);
            largeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f);
            largeTitle.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            largeHeaderWrap.addView(largeTitle);
            adaptiveCol.addView(largeHeaderWrap);
        }

        adaptiveCol.addView(contentBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollContent.addView(adaptiveCol, new LinearLayout.LayoutParams(
                targetW, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(scrollContent, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (scrollOut != null && scrollOut.length > 0) {
            scrollOut[0] = scroll;
        }

        if (!spec.standard && useLargeCollapsibleHeader) {
            final float collapseRangePx = Math.max(1f, dpF(activity, 44f));
            scroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                    float t = Math.max(0f, Math.min(1f, scrollY / collapseRangePx));
                    largeTitle.setAlpha(Math.max(0f, 1f - t * 1.35f));
                    largeTitle.setTranslationY(-t * collapseRangePx * 0.25f);
                    compactTitle.setAlpha(Math.max(0f, Math.min(1f, (t - 0.35f) / 0.65f)));
                    hairline.setAlpha(t * 0.45f);
                }
            });
        }

        final View highlightTarget = (initialScrollY == 0) ? findFirstHighlightedView(contentBody) : null;
        if (initialScrollY > 0) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, initialScrollY);
                }
            });
        } else if (highlightTarget != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scrollToChildView(scroll, scrollContent, highlightTarget, dp(activity, 88));
                }
            });
        }

        shell.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applySelectedFont(activity, root);
        return root;
    }

    private static View findFirstHighlightedView(View root) {
        if (root == null) return null;
        if (Boolean.TRUE.equals(root.getTag(0x4452484C))) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findFirstHighlightedView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void scrollToChildView(ScrollView scroll, ViewGroup rootContainer, View target, int topPaddingPx) {
        if (scroll == null || rootContainer == null || target == null) return;
        try {
            int y = 0;
            View cur = target;
            while (cur != null && cur != rootContainer) {
                y += cur.getTop();
                Object p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
            if (cur != rootContainer) return;
            int desired = Math.max(0, y - topPaddingPx);
            int maxScroll = Math.max(0, rootContainer.getHeight() - scroll.getHeight());
            if (desired > maxScroll) desired = maxScroll;
            scroll.smoothScrollTo(0, desired);
        } catch (Throwable ignored) {
        }
    }

    static TextView makeSectionHeader(Context ctx, Spec spec, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(spec.sectionHeaderColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.standard ? 13f : 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(ctx, 4), dp(ctx, 12), dp(ctx, 4), dp(ctx, 6));
        return tv;
    }

    static TextView makePageLead(Context ctx, Spec spec, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(spec.mutedText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setLineSpacing(dp(ctx, 2), 1.0f);
        tv.setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 4), dp(ctx, 8));
        return tv;
    }

    static LinearLayout makeCard(Context ctx, Spec spec, int padHDp, int padVDp) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(ctx, padHDp), dp(ctx, padVDp), dp(ctx, padHDp), dp(ctx, padVDp));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(spec.card);
        bg.setCornerRadius(dp(ctx, spec.cardRadiusDp));
        if (spec.standard && (spec.stroke >>> 24) != 0) {
            bg.setStroke(Math.max(1, dp(ctx, 1)), spec.stroke);
        }
        card.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 8);
        card.setLayoutParams(lp);
        return card;
    }

    static LinearLayout makeSearchField(
            Context ctx,
            Spec spec,
            String hint,
            String initialQuery,
            final SearchListener listener
    ) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinimumHeight(dp(ctx, 46));
        box.setPadding(dp(ctx, 14), dp(ctx, 2), dp(ctx, 8), dp(ctx, 2));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(spec.standard ? spec.card : spec.cardAlt);
        bg.setCornerRadius(dp(ctx, spec.standard ? 10 : 999));
        if (spec.standard) {
            bg.setStroke(Math.max(1, dp(ctx, 1)), spec.stroke);
        }
        box.setBackground(bg);

        View icon = makeIconBadge(ctx, spec, IconKind.SEARCH, Color.TRANSPARENT, spec.mutedText, 20);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20));
        icLp.rightMargin = dp(ctx, 10);
        box.addView(icon, icLp);

        final EditText et = new EditText(ctx);
        et.setHint(hint);
        if (initialQuery != null) {
            et.setText(initialQuery);
            et.setSelection(initialQuery.length());
        }
        et.setTextColor(spec.text);
        et.setHintTextColor(spec.mutedText);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        et.setSingleLine(true);
        et.setEllipsize(TextUtils.TruncateAt.END);
        et.setBackground(null);
        et.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        box.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView clearBtn = new TextView(ctx);
        clearBtn.setText("×");
        clearBtn.setTextColor(spec.mutedText);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setMinimumWidth(dp(ctx, 40));
        clearBtn.setMinimumHeight(dp(ctx, 40));
        clearBtn.setVisibility((initialQuery != null && !initialQuery.isEmpty()) ? View.VISIBLE : View.GONE);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                et.setText("");
            }
        });
        box.addView(clearBtn);

        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (listener != null) listener.onQueryChanged(q);
            }
        });

        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(ctx, 4);
        bLp.bottomMargin = dp(ctx, 8);
        box.setLayoutParams(bLp);
        return box;
    }

    /**
     * Группирует готовые строки в контейнер: в «Стандартной» — единая панель с разделителями,
     * в «Material You» — тональные разделённые карточки Pixel Settings.
     */
    static void addGroupedRows(Context ctx, Spec spec, LinearLayout parent, List<View> rows) {
        if (rows == null || rows.isEmpty()) return;
        if (spec.standard) {
            LinearLayout container = new LinearLayout(ctx);
            container.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(spec.card);
            bg.setCornerRadius(dp(ctx, spec.groupOuterRadiusDp));
            container.setBackground(bg);
            container.setClipToOutline(true);

            for (int i = 0; i < rows.size(); i++) {
                View r = rows.get(i);
                boolean hl = Boolean.TRUE.equals(r.getTag(0x4452484C));
                Drawable baseBg = new ColorDrawable(
                        hl ? DriggyMd3.blend(spec.card, spec.accent, spec.dark ? 0.16f : 0.10f) : Color.TRANSPARENT);
                if (r.isClickable()) {
                    r.setBackground(wrapWithRowRipple(ctx, spec, baseBg, new ColorDrawable(Color.WHITE)));
                } else {
                    r.setBackground(baseBg);
                }
                container.addView(r, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (i < rows.size() - 1) {
                    View div = new View(ctx);
                    div.setBackgroundColor(spec.divider);
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 1)));
                    dLp.leftMargin = dp(ctx, 46);
                    container.addView(div, dLp);
                }
            }
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = dp(ctx, 8);
            parent.addView(container, cLp);
            return;
        }

        int count = rows.size();
        for (int i = 0; i < count; i++) {
            View r = rows.get(i);
            Object hlObj = r.getTag(0x4452484C); // "DRHL" highlight tag
            boolean hl = Boolean.TRUE.equals(hlObj);
            GradientDrawable rowBg = makeGroupedRowBackground(ctx, spec, i, count, hl);
            if (r.isClickable()) {
                GradientDrawable mask = makeGroupedRowBackground(ctx, spec, i, count, false);
                mask.setColor(Color.WHITE);
                r.setBackground(wrapWithRowRipple(ctx, spec, rowBg, mask));
            } else {
                r.setBackground(rowBg);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = (i == count - 1) ? dp(ctx, 8) : dp(ctx, spec.rowGapDp);
            parent.addView(r, rLp);
        }
    }

    static LinearLayout makeBanner(
            Context ctx,
            Spec spec,
            BannerKind kind,
            String title,
            String body
    ) {
        int bgColor;
        int fgColor;
        int strokeColor;
        switch (kind) {
            case DANGER:
                bgColor = spec.dangerBg;
                fgColor = spec.dangerFg;
                strokeColor = spec.dangerStroke;
                break;
            case WARNING:
                bgColor = spec.warnBg;
                fgColor = spec.warnFg;
                strokeColor = spec.warnStroke;
                break;
            case SUCCESS:
                bgColor = spec.okBg;
                fgColor = spec.okFg;
                strokeColor = spec.okStroke;
                break;
            case INFO:
            default:
                bgColor = spec.infoBg;
                fgColor = spec.infoFg;
                strokeColor = spec.infoStroke;
                break;
        }

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));

        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(ctx, spec.standard ? 10 : 18));
        if ((strokeColor >>> 24) != 0) {
            gd.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        }
        box.setBackground(gd);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 8);
        box.setLayoutParams(lp);

        if (title != null && !title.trim().isEmpty()) {
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title.trim());
            tvTitle.setTextColor(fgColor);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            box.addView(tvTitle);
        }
        if (body != null && !body.trim().isEmpty()) {
            TextView tvBody = new TextView(ctx);
            tvBody.setText(body.trim());
            tvBody.setTextColor(spec.standard ? fgColor : DriggyMd3.blend(fgColor, spec.text, 0.20f));
            tvBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f);
            tvBody.setLineSpacing(dp(ctx, 2), 1.0f);
            if (title != null && !title.trim().isEmpty()) {
                tvBody.setPadding(0, dp(ctx, 3), 0, 0);
            }
            box.addView(tvBody);
        }
        return box;
    }

    static GradientDrawable makeGroupedRowBackground(
            Context ctx,
            Spec spec,
            int index,
            int count,
            boolean highlighted
    ) {
        int fill = highlighted ? spec.primaryContainer : spec.card;
        int stroke = 0;
        float d = ctx.getResources().getDisplayMetrics().density;
        return DriggyMd3.groupedCardDrawable(
                index,
                count,
                fill,
                stroke,
                d,
                spec.groupOuterRadiusDp,
                spec.groupInnerRadiusDp
        );
    }

    static Drawable wrapWithRowRipple(Context ctx, Spec spec, Drawable content, Drawable mask) {
        int rippleColor = DriggyMd3.applyAlpha(spec.text, spec.dark ? 0.12f : 0.08f);
        return DriggyMd3.makeRippleDrawable(content, mask, rippleColor);
    }

    static Drawable makeGroupedRowRippleBackground(
            Context ctx,
            Spec spec,
            int index,
            int count,
            boolean highlighted
    ) {
        GradientDrawable content = makeGroupedRowBackground(ctx, spec, index, count, highlighted);
        GradientDrawable mask = makeGroupedRowBackground(ctx, spec, index, count, false);
        mask.setColor(Color.WHITE);
        return wrapWithRowRipple(ctx, spec, content, mask);
    }
    /**
     * Иконка элемента: в «Стандартной» — линейная иконка без фона;
     * в «Material You» — единый тональный круг 36dp (secondaryContainer / onSecondaryContainer).
     */
    static View makeIconBadge(
            Context ctx,
            Spec spec,
            IconKind kind,
            int bgColor,
            int fgColor,
            int sizeDp
    ) {
        return new ThemeGlyphView(ctx, spec, kind, bgColor, fgColor, sizeDp);
    }

    static View makeRowIcon(Context ctx, Spec spec, IconKind kind) {
        if (spec.standard) {
            return makeIconBadge(ctx, spec, kind, Color.TRANSPARENT, spec.mutedText, 22);
        }
        return makeIconBadge(ctx, spec, kind, spec.secondaryContainer, spec.onSecondaryContainer, 36);
    }

    static View makeChevron(Context ctx, Spec spec) {
        return new ChevronView(ctx, spec.mutedText);
    }

    static TextView makePrimaryButton(
            Context ctx,
            Spec spec,
            String label,
            View.OnClickListener listener
    ) {
        if (!spec.standard) {
            return DriggyMd3.makeFilledButton(ctx, spec.palette, label, listener);
        }
        return makeStyledButton(ctx, spec, label, spec.accent, spec.onAccent, 0, listener);
    }

    static TextView makeTonalButton(
            Context ctx,
            Spec spec,
            String label,
            View.OnClickListener listener
    ) {
        if (!spec.standard) {
            return DriggyMd3.makeTonalButton(ctx, spec.palette, label, listener);
        }
        return makeStyledButton(ctx, spec, label, spec.cardAlt, spec.text, spec.stroke, listener);
    }

    static TextView makeDangerButton(
            Context ctx,
            Spec spec,
            String label,
            View.OnClickListener listener
    ) {
        return makeStyledButton(ctx, spec, label, spec.dangerBg, spec.dangerFg, spec.dangerStroke, listener);
    }

    static TextView makeTextButton(
            Context ctx,
            Spec spec,
            String label,
            View.OnClickListener listener
    ) {
        if (!spec.standard) {
            return DriggyMd3.makeTextButton(ctx, spec.palette, label, listener);
        }
        return makeStyledButton(ctx, spec, label, Color.TRANSPARENT, spec.textAccent, 0, listener);
    }

    private static TextView makeStyledButton(
            Context ctx,
            Spec spec,
            String label,
            int bgColor,
            int fgColor,
            int strokeColor,
            View.OnClickListener listener
    ) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(false);
        btn.setMaxLines(2);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setMinHeight(dp(ctx, 48));
        btn.setMinimumWidth(dp(ctx, 64));
        btn.setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10));

        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(ctx, spec.buttonRadiusDp));
        if ((strokeColor >>> 24) != 0) {
            gd.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(ctx, spec.buttonRadiusDp));
        int rippleColor = DriggyMd3.applyAlpha((bgColor >>> 24) != 0 ? fgColor : spec.text, 0.14f);
        btn.setBackground(DriggyMd3.makeRippleDrawable(gd, mask, rippleColor));
        if (listener != null) btn.setOnClickListener(listener);
        DriggyMd3.attachPressMotion(btn);
        return btn;
    }

    static TextView makeTagPill(Context ctx, Spec spec, String text, int bgColor, int fgColor) {
        TextView tag = new TextView(ctx);
        tag.setText(text);
        tag.setTextColor(fgColor);
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tag.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tag.setSingleLine(true);
        tag.setEllipsize(TextUtils.TruncateAt.END);
        tag.setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(ctx, spec.standard ? 6 : 999));
        tag.setBackground(gd);
        return tag;
    }

    static View makeToggle(
            Context ctx,
            Spec spec,
            boolean initialChecked,
            final ToggleListener listener
    ) {
        if (!spec.standard) {
            DriggyMd3.M3SwitchView sw = new DriggyMd3.M3SwitchView(ctx, spec.palette, initialChecked);
            if (listener != null) {
                sw.setOnCheckedChangeListener(new DriggyMd3.M3SwitchView.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(DriggyMd3.M3SwitchView view, boolean isChecked) {
                        listener.onChanged(isChecked);
                    }
                });
            }
            return sw;
        }
        return new StandardSwitchView(ctx, spec, initialChecked, listener);
    }

    static void setToggleChecked(View toggleView, boolean checked, boolean animate) {
        if (toggleView instanceof DriggyMd3.M3SwitchView) {
            ((DriggyMd3.M3SwitchView) toggleView).setChecked(checked, animate);
        } else if (toggleView instanceof StandardSwitchView) {
            ((StandardSwitchView) toggleView).setChecked(checked, animate);
        }
    }

    static View makeCheckBox(
            Context ctx,
            Spec spec,
            boolean checked,
            final ToggleListener listener
    ) {
        return new CheckBoxControlView(ctx, spec, checked, listener);
    }

    static EditText makeInputField(Context ctx, Spec spec, String hint, String value) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        if (value != null) et.setText(value);
        et.setTextColor(spec.text);
        et.setHintTextColor(spec.mutedText);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setMinimumHeight(dp(ctx, 48));
        et.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(spec.cardAlt);
        gd.setCornerRadius(dp(ctx, spec.standard ? 8 : 14));
        gd.setStroke(Math.max(1, dp(ctx, 1)), spec.stroke);
        et.setBackground(gd);
        return et;
    }

    static LinearLayout makeSegmentedChoice(
            final Context ctx,
            final Spec spec,
            String[] labels,
            int selectedIdx,
            final ToggleChoiceListener onSelect
    ) {
        final LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        GradientDrawable segBg = new GradientDrawable();
        segBg.setColor(spec.cardAlt);
        segBg.setCornerRadius(dp(ctx, spec.standard ? 10 : 999));
        seg.setBackground(segBg);

        final TextView[] pills = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean sel = (i == selectedIdx);
            TextView tv = new TextView(ctx);
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setMinHeight(dp(ctx, 48));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setTextColor(sel ? spec.onAccent : spec.mutedText);
            tv.setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8));
            if (sel) {
                GradientDrawable pill = new GradientDrawable();
                pill.setColor(spec.accent);
                pill.setCornerRadius(dp(ctx, spec.standard ? 8 : 999));
                tv.setBackground(pill);
            }
            pills[i] = tv;
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (int k = 0; k < pills.length; k++) {
                        boolean active = (k == idx);
                        pills[k].setTextColor(active ? spec.onAccent : spec.mutedText);
                        if (active) {
                            GradientDrawable pill = new GradientDrawable();
                            pill.setColor(spec.accent);
                            pill.setCornerRadius(dp(ctx, spec.standard ? 8 : 999));
                            pills[k].setBackground(pill);
                        } else {
                            pills[k].setBackground(null);
                        }
                    }
                    if (onSelect != null) onSelect.onSelected(idx);
                }
            });
            DriggyMd3.attachPressMotion(tv);
            seg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return seg;
    }

    interface ToggleChoiceListener {
        void onSelected(int index);
    }

    interface BeforeToggleCheck {
        boolean allowToggle(boolean targetChecked);
    }

    static LinearLayout makeNavRow(
            final Context ctx,
            final Spec spec,
            IconKind icon,
            final String title,
            String subtitle,
            String rightValue,
            final String unavailableReason,
            boolean highlighted,
            final View.OnClickListener onClick
    ) {
        final boolean unavailable = unavailableReason != null && !unavailableReason.trim().isEmpty();
        LinearLayout row = baseRowContainer(ctx, spec, highlighted, unavailable);

        addRowLeadingIcon(ctx, spec, row, icon, unavailable);
        addRowTexts(ctx, spec, row, title, unavailable
                ? ("Не работает в этой версии TikTok (" + resolveTikTokVersion(ctx) + ")")
                : subtitle, unavailable);

        if (unavailable) {
            TextView unavailPill = makeTagPill(ctx, spec, "Недоступно", spec.cardAlt, spec.mutedText);
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.rightMargin = dp(ctx, 6);
            row.addView(unavailPill, uLp);
        } else if (rightValue != null && !rightValue.trim().isEmpty()) {
            TextView valTv = new TextView(ctx);
            valTv.setText(rightValue.trim());
            valTv.setTextColor(spec.mutedText);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            valTv.setSingleLine(true);
            valTv.setMaxWidth(dp(ctx, 132));
            valTv.setGravity(Gravity.END);
            valTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.rightMargin = dp(ctx, 6);
            row.addView(valTv, vLp);
        }

        if (unavailable || onClick != null) {
            row.addView(makeChevron(ctx, spec));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (unavailable) {
                        showUnavailableFeatureDialog(ctx, spec, title);
                    } else {
                        onClick.onClick(v);
                    }
                }
            });
        }
        return row;
    }

    static LinearLayout makeInfoRow(
            final Context ctx,
            final Spec spec,
            IconKind icon,
            String title,
            String subtitle,
            String pillText,
            boolean highlighted,
            final View.OnClickListener onClick
    ) {
        LinearLayout row = baseRowContainer(ctx, spec, highlighted, false);
        addRowLeadingIcon(ctx, spec, row, icon, false);
        addRowTexts(ctx, spec, row, title, subtitle, false);
        if (pillText != null && !pillText.trim().isEmpty()) {
            TextView pill = makeTagPill(ctx, spec, pillText.trim(), spec.cardAlt, spec.mutedText);
            row.addView(pill);
        }
        if (onClick != null) {
            row.setOnClickListener(onClick);
        }
        return row;
    }

    static LinearLayout makeToggleRow(
            final Context ctx,
            final Spec spec,
            IconKind icon,
            final String title,
            String subtitle,
            boolean initialChecked,
            final String unavailableReason,
            boolean highlighted,
            final BeforeToggleCheck beforeToggle,
            final ToggleListener onChanged
    ) {
        final boolean unavailable = unavailableReason != null && !unavailableReason.trim().isEmpty();
        LinearLayout row = baseRowContainer(ctx, spec, highlighted, unavailable);

        addRowLeadingIcon(ctx, spec, row, icon, unavailable);
        addRowTexts(ctx, spec, row, title, unavailable
                ? ("Не работает в этой версии TikTok (" + resolveTikTokVersion(ctx) + ")")
                : subtitle, unavailable);

        final View[] switchRef = new View[1];
        final boolean[] suppress = new boolean[]{false};
        final boolean[] current = new boolean[]{!unavailable && initialChecked};

        View toggle = makeToggle(ctx, spec, current[0], new ToggleListener() {
            @Override
            public void onChanged(boolean checked) {
                if (suppress[0]) return;
                if (unavailable) {
                    suppress[0] = true;
                    setToggleChecked(switchRef[0], false, false);
                    suppress[0] = false;
                    showUnavailableFeatureDialog(ctx, spec, title);
                    return;
                }
                if (beforeToggle != null && !beforeToggle.allowToggle(checked)) {
                    suppress[0] = true;
                    setToggleChecked(switchRef[0], current[0], true);
                    suppress[0] = false;
                    return;
                }
                current[0] = checked;
                if (onChanged != null) onChanged.onChanged(checked);
            }
        });
        switchRef[0] = toggle;
        toggle.setContentDescription(title);
        if (unavailable) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.55f);
        }
        row.addView(toggle);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (unavailable) {
                    showUnavailableFeatureDialog(ctx, spec, title);
                } else {
                    setToggleChecked(switchRef[0], !current[0], true);
                }
            }
        });
        return row;
    }

    static LinearLayout makeActionRow(
            final Context ctx,
            final Spec spec,
            IconKind icon,
            final String title,
            String subtitle,
            String actionLabel,
            boolean danger,
            final String unavailableReason,
            boolean highlighted,
            final View.OnClickListener onClick
    ) {
        final boolean unavailable = unavailableReason != null && !unavailableReason.trim().isEmpty();
        LinearLayout row = baseRowContainer(ctx, spec, highlighted, unavailable);

        addRowLeadingIcon(ctx, spec, row, icon, unavailable);
        addRowTexts(ctx, spec, row, title, unavailable
                ? ("Не работает в этой версии TikTok (" + resolveTikTokVersion(ctx) + ")")
                : subtitle, unavailable);

        if (unavailable) {
            TextView pill = makeTagPill(ctx, spec, "Недоступно", spec.cardAlt, spec.mutedText);
            row.addView(pill);
        } else if (actionLabel != null && !actionLabel.isEmpty()) {
            TextView pill = makeTagPill(
                    ctx,
                    spec,
                    actionLabel,
                    danger ? spec.dangerBg : spec.primaryContainer,
                    danger ? spec.dangerFg : spec.onPrimaryContainer
            );
            pill.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
            row.addView(pill);
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (unavailable) {
                    showUnavailableFeatureDialog(ctx, spec, title);
                } else if (onClick != null) {
                    onClick.onClick(v);
                }
            }
        });
        return row;
    }

    static void showUnavailableFeatureDialog(Context ctx, Spec spec, String featureTitle) {
        String ver = resolveTikTokVersion(ctx);
        showDialog(
                ctx,
                spec,
                makeIconBadge(ctx, spec, IconKind.INFO, spec.warnBg, spec.warnFg, spec.standard ? 28 : 42),
                featureTitle,
                "Эта функция пока не работает в вашей версии TikTok (" + ver
                        + "). Мы обновим Driggy, когда сможем её поддержать.",
                null,
                "Понятно",
                null,
                null,
                null
        );
    }

    private static LinearLayout baseRowContainer(Context ctx, Spec spec, boolean highlighted, boolean unavailable) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 50));
        row.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        if (highlighted) {
            row.setTag(0x4452484C, Boolean.TRUE);
        }
        return row;
    }

    private static void addRowLeadingIcon(
            Context ctx,
            Spec spec,
            LinearLayout row,
            IconKind icon,
            boolean unavailable
    ) {
        if (icon == null) return;
        View badge;
        if (spec.standard) {
            badge = makeIconBadge(ctx, spec, icon, Color.TRANSPARENT,
                    unavailable ? spec.subtleText : spec.mutedText, 22);
        } else {
            badge = makeIconBadge(ctx, spec, icon,
                    unavailable ? spec.cardAlt : spec.secondaryContainer,
                    unavailable ? spec.mutedText : spec.onSecondaryContainer, 36);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(ctx, spec.standard ? 22 : 36), dp(ctx, spec.standard ? 22 : 36));
        lp.rightMargin = dp(ctx, 12);
        row.addView(badge, lp);
    }

    private static void addRowTexts(
            Context ctx,
            Spec spec,
            LinearLayout row,
            String title,
            String subtitle,
            boolean unavailable
    ) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(ctx, 6);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextColor(unavailable ? DriggyMd3.blend(spec.text, spec.mutedText, 0.45f) : spec.text);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (Build.VERSION.SDK_INT >= 23) {
            tvTitle.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        }
        col.addView(tvTitle);

        if (subtitle != null && !subtitle.trim().isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(subtitle.trim());
            tvSub.setTextColor(spec.mutedText);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tvSub.setLineSpacing(dp(ctx, 1), 1.0f);
            tvSub.setPadding(0, dp(ctx, 2), 0, 0);
            if (Build.VERSION.SDK_INT >= 23) {
                tvSub.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            }
            col.addView(tvSub);
        }
        row.addView(col, colLp);
    }

    interface ThemePickedListener {
        void onThemePicked(int themeMode);
    }

    static LinearLayout makeThemePreviewSelector(
            Context ctx,
            Spec spec,
            final ThemePickedListener listener
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int activeMode = DriggyConfig.uiThemeMode();

        row.addView(buildThemePreviewTile(
                ctx, spec, false, activeMode == DriggyConfig.THEME_BASE,
                "Стандартная", "Как в TikTok",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (listener != null) listener.onThemePicked(DriggyConfig.THEME_BASE);
                    }
                }
        ), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View gap = new View(ctx);
        row.addView(gap, new LinearLayout.LayoutParams(dp(ctx, 8), 1));

        row.addView(buildThemePreviewTile(
                ctx, spec, true, activeMode == DriggyConfig.THEME_MATERIAL_YOU,
                "Material You", "Цвета обоев",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (listener != null) listener.onThemePicked(DriggyConfig.THEME_MATERIAL_YOU);
                    }
                }
        ), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private static View buildThemePreviewTile(
            Context ctx,
            Spec spec,
            boolean m3Preview,
            boolean selected,
            String titleText,
            String subText,
            View.OnClickListener listener
    ) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(ctx, 7), dp(ctx, 7), dp(ctx, 7), dp(ctx, 9));

        GradientDrawable tileBg = new GradientDrawable();
        tileBg.setColor(selected ? spec.primaryContainer : spec.card);
        tileBg.setCornerRadius(dp(ctx, m3Preview ? 20 : 12));
        tileBg.setStroke(selected ? dp(ctx, 2) : Math.max(1, dp(ctx, 1)),
                selected ? spec.accent : spec.stroke);
        tile.setBackground(tileBg);

        int previewAccent = m3Preview ? AccentHook.materialYouSeedForPreview() : AccentHook.TIKTOK_PINK;
        tile.addView(new ThemeMockupMiniView(ctx, spec.dark, m3Preview, previewAccent),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 108)));

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(ctx, 2), dp(ctx, 7), dp(ctx, 2), 0);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(selected ? spec.onPrimaryContainer : spec.text);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (Build.VERSION.SDK_INT >= 26) {
            tvTitle.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        titleRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            View chk = makeIconBadge(ctx, spec, IconKind.CHECK, spec.accent, spec.onAccent, 18);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18));
            cLp.leftMargin = dp(ctx, 4);
            titleRow.addView(chk, cLp);
        }
        tile.addView(titleRow);

        TextView tvSub = new TextView(ctx);
        tvSub.setText(subText);
        tvSub.setTextColor(selected ? DriggyMd3.applyAlpha(spec.onPrimaryContainer, 0.86f) : spec.mutedText);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        tvSub.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), 0);
        tile.addView(tvSub);

        tile.setOnClickListener(listener);
        tile.setFocusable(true);
        tile.setSelected(selected);
        tile.setContentDescription(titleText);
        DriggyMd3.attachPressMotion(tile);
        return tile;
    }

    private static final class ThemeMockupMiniView extends View {
        private final boolean dark;
        private final boolean m3Preview;
        private final int accent;
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        ThemeMockupMiniView(Context ctx, boolean dark, boolean m3Preview, int accent) {
            super(ctx);
            this.dark = dark;
            this.m3Preview = m3Preview;
            this.accent = 0xFF000000 | accent;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float pad = Math.max(5f * d, w * 0.055f);
            float headerH = Math.max(20f * d, h * 0.24f);
            float rowGap = m3Preview ? Math.max(3f * d, h * 0.045f) : Math.max(1f, d);
            float rowH = Math.max(18f * d, (h - headerH - pad * 2f - rowGap) / 2f);
            int bgColor = m3Preview ? (dark ? 0xFF131A16 : 0xFFF1F6F1)
                    : (dark ? 0xFF090909 : 0xFFF9F9F9);
            int cardColor = m3Preview ? (dark ? 0xFF263129 : 0xFFFFFFFF)
                    : (dark ? 0xFF1F1F1F : 0xFFFFFFFF);
            int textColor = dark ? 0xFFF4F4F4 : 0xFF1B1E1B;
            int muted = dark ? 0xFFB4BDB5 : 0xFF5F6861;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(bgColor);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, 12f * d, 12f * d, paint);

            float headerCenterY = pad + headerH * 0.44f;
            float headerArrowX = pad + 3f * d;
            float arrowArm = Math.min(5f * d, headerH * 0.20f);
            paint.setColor(textColor);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1.2f * d, arrowArm * 0.34f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawLine(headerArrowX + arrowArm, headerCenterY - arrowArm * 0.85f,
                    headerArrowX, headerCenterY, paint);
            canvas.drawLine(headerArrowX, headerCenterY,
                    headerArrowX + arrowArm, headerCenterY + arrowArm * 0.85f, paint);
            paint.setStyle(Paint.Style.FILL);

            textPaint.setColor(textColor);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            float headerTextSize = Math.min(headerH * 0.50f, w * 0.088f);
            textPaint.setTextSize(headerTextSize);
            float headerTextX = headerArrowX + arrowArm + Math.max(5f * d, w * 0.04f);
            CharSequence headerText = TextUtils.ellipsize("Driggy", textPaint,
                    Math.max(8f * d, w - headerTextX - pad), TextUtils.TruncateAt.END);
            Paint.FontMetrics hFm = textPaint.getFontMetrics();
            float headerBaseline = headerCenterY - (hFm.ascent + hFm.descent) / 2f;
            canvas.drawText(headerText, 0, headerText.length(), headerTextX, headerBaseline, textPaint);

            float rowTextSize = Math.min(rowH * 0.34f, w * 0.068f);
            float iconR = Math.min(rowH * 0.32f, 10f * d);
            float innerPad = Math.max(5f * d, w * 0.042f);
            float iconCenterX = pad + innerPad + iconR;
            float labelStartX = iconCenterX + iconR + Math.max(4f * d, w * 0.032f);

            for (int r = 0; r < 2; r++) {
                float top = headerH + pad * 0.7f + r * (rowH + rowGap);
                float centerY = top + rowH / 2f;
                paint.setColor(cardColor);
                rect.set(pad, top, w - pad, top + rowH);
                canvas.drawRoundRect(rect, (m3Preview ? 11f : 4f) * d,
                        (m3Preview ? 11f : 4f) * d, paint);

                paint.setColor(m3Preview ? DriggyMd3.blend(cardColor, accent, 0.22f) : cardColor);
                canvas.drawCircle(iconCenterX, centerY, iconR, paint);
                paint.setColor(m3Preview ? accent : muted);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.1f * d, iconR * 0.17f));
                float g = iconR * 0.50f;
                if (r == 0) {
                    rect.set(iconCenterX - g, centerY - g * 1.1f, iconCenterX + g, centerY + g * 1.0f);
                    canvas.drawRoundRect(rect, g * 0.4f, g * 0.4f, paint);
                    canvas.drawLine(iconCenterX - g * 0.4f, centerY, iconCenterX, centerY + g * 0.4f, paint);
                    canvas.drawLine(iconCenterX, centerY + g * 0.4f, iconCenterX + g * 0.65f, centerY - g * 0.45f, paint);
                } else {
                    canvas.drawCircle(iconCenterX, centerY, g, paint);
                    canvas.drawLine(iconCenterX - g, centerY, iconCenterX + g, centerY, paint);
                    canvas.drawLine(iconCenterX, centerY - g, iconCenterX, centerY + g, paint);
                }
                paint.setStyle(Paint.Style.FILL);

                float trailLeft;
                if (r == 0) {
                    float swH = Math.min(rowH * 0.46f, 12f * d);
                    float swW = swH * 1.85f;
                    float swRight = w - pad - innerPad;
                    trailLeft = swRight - swW;
                    paint.setColor(accent);
                    rect.set(trailLeft, centerY - swH / 2f, swRight, centerY + swH / 2f);
                    canvas.drawRoundRect(rect, swH / 2f, swH / 2f, paint);
                    paint.setColor(0xFFFFFFFF);
                    float thumbR = swH * 0.36f;
                    canvas.drawCircle(swRight - swH * 0.50f, centerY, thumbR, paint);
                } else {
                    paint.setColor(muted);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1.2f * d, iconR * 0.18f));
                    float chevH = Math.min(rowH * 0.22f, 4.5f * d);
                    float chevRight = w - pad - innerPad;
                    trailLeft = chevRight - chevH * 1.1f;
                    canvas.drawLine(trailLeft, centerY - chevH, chevRight, centerY, paint);
                    canvas.drawLine(chevRight, centerY, trailLeft, centerY + chevH, paint);
                    paint.setStyle(Paint.Style.FILL);
                }

                textPaint.setColor(textColor);
                textPaint.setTextSize(rowTextSize);
                float availW = Math.max(8f * d, trailLeft - labelStartX - innerPad * 0.5f);
                String rawLabel = r == 0 ? "Реклама" : "Регион";
                CharSequence rowLabel = TextUtils.ellipsize(rawLabel, textPaint, availW, TextUtils.TruncateAt.END);
                Paint.FontMetrics rFm = textPaint.getFontMetrics();
                float rowBaseline = centerY - (rFm.ascent + rFm.descent) / 2f;
                canvas.drawText(rowLabel, 0, rowLabel.length(), labelStartX, rowBaseline, textPaint);
            }
        }
    }

    static LinearLayout makeProgressBar(Context ctx, Spec spec, int current, int max, String statusText) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);

        TextView label = new TextView(ctx);
        label.setText(statusText);
        label.setTextColor(spec.text);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setPadding(0, 0, 0, dp(ctx, 6));
        wrap.addView(label);

        float ratio = max <= 0 ? 0f : Math.max(0.03f, Math.min(1f, current / (float) max));
        ProportionalBarView bar = new ProportionalBarView(ctx, spec, ratio);
        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 8)));
        return wrap;
    }

    static void showConsentDialog(
            Context ctx,
            IconKind icon,
            String title,
            String bodyText,
            final Runnable onAllow,
            final Runnable onDeny
    ) {
        Spec spec = resolve(ctx);
        View hdr = makeIconBadge(
                ctx,
                spec,
                icon != null ? icon : IconKind.PRIVACY,
                spec.standard ? Color.TRANSPARENT : spec.primaryContainer,
                spec.standard ? spec.accent : spec.onPrimaryContainer,
                spec.standard ? 30 : 44
        );
        showDialog(
                ctx,
                spec,
                hdr,
                title,
                bodyText,
                null,
                "Разрешить",
                new DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        if (onAllow != null) onAllow.run();
                        return true;
                    }
                },
                "Не сейчас",
                new DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        if (onDeny != null) onDeny.run();
                        return true;
                    }
                }
        );
    }

    static Dialog showDialog(
            Context ctx,
            Spec spec,
            View headerView,
            String title,
            String message,
            View customBody,
            String primaryLabel,
            final DialogAction primaryAction,
            String secondaryLabel,
            final DialogAction secondaryAction
    ) {
        Spec activeSpec = spec != null ? spec : resolve(ctx);
        if (!activeSpec.standard) {
            return DriggyMd3.showM3Dialog(
                    ctx,
                    activeSpec.palette,
                    headerView,
                    title,
                    message,
                    customBody,
                    primaryLabel,
                    primaryAction == null ? null : new DriggyMd3.OnDialogClickListener() {
                        @Override
                        public boolean onClick(Dialog dialog) {
                            return primaryAction.onClick(dialog);
                        }
                    },
                    secondaryLabel,
                    secondaryAction == null ? null : new DriggyMd3.OnDialogClickListener() {
                        @Override
                        public boolean onClick(Dialog dialog) {
                            return secondaryAction.onClick(dialog);
                        }
                    }
            );
        }
        return showStandardDialog(
                ctx, activeSpec, headerView, title, message, customBody,
                primaryLabel, primaryAction, secondaryLabel, secondaryAction
        );
    }

    static Dialog showBottomSheet(Context ctx, Spec spec, String title, View body) {
        Spec activeSpec = spec != null ? spec : resolve(ctx);
        if (!activeSpec.standard) {
            return DriggyMd3.showM3BottomSheet(ctx, activeSpec.palette, title, body);
        }
        return showStandardSheet(ctx, activeSpec, title, body);
    }

    static void showSnackbar(Context ctx, String message) {
        DriggyMd3.showOverlaySnackbar(ctx, message, null, null);
    }

    static void showSnackbarWithAction(Context ctx, String message, String actionLabel, Runnable action) {
        DriggyMd3.showOverlaySnackbar(ctx, message, actionLabel, action);
    }

    static void showNativeTimePicker(
            Context ctx,
            Spec spec,
            int initialHour,
            int initialMinute,
            final TimePickedListener listener
    ) {
        if (ctx == null) return;
        Spec activeSpec = spec != null ? spec : resolve(ctx);
        int h = Math.max(0, Math.min(23, initialHour));
        int m = Math.max(0, Math.min(59, initialMinute));
        try {
            int themeRes = activeSpec.dark
                    ? android.R.style.Theme_Material_Dialog_Alert
                    : android.R.style.Theme_Material_Light_Dialog_Alert;
            android.app.TimePickerDialog dialog = new android.app.TimePickerDialog(
                    ctx,
                    themeRes,
                    new android.app.TimePickerDialog.OnTimeSetListener() {
                        @Override
                        public void onTimeSet(android.widget.TimePicker view, int hourOfDay, int minute) {
                            if (listener != null) listener.onTimePicked(hourOfDay, minute);
                        }
                    },
                    h,
                    m,
                    true
            );
            dialog.show();
            try {
                android.widget.Button pos = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                android.widget.Button neg = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
                if (pos != null) {
                    pos.setText("Готово");
                    pos.setTextColor(activeSpec.textAccent);
                }
                if (neg != null) {
                    neg.setText("Отмена");
                    neg.setTextColor(activeSpec.mutedText);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось открыть системные часы, запасное окно", t);
            showTimePickerSheet(ctx, activeSpec, h, m, listener);
        }
    }

    static void showTimePickerSheet(
            final Context ctx,
            final Spec spec,
            int initialHour,
            int initialMinute,
            final TimePickedListener listener
    ) {
        final int[] hourRef = new int[]{Math.max(0, Math.min(23, initialHour))};
        final int[] minRef = new int[]{Math.max(0, Math.min(59, initialMinute))};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView preview = new TextView(ctx);
        preview.setTextColor(spec.text);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        preview.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        preview.setGravity(Gravity.CENTER);
        preview.setPadding(0, dp(ctx, 4), 0, dp(ctx, 12));
        body.addView(preview);

        final Runnable updateText = new Runnable() {
            @Override
            public void run() {
                preview.setText(String.format(Locale.US, "%02d:%02d", hourRef[0], minRef[0]));
            }
        };
        updateText.run();

        LinearLayout controls = new LinearLayout(ctx);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, 0, 0, dp(ctx, 12));

        controls.addView(makeTimeStepColumn(ctx, spec, "Часы", new Runnable() {
            @Override
            public void run() {
                hourRef[0] = (hourRef[0] + 1) % 24;
                updateText.run();
            }
        }, new Runnable() {
            @Override
            public void run() {
                hourRef[0] = (hourRef[0] + 23) % 24;
                updateText.run();
            }
        }));

        TextView colon = new TextView(ctx);
        colon.setText(":");
        colon.setTextColor(spec.mutedText);
        colon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        colon.setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0);
        controls.addView(colon);

        controls.addView(makeTimeStepColumn(ctx, spec, "Минуты", new Runnable() {
            @Override
            public void run() {
                minRef[0] = (minRef[0] + 5) % 60;
                updateText.run();
            }
        }, new Runnable() {
            @Override
            public void run() {
                minRef[0] = (minRef[0] + 55) % 60;
                updateText.run();
            }
        }));
        body.addView(controls);

        final Dialog[] sheetRef = new Dialog[1];
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);

        TextView cancel = makeTonalButton(ctx, spec, "Отмена", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sheetRef[0] != null) sheetRef[0].dismiss();
            }
        });
        TextView save = makePrimaryButton(ctx, spec, "Сохранить", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onTimePicked(hourRef[0], minRef[0]);
                if (sheetRef[0] != null) sheetRef[0].dismiss();
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = dp(ctx, 8);
        actions.addView(cancel);
        actions.addView(save, sLp);
        body.addView(actions);

        sheetRef[0] = showBottomSheet(ctx, spec, "Время отправки", body);
    }

    private static LinearLayout makeTimeStepColumn(
            Context ctx,
            Spec spec,
            String caption,
            final Runnable onPlus,
            final Runnable onMinus
    ) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView plus = makeTonalButton(ctx, spec, "+", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPlus.run();
            }
        });
        plus.setMinimumWidth(dp(ctx, 76));

        TextView lbl = new TextView(ctx);
        lbl.setText(caption);
        lbl.setTextColor(spec.mutedText);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lbl.setPadding(0, dp(ctx, 6), 0, dp(ctx, 6));

        TextView minus = makeTonalButton(ctx, spec, "−", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onMinus.run();
            }
        });
        minus.setMinimumWidth(dp(ctx, 76));

        col.addView(plus);
        col.addView(lbl);
        col.addView(minus);
        return col;
    }

    private static Dialog showStandardDialog(
            Context ctx,
            Spec spec,
            View headerView,
            String title,
            String message,
            View customBody,
            String primaryLabel,
            final DialogAction primaryAction,
            String secondaryLabel,
            final DialogAction secondaryAction
    ) {
        try {
            Activity host = DriggyMd3.findActivity(ctx);
            Context dCtx = host != null ? host : ctx;
            final Dialog dialog = new Dialog(dCtx);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);

            int screenW = dCtx.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(dp(dCtx, 360), Math.max(dp(dCtx, 280), screenW - dp(dCtx, 36)));

            LinearLayout card = new LinearLayout(dCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(dCtx, 20), dp(dCtx, 20), dp(dCtx, 20), dp(dCtx, 16));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(spec.card);
            bg.setCornerRadius(dp(dCtx, 14));
            bg.setStroke(Math.max(1, dp(dCtx, 1)), spec.stroke);
            card.setBackground(bg);

            if (headerView != null) {
                LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hLp.gravity = Gravity.CENTER_HORIZONTAL;
                hLp.bottomMargin = dp(dCtx, 10);
                card.addView(headerView, hLp);
            }
            if (title != null && !title.trim().isEmpty()) {
                TextView tvT = new TextView(dCtx);
                tvT.setText(title);
                tvT.setTextColor(spec.text);
                tvT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
                tvT.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                card.addView(tvT);
            }
            boolean hasBody = (message != null && !message.trim().isEmpty()) || customBody != null;
            if (hasBody) {
                LinearLayout bodyStack = new LinearLayout(dCtx);
                bodyStack.setOrientation(LinearLayout.VERTICAL);
                if (message != null && !message.trim().isEmpty()) {
                    TextView tvM = new TextView(dCtx);
                    tvM.setText(message);
                    tvM.setTextColor(spec.mutedText);
                    tvM.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    tvM.setLineSpacing(dp(dCtx, 2), 1.0f);
                    tvM.setPadding(0, dp(dCtx, 8), 0, 0);
                    if (Build.VERSION.SDK_INT >= 23) {
                        tvM.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
                    }
                    bodyStack.addView(tvM);
                }
                if (customBody != null) {
                    if (customBody.getParent() instanceof ViewGroup) {
                        ((ViewGroup) customBody.getParent()).removeView(customBody);
                    }
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    bLp.topMargin = dp(dCtx, 12);
                    bodyStack.addView(customBody, bLp);
                }
                int screenH = dCtx.getResources().getDisplayMetrics().heightPixels;
                final int maxBodyH = Math.max(dp(dCtx, 180), Math.round(screenH * 0.56f));
                ScrollView scroller = new ScrollView(dCtx) {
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
                scroller.setFillViewport(false);
                scroller.setVerticalScrollBarEnabled(false);
                scroller.addView(bodyStack, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                card.addView(scroller, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            LinearLayout bar = new LinearLayout(dCtx);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.END);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            barLp.topMargin = dp(dCtx, 16);

            if (secondaryLabel != null && !secondaryLabel.trim().isEmpty()) {
                TextView secBtn = makeTonalButton(dCtx, spec, secondaryLabel, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean close = secondaryAction == null || secondaryAction.onClick(dialog);
                        if (close && dialog.isShowing()) dialog.dismiss();
                    }
                });
                bar.addView(secBtn);
            }
            if (primaryLabel != null && !primaryLabel.trim().isEmpty()) {
                TextView priBtn = makePrimaryButton(dCtx, spec, primaryLabel, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean close = primaryAction == null || primaryAction.onClick(dialog);
                        if (close && dialog.isShowing()) dialog.dismiss();
                    }
                });
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pLp.leftMargin = dp(dCtx, 8);
                bar.addView(priBtn, pLp);
            }
            card.addView(bar, barLp);

            attachDialogDismissKeyboardCleanup(dialog);
            applySelectedFont(dCtx, card);
            dialog.setContentView(card, new ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));
            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setGravity(Gravity.CENTER);
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams wlp = w.getAttributes();
                wlp.width = width;
                wlp.dimAmount = 0.52f;
                w.setAttributes(wlp);
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            return dialog;
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка диалога стандартной темы", t);
            return null;
        }
    }

    private static Dialog showStandardSheet(Context ctx, Spec spec, String title, View body) {
        try {
            Activity host = DriggyMd3.findActivity(ctx);
            Context dCtx = host != null ? host : ctx;
            final Dialog dialog = new Dialog(dCtx);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);

            LinearLayout root = new LinearLayout(dCtx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(dCtx, 18), dp(dCtx, 10), dp(dCtx, 18), dp(dCtx, 18));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(spec.card);
            float r = dp(dCtx, 16);
            bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            bg.setStroke(Math.max(1, dp(dCtx, 1)), spec.stroke);
            root.setBackground(bg);

            View handle = new View(dCtx);
            GradientDrawable hBg = new GradientDrawable();
            hBg.setColor(spec.stroke);
            hBg.setCornerRadius(dp(dCtx, 999));
            handle.setBackground(hBg);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(dCtx, 36), dp(dCtx, 4));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            hLp.bottomMargin = dp(dCtx, 12);
            root.addView(handle, hLp);

            if (title != null && !title.trim().isEmpty()) {
                TextView tvTitle = new TextView(dCtx);
                tvTitle.setText(title);
                tvTitle.setTextColor(spec.text);
                tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tvTitle.setPadding(0, 0, 0, dp(dCtx, 10));
                root.addView(tvTitle);
            }

            final int maxH = Math.round(dCtx.getResources().getDisplayMetrics().heightPixels * 0.72f);
            ScrollView scroller = new ScrollView(dCtx) {
                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    int hSize = MeasureSpec.getSize(heightMeasureSpec);
                    int capped = maxH > 0 ? Math.min(hSize > 0 ? hSize : maxH, maxH) : hSize;
                    int nextSpec = capped > 0
                            ? MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST)
                            : heightMeasureSpec;
                    super.onMeasure(widthMeasureSpec, nextSpec);
                }
            };
            scroller.setVerticalScrollBarEnabled(false);
            scroller.addView(body, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(scroller, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            attachDialogDismissKeyboardCleanup(dialog);
            applySelectedFont(dCtx, root);
            int width = dCtx.getResources().getDisplayMetrics().widthPixels;
            dialog.setContentView(root, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setGravity(Gravity.BOTTOM);
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams wlp = w.getAttributes();
                wlp.width = width;
                wlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                wlp.dimAmount = 0.50f;
                w.setAttributes(wlp);
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            return dialog;
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка шторки стандартной темы", t);
            return null;
        }
    }

    private static final class StandardSwitchView extends View {
        private boolean checked;
        private float progress;
        private final Spec spec;
        private final ToggleListener listener;
        private ValueAnimator anim;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        StandardSwitchView(Context ctx, Spec spec, boolean initialChecked, ToggleListener listener) {
            super(ctx);
            this.spec = spec;
            this.checked = initialChecked;
            this.progress = initialChecked ? 1f : 0f;
            this.listener = listener;
            setClickable(true);
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setChecked(!checked, true);
                }
            });
        }

        void setChecked(boolean value, boolean animate) {
            if (this.checked == value) return;
            this.checked = value;
            if (listener != null) listener.onChanged(value);
            if (this.checked != value) return;
            float target = value ? 1f : 0f;
            if (!animate) {
                if (anim != null) anim.cancel();
                progress = target;
                invalidate();
                return;
            }
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(progress, target);
            anim.setDuration(150L);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    progress = ((Float) animation.getAnimatedValue()).floatValue();
                    invalidate();
                }
            });
            anim.start();
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(checked);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            float d = getResources().getDisplayMetrics().density;
            setMeasuredDimension(
                    resolveSize(Math.round(46 * d), wSpec),
                    resolveSize(Math.round(28 * d), hSpec)
            );
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float h = getHeight();
            rect.set(d, d, w - d, h - d);
            float r = (h - 2f * d) / 2f;

            int offTrack = spec.dark ? 0xFF3A3D45 : 0xFFD4D7DD;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(DriggyMd3.blend(offTrack, spec.accent, progress));
            canvas.drawRoundRect(rect, r, r, paint);

            float thumbR = (h - 6f * d) / 2f;
            float minX = 3f * d + thumbR;
            float maxX = w - 3f * d - thumbR;
            float cx = minX + (maxX - minX) * progress;
            paint.setColor(0xFFFFFFFF);
            canvas.drawCircle(cx, h / 2f, thumbR, paint);
        }
    }

    private static final class CheckBoxControlView extends View {
        private boolean checked;
        private final Spec spec;
        private final ToggleListener listener;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path checkPath = new Path();

        CheckBoxControlView(Context ctx, Spec spec, boolean checked, ToggleListener listener) {
            super(ctx);
            this.spec = spec;
            this.checked = checked;
            this.listener = listener;
            setClickable(true);
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setChecked(!CheckBoxControlView.this.checked);
                }
            });
        }

        void setChecked(boolean value) {
            if (this.checked == value) return;
            this.checked = value;
            invalidate();
            if (listener != null) listener.onChanged(value);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int px = dp(getContext(), 48);
            setMeasuredDimension(resolveSize(px, wSpec), resolveSize(px, hSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float box = 20f * d;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            rect.set(cx - box / 2f, cy - box / 2f, cx + box / 2f, cy + box / 2f);
            float r = (spec.standard ? 4f : 6f) * d;

            if (checked) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(spec.accent);
                canvas.drawRoundRect(rect, r, r, paint);

                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.2f * d);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setColor(spec.onAccent);
                checkPath.reset();
                checkPath.moveTo(cx - 5f * d, cy + 0.5f * d);
                checkPath.lineTo(cx - 1.2f * d, cy + 4.3f * d);
                checkPath.lineTo(cx + 5.2f * d, cy - 3.8f * d);
                canvas.drawPath(checkPath, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f * d);
                paint.setColor(spec.mutedText);
                canvas.drawRoundRect(rect, r, r, paint);
            }
        }
    }

    private static final class ChevronView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        ChevronView(Context ctx, int color) {
            super(ctx);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int px = dp(getContext(), 18);
            setMeasuredDimension(resolveSize(px, wSpec), resolveSize(px, hSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            paint.setStrokeWidth(1.9f * d);
            float cx = w * 0.52f;
            float cy = h * 0.50f;
            float dx = 3.6f * d;
            float dy = 5.4f * d;
            path.reset();
            path.moveTo(cx - dx, cy - dy);
            path.lineTo(cx + dx, cy);
            path.lineTo(cx - dx, cy + dy);
            canvas.drawPath(path, paint);
        }
    }

    /**
     * Иконка темы: круглый тональный бейдж 40dp в Material You, либо чистая линейная иконка в Стандартной.
     */
    private static final class ThemeGlyphView extends View {
        private final Spec spec;
        private final IconKind kind;
        private final int bgColor;
        private final int fgColor;
        private final int sizeDp;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ThemeGlyphView(Context ctx, Spec spec, IconKind kind, int bgColor, int fgColor, int sizeDp) {
            super(ctx);
            this.spec = spec;
            this.kind = kind;
            this.bgColor = bgColor;
            this.fgColor = fgColor;
            this.sizeDp = sizeDp;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int px = dp(getContext(), sizeDp);
            setMeasuredDimension(resolveSize(px, wSpec), resolveSize(px, hSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float rad = Math.min(w, h) * 0.50f;

            paint.reset();
            paint.setAntiAlias(true);
            if (!spec.standard && (bgColor >>> 24) != 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(bgColor);
                canvas.drawCircle(cx, cy, rad, paint);
            } else if (spec.standard && (bgColor >>> 24) != 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(bgColor);
                float r = Math.min(w, h) * 0.28f;
                canvas.drawRoundRect(new RectF(0, 0, w, h), r, r, paint);
            }

            float glyphRadius = (spec.standard || (bgColor >>> 24) == 0)
                    ? Math.min(w, h) * 0.42f
                    : Math.min(w, h) * 0.25f;
            DriggyMd3.drawGlyph(canvas, mapGlyph(kind), cx, cy, glyphRadius, fgColor, paint);
        }

        private static DriggyMd3.GlyphKind mapGlyph(IconKind kind) {
            switch (kind) {
                case FLAME: return DriggyMd3.GlyphKind.FLAME;
                case CLOCK: return DriggyMd3.GlyphKind.TIMER;
                case STICKER: return DriggyMd3.GlyphKind.SMILE;
                case CHECK: return DriggyMd3.GlyphKind.CHECK;
                case LOCK: return DriggyMd3.GlyphKind.LOCK;
                case REFRESH: return DriggyMd3.GlyphKind.REFRESH;
                case GROUP: return DriggyMd3.GlyphKind.FEED;
                case EYE_OFF: return DriggyMd3.GlyphKind.EYE_OFF;
                case STOP: return DriggyMd3.GlyphKind.EYE_OFF;
                case LOG: return DriggyMd3.GlyphKind.INFO;
                case WARNING: return DriggyMd3.GlyphKind.SHIELD;
                case SEARCH: return DriggyMd3.GlyphKind.SEARCH;
                case GLOBE: return DriggyMd3.GlyphKind.GLOBE;
                case PALETTE: return DriggyMd3.GlyphKind.PALETTE;
                case PLAY: return DriggyMd3.GlyphKind.PLAY;
                case FEED: return DriggyMd3.GlyphKind.FEED;
                case INFO: return DriggyMd3.GlyphKind.INFO;
                case SHIELD: return DriggyMd3.GlyphKind.SHIELD;
                case DOWNLOAD: return DriggyMd3.GlyphKind.DOWNLOAD;
                case SPEED: return DriggyMd3.GlyphKind.SPEED;
                case HEART_OFF: return DriggyMd3.GlyphKind.HEART_OFF;
                case MUTE: return DriggyMd3.GlyphKind.MUTE;
                case TIMER: return DriggyMd3.GlyphKind.TIMER;
                case CHAPTERS: return DriggyMd3.GlyphKind.CHAPTERS;
                case CLIP_SHORT: return DriggyMd3.GlyphKind.CLIP_SHORT;
                case REPOST: return DriggyMd3.GlyphKind.REPOST;
                case PHOTO: return DriggyMd3.GlyphKind.PHOTO;
                case LIVE: return DriggyMd3.GlyphKind.LIVE;
                case LINK: return DriggyMd3.GlyphKind.LINK;
                case COPY: return DriggyMd3.GlyphKind.COPY;
                case MIC: return DriggyMd3.GlyphKind.MIC;
                case SMILE: return DriggyMd3.GlyphKind.SMILE;
                case BACK: return DriggyMd3.GlyphKind.BACK;
                case DISGUISE: return DriggyMd3.GlyphKind.DISGUISE;
                case DELETE: return DriggyMd3.GlyphKind.DELETE;
                case PRIVACY: return DriggyMd3.GlyphKind.PRIVACY;
                case KEY: return DriggyMd3.GlyphKind.KEY;
                case SLIDERS: return DriggyMd3.GlyphKind.SLIDERS;
                case OPEN_IN_NEW: return DriggyMd3.GlyphKind.OPEN_IN_NEW;
                case CODE: return DriggyMd3.GlyphKind.CODE;
                case STAR: return DriggyMd3.GlyphKind.STAR;
                case USER:
                case UID:
                default: return DriggyMd3.GlyphKind.UID;
            }
        }
    }

    private static final class ProportionalBarView extends View {
        private final Spec spec;
        private final float ratio;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        ProportionalBarView(Context ctx, Spec spec, float ratio) {
            super(ctx);
            this.spec = spec;
            this.ratio = ratio;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(spec.cardAlt);
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, paint);

            float fillW = Math.max(h, w * ratio);
            paint.setColor(spec.accent);
            rect.set(0f, 0f, Math.min(w, fillW), h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }

    static void attachDialogDismissKeyboardCleanup(final Dialog dialog) {
        if (dialog == null) return;
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                DriggyMd3.hideSoftInput(dialog);
            }
        });
    }

    static Object registerPredictiveBack(final Activity activity, final Runnable onBack) {
        if (activity == null || onBack == null || Build.VERSION.SDK_INT < 33) return null;
        try {
            android.window.OnBackInvokedCallback callback = new android.window.OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    onBack.run();
                }
            };
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    callback
            );
            return callback;
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось зарегистрировать обратный жест", t);
            return null;
        }
    }

    static void unregisterPredictiveBack(final Activity activity, Object token) {
        if (activity == null || !(token instanceof android.window.OnBackInvokedCallback)
                || Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (android.window.OnBackInvokedCallback) token
            );
        } catch (Throwable ignored) {
        }
    }

    private static final int UPDATE_BANNER_TAG_KEY = 0x44525550; // "DRUP"

    static void showUpdateBanner(
            final Activity activity,
            final String latestVersion,
            final String releaseUrl,
            final View.OnClickListener onOpenClick,
            final View.OnClickListener onLaterClick
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    View contentView = activity.findViewById(android.R.id.content);
                    if (!(contentView instanceof FrameLayout)) return;
                    final FrameLayout hostFrame = (FrameLayout) contentView;
                    for (int i = hostFrame.getChildCount() - 1; i >= 0; i--) {
                        View c = hostFrame.getChildAt(i);
                        if (Integer.valueOf(UPDATE_BANNER_TAG_KEY).equals(c.getTag())) {
                            hostFrame.removeViewAt(i);
                        }
                    }

                    Spec spec = resolve(activity);
                    final LinearLayout banner = new LinearLayout(activity);
                    banner.setTag(Integer.valueOf(UPDATE_BANNER_TAG_KEY));
                    banner.setOrientation(LinearLayout.VERTICAL);
                    banner.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 10));
                    banner.setElevation(dp(activity, 10));

                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(spec.standard ? spec.card : spec.palette.surfaceContainerHigh);
                    bg.setCornerRadius(dp(activity, spec.standard ? 12 : 20));
                    bg.setStroke(Math.max(1, dp(activity, 1)), spec.stroke);
                    banner.setBackground(bg);

                    LinearLayout topRow = new LinearLayout(activity);
                    topRow.setOrientation(LinearLayout.HORIZONTAL);
                    topRow.setGravity(Gravity.CENTER_VERTICAL);

                    View badge = makeIconBadge(
                            activity,
                            spec,
                            IconKind.REFRESH,
                            spec.standard ? Color.TRANSPARENT : spec.primaryContainer,
                            spec.standard ? spec.textAccent : spec.onPrimaryContainer,
                            spec.standard ? 22 : 34
                    );
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                            dp(activity, spec.standard ? 22 : 34), dp(activity, spec.standard ? 22 : 34));
                    bLp.rightMargin = dp(activity, 10);
                    topRow.addView(badge, bLp);

                    LinearLayout texts = new LinearLayout(activity);
                    texts.setOrientation(LinearLayout.VERTICAL);

                    TextView tvTitle = new TextView(activity);
                    tvTitle.setText("Доступно обновление Driggy " + latestVersion);
                    tvTitle.setTextColor(spec.text);
                    tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                    tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    texts.addView(tvTitle);

                    TextView tvUrl = new TextView(activity);
                    tvUrl.setText(releaseUrl != null ? releaseUrl : UpdateChecker.repositoryHtmlUrl());
                    tvUrl.setTextColor(spec.mutedText);
                    tvUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    tvUrl.setSingleLine(true);
                    tvUrl.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    texts.addView(tvUrl);

                    topRow.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    banner.addView(topRow);

                    LinearLayout actions = new LinearLayout(activity);
                    actions.setOrientation(LinearLayout.HORIZONTAL);
                    actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    actLp.topMargin = dp(activity, 6);

                    final Runnable dismissBanner = new Runnable() {
                        @Override
                        public void run() {
                            if (banner.getParent() != hostFrame) return;
                            banner.animate().alpha(0f).translationY(dp(activity, 24)).setDuration(150L)
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (banner.getParent() == hostFrame) {
                                                hostFrame.removeView(banner);
                                            }
                                        }
                                    }).start();
                        }
                    };

                    TextView laterBtn = makeTextButton(activity, spec, "Позже", new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dismissBanner.run();
                            if (onLaterClick != null) onLaterClick.onClick(v);
                        }
                    });
                    TextView openBtn = makePrimaryButton(activity, spec, "Открыть", new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dismissBanner.run();
                            if (onOpenClick != null) onOpenClick.onClick(v);
                        }
                    });
                    LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    openLp.leftMargin = dp(activity, 8);
                    actions.addView(laterBtn);
                    actions.addView(openBtn, openLp);
                    banner.addView(actions, actLp);

                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            Math.min(activity.getResources().getDisplayMetrics().widthPixels - dp(activity, 24),
                                    dp(activity, 520)),
                            ViewGroup.LayoutParams.WRAP_CONTENT
                    );
                    lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                    int bottomInset = dp(activity, 68) + DriggyMd3.resolveBottomOverlayInset(activity, hostFrame);
                    lp.setMargins(dp(activity, 12), 0, dp(activity, 12), bottomInset);
                    banner.setAlpha(0f);
                    banner.setTranslationY(dp(activity, 28));
                    applySelectedFont(activity, banner);
                    hostFrame.addView(banner, lp);
                    banner.animate().alpha(1f).translationY(0f).setDuration(220L)
                            .setInterpolator(new DecelerateInterpolator()).start();
                } catch (Throwable t) {
                    Log.w(TAG, "Не удалось показать баннер обновления", t);
                }
            }
        });
    }

    static Activity findActivity(Context ctx) {
        return DriggyMd3.findActivity(ctx);
    }

    static int blendColors(int from, int to, float ratio) {
        return DriggyMd3.blend(from, to, ratio);
    }

    static float contrastRatio(int fg, int bg) {
        return DriggyMd3.contrastRatio(fg, bg);
    }

    static int applyAlpha(int color, float alphaFraction) {
        return DriggyMd3.applyAlpha(color, alphaFraction);
    }

    static Dialog showBadgeDetailsDialog(Context ctx, BadgeHook.BadgeDef badge) {
        return DriggyMd3.showBadgeDetailsDialog(ctx, badge);
    }

    static void drawIconGlyph(
            Canvas canvas,
            IconKind kind,
            float cx,
            float cy,
            float radius,
            int color,
            Paint paint
    ) {
        DriggyMd3.drawGlyph(
                canvas,
                ThemeGlyphView.mapGlyph(kind != null ? kind : IconKind.INFO),
                cx,
                cy,
                radius,
                color,
                paint
        );
    }
}
