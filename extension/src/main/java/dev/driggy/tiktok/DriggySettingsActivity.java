/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Экран настроек вдохновлён и содержит атрибуцию проекта MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany, @ttcuz).
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md)
 * с сохранением дополнительных условий раздела 7 (MargyT ADDITIONAL-TERMS.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Настройки Driggy в стиле нативного меню TikTok с плавными анимациями переходов,
 * мини-превью тем («Базовая TikTok» и «Material You»), инструментом получения UID аккаунта
 * и отдельным полноэкранным выбором региона с флагами.
 */
public final class DriggySettingsActivity extends Activity {

    private static final String TAG = "DriggyUI";
    private static final int REQ_REGION = 4102;

    private static final int PAGE_MENU = -1;
    private static final int PAGE_CUSTOMIZATION = 0;
    private static final int PAGE_VIDEO = 1;
    private static final int PAGE_FEED = 2;
    private static final int PAGE_TOOLKIT = 3;
    private static final int PAGE_ABOUT = 4;
    private static final int PAGE_PROFILE = 5;

    private DriggyThemeSkin skin;
    private DriggyMd3.Palette m3;
    private String tiktokVersion = "?";
    private int currentPage = PAGE_MENU;
    private String pausedRegionIso;
    private int pausedAccentColour;
    private boolean profileSyncAttempted;
    private FrameLayout rootHost;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            AppContext.init(getApplicationContext());
            skin = DriggyThemeSkin.remembered(this);
            setTheme(skin.dark
                    ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(savedInstanceState);

            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                if (pi.versionName != null) tiktokVersion = pi.versionName;
            } catch (Throwable ignored) {
            }

            currentPage = parseInitialPage(getIntent());
            pausedRegionIso = DriggyConfig.regionIso();
            pausedAccentColour = AccentHook.colour();
            AppIconSwitcher.applyTaskAppearance(this);
            BadgeHook.preload(this);
            rebuildUi(false, null, 0);

            if (getIntent() != null && getIntent().getBooleanExtra("driggy_open_sample_badge", false)) {
                List<BadgeHook.BadgeDef> all = BadgeHook.catalogBadges(this);
                if (!all.isEmpty()) {
                    final BadgeHook.BadgeDef first = all.get(0);
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing() && !isDestroyed()) {
                                DriggyMd3.showBadgeDetailsDialog(DriggySettingsActivity.this, first);
                            }
                        }
                    }, 180L);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Критическая ошибка инициализации DriggySettingsActivity — возврат в TikTok", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    private int parseInitialPage(Intent intent) {
        if (intent == null) return PAGE_MENU;
        String p = intent.getStringExtra("driggy_page");
        if (p == null) return PAGE_MENU;
        if ("customization".equals(p)) return PAGE_CUSTOMIZATION;
        if ("video".equals(p)) return PAGE_VIDEO;
        if ("feed".equals(p)) return PAGE_FEED;
        if ("toolkit".equals(p)) return PAGE_TOOLKIT;
        if ("about".equals(p)) return PAGE_ABOUT;
        if ("profile".equals(p) || "badges".equals(p)) return PAGE_PROFILE;
        return PAGE_MENU;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_REGION && resultCode == RESULT_OK) {
            RegionCatalog.RegionEntry picked = RegionCatalog.findByIso(DriggyConfig.regionIso());
            pausedRegionIso = picked.iso;
            rebuildUi(false, null, 0);
            DriggyMd3.showOverlaySnackbar(this, "Выбран регион: " + picked.displayName, null, null);
        }
    }

    @Override
    public void onBackPressed() {
        if (currentPage != PAGE_MENU) {
            currentPage = PAGE_MENU;
            rebuildUi(false, null, -1);
            return;
        }
        super.onBackPressed();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausedRegionIso = DriggyConfig.regionIso();
        pausedAccentColour = AccentHook.colour();
    }

    @Override
    protected void onResume() {
        super.onResume();
        String nowIso = DriggyConfig.regionIso();
        int nowAcc = AccentHook.colour();
        if (!nowIso.equals(pausedRegionIso) || nowAcc != pausedAccentColour) {
            pausedRegionIso = nowIso;
            pausedAccentColour = nowAcc;
            rebuildUi(false, null, 0);
        }
    }

    private void rebuildUi(boolean showShapeLoader, String loaderCaption, int slideDir) {
        try {
            skin = DriggyThemeSkin.remembered(this);
            int activeAccent = AccentHook.colour();
            m3 = DriggyMd3.Palette.build(this, skin.dark, activeAccent);

            configureSystemBars();

            rootHost = new FrameLayout(this);
            rootHost.setBackgroundColor(m3.surface);
            rootHost.setFitsSystemWindows(true);

            LinearLayout shell = new LinearLayout(this);
            shell.setOrientation(LinearLayout.VERTICAL);

            shell.addView(buildTopBar());

            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(false);

            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(16), dp(4), dp(16), dp(36));

            switch (currentPage) {
                case PAGE_CUSTOMIZATION:
                    buildCustomizationPage(content);
                    break;
                case PAGE_VIDEO:
                    buildVideoPage(content);
                    break;
                case PAGE_FEED:
                    buildFeedPage(content);
                    break;
                case PAGE_TOOLKIT:
                    buildToolkitPage(content);
                    break;
                case PAGE_ABOUT:
                    buildAboutPage(content);
                    break;
                case PAGE_PROFILE:
                    buildProfilePage(content);
                    break;
                case PAGE_MENU:
                default:
                    buildMainMenu(content);
                    break;
            }

            scroll.addView(content);
            shell.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            rootHost.addView(shell, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            setContentView(rootHost);

            animateContentEntrance(content, slideDir);

            if (showShapeLoader) {
                showThemeLoaderOverlay(loaderCaption);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка построения UI Material 3 — безопасное закрытие", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    private void animateContentEntrance(LinearLayout content, int slideDir) {
        if (slideDir != 0) {
            content.setAlpha(0f);
            content.setTranslationX(dp(slideDir > 0 ? 44 : -44));
            content.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(210L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        int childCount = content.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = content.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(10));
            child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(Math.min(i * 18L, 140L))
                    .setDuration(200L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    private void navigateTo(int page) {
        currentPage = page;
        rebuildUi(false, null, 1);
    }

    private void showThemeLoaderOverlay(String caption) {
        if (rootHost == null) return;
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(DriggyMd3.applyAlpha(m3.surface, 0.90f));
        overlay.setClickable(true);
        overlay.setAlpha(0f);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(28), dp(26), dp(28), dp(24));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(m3.surfaceContainerLow);
        cardBg.setCornerRadius(dp(m3.expressive ? 28 : 16));
        cardBg.setStroke(Math.max(1, dp(1)), m3.outlineVariant);
        card.setBackground(cardBg);
        card.setElevation(dp(8));

        FrameLayout spinnerHost = new FrameLayout(this);
        GradientDrawable halo = new GradientDrawable();
        halo.setColor(m3.primaryContainer);
        halo.setCornerRadius(dp(999));
        spinnerHost.setBackground(halo);
        LoadingHook.MorphingSpinnerView spinner = new LoadingHook.MorphingSpinnerView(this, m3.primary);
        FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(dp(54), dp(54));
        spLp.gravity = Gravity.CENTER;
        spinnerHost.addView(spinner, spLp);
        card.addView(spinnerHost, new LinearLayout.LayoutParams(dp(82), dp(82)));

        TextView msg = new TextView(this);
        msg.setText(caption == null ? "Применяем тему..." : caption);
        msg.setTextColor(m3.onSurface);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        msg.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        msg.setPadding(0, dp(16), 0, dp(4));
        card.addView(msg);

        TextView sub = new TextView(this);
        sub.setText(m3.expressive ? "Фигуры и палитра Material You" : "Базовый стиль интерфейса TikTok");
        sub.setTextColor(m3.onSurfaceVariant);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        card.addView(sub);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        overlay.addView(card, cardLp);
        rootHost.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay.animate().alpha(1f).setDuration(150L).start();

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                overlay.animate().alpha(0f).setDuration(220L).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (rootHost != null) {
                            rootHost.removeView(overlay);
                        }
                    }
                }).start();
            }
        }, 620L);
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(m3.surface);
        window.setNavigationBarColor(m3.surface);
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = window.getDecorView();
            int vis = decor.getSystemUiVisibility();
            if (!m3.dark) {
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

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(8));

        DriggyMd3.ShapeView backBtn = new DriggyMd3.ShapeView(
                this,
                m3.expressive ? DriggyMd3.ShapeKind.SQUIRCLE : DriggyMd3.ShapeKind.SOFT_HEX,
                m3.surfaceContainer,
                0,
                DriggyMd3.GlyphKind.BACK,
                m3.onSurface
        );
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onBackPressed();
            }
        });
        DriggyMd3.attachPressMotion(backBtn);
        bar.setMinimumHeight(dp(64));
        bar.addView(backBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        if (currentPage == PAGE_MENU) {
            View avatar = DriggyThemeSkin.createEmblemView(this, m3.primary);
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            avLp.leftMargin = dp(12);
            bar.addView(avatar, avLp);
        }

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(currentPage == PAGE_MENU ? 11 : 14);

        TextView title = new TextView(this);
        title.setText(pageTitle(currentPage));
        title.setTextColor(m3.onSurface);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(title);

        if (currentPage == PAGE_MENU) {
            TextView sub = new TextView(this);
            sub.setText("Модификация TikTok " + tiktokVersion);
            sub.setTextColor(m3.onSurfaceVariant);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            texts.addView(sub);
        }

        bar.addView(texts, tLp);
        return bar;
    }

    private String pageTitle(int page) {
        switch (page) {
            case PAGE_CUSTOMIZATION:
                return "Кастомизация и тема";
            case PAGE_VIDEO:
                return "Плеер и скачивание";
            case PAGE_FEED:
                return "Контроль ленты";
            case PAGE_TOOLKIT:
                return "Фокус, ссылки и UID";
            case PAGE_ABOUT:
                return "О приложении";
            case PAGE_PROFILE:
                return "Профиль и значки";
            default:
                return "Настройки Driggy";
        }
    }

    // ------------------- Главное меню настроек в стиле кнопок TikTok

    private void buildMainMenu(LinearLayout parent) {
        addSectionHeader(parent, "Основные разделы");
        List<GroupItem> coreItems = new ArrayList<GroupItem>();

        RegionCatalog.RegionEntry entry = RegionCatalog.findByIso(DriggyConfig.regionIso());
        String flag = RegionCatalog.flagEmoji(entry.iso);
        String countryLabel = (flag.isEmpty() ? "" : flag + "  ")
                + entry.displayName + " (" + entry.iso.toUpperCase(Locale.ROOT) + ")";
        String regionSub = DriggyConfig.isRegionEnabled()
                ? (countryLabel + "  •  " + entry.carrier)
                : ("Системный регион устройства • выбрать страну (" + RegionCatalog.ENTRIES.length + ")");
        coreItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.CLOVER,
                DriggyMd3.GlyphKind.GLOBE,
                "Регион",
                regionSub,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            startActivityForResult(
                                    new Intent(DriggySettingsActivity.this, DriggyRegionActivity.class),
                                    REQ_REGION);
                            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                        } catch (Throwable t) {
                            Log.e(TAG, "Не удалось открыть выбор региона", t);
                            DriggyMd3.showOverlaySnackbar(
                                    DriggySettingsActivity.this,
                                    "Не удалось открыть экран выбора региона",
                                    null, null);
                        }
                    }
                }
        ));
        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        String profileSub;
        if (self != null) {
            List<BadgeHook.BadgeDef> owned = BadgeHook.badgesForUid(this, self.uid);
            String label = !self.handle.isEmpty() ? ("@" + self.handle) : ("UID " + self.uid);
            profileSub = label + " • значков: " + owned.size() + " • вход Google всегда активен";
        } else {
            profileSub = "Текущий аккаунт TikTok, ваши значки и UID";
        }
        coreItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.GEM,
                DriggyMd3.GlyphKind.UID,
                "Профиль",
                profileSub,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_PROFILE);
                    }
                }
        ));
        addGroupedSection(parent, coreItems);

        addSectionHeader(parent, "Оформление");
        boolean myTheme = DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU;
        String themeSummary = (myTheme ? "Material You" : "Базовая (TikTok)")
                + String.format(" • #%06X", 0xFFFFFF & AccentHook.colour())
                + (DriggyConfig.disguiseAsTikTok() ? " • вид TikTok" : "");
        List<GroupItem> lookItems = new ArrayList<GroupItem>();
        lookItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.SCALLOP,
                DriggyMd3.GlyphKind.PALETTE,
                "Кастомизация и ярлык",
                themeSummary + " • превью, фигуры и маскировка",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_CUSTOMIZATION);
                    }
                }
        ));
        addGroupedSection(parent, lookItems);

        addSectionHeader(parent, "Инструменты Driggy");
        List<GroupItem> featItems = new ArrayList<GroupItem>();
        featItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.SQUIRCLE,
                DriggyMd3.GlyphKind.PLAY,
                "Плеер, загрузка и ИИ",
                "Без водяного знака, анти-лайк, 2x, «Сообщить о рекламе»",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_VIDEO);
                    }
                }
        ));
        featItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.CLOVER,
                DriggyMd3.GlyphKind.FEED,
                "Контроль ленты",
                "Реклама, короткие клипы, репосты, авто-дубляж, LIVE",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_FEED);
                    }
                }
        ));
        featItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.SOFT_HEX,
                DriggyMd3.GlyphKind.TIMER,
                "Фокус, ссылки и комментарии",
                "Таймер перерыва, чистые ссылки, копирование и репост комментариев",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_TOOLKIT);
                    }
                }
        ));
        addGroupedSection(parent, featItems);

        addSectionHeader(parent, "О приложении");
        List<GroupItem> sysItems = new ArrayList<GroupItem>();
        String aboutSub = UpdateChecker.isRepoConfigured()
                ? ("Версия TikTok " + tiktokVersion + " • Обновления и лицензия GPL-3.0")
                : ("Версия TikTok " + tiktokVersion + " • Лицензия GPL-3.0");
        sysItems.add(GroupItem.nav(
                DriggyMd3.ShapeKind.SQUIRCLE,
                DriggyMd3.GlyphKind.INFO,
                "О приложении",
                aboutSub,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_ABOUT);
                    }
                }
        ));
        addGroupedSection(parent, sysItems);
    }

    // ------------------- Подраздел 1: Кастомизация TikTok

    private void buildCustomizationPage(LinearLayout parent) {
        addSectionHeader(parent, "Тема интерфейса (примеры оформления)");

        LinearLayout themeCard = makeSectionCard();
        boolean isExpressive = DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU;

        // Две мини-карточки с графическими превью «Базовая TikTok» и «Material You»
        LinearLayout previewsRow = new LinearLayout(this);
        previewsRow.setOrientation(LinearLayout.HORIZONTAL);

        previewsRow.addView(
                buildThemePreviewTile(
                        false,
                        !isExpressive,
                        "Базовая (TikTok)",
                        "Штатный стиль и цвет #FE2C55",
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (DriggyConfig.uiThemeMode() != DriggyConfig.THEME_BASE) {
                                    DriggyConfig.setUiThemeMode(DriggyConfig.THEME_BASE);
                                    rebuildUi(true, "Включаем базовую тему TikTok...", 0);
                                }
                            }
                        }
                ),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        );

        View spacer = new View(this);
        previewsRow.addView(spacer, new LinearLayout.LayoutParams(dp(10), 1));

        previewsRow.addView(
                buildThemePreviewTile(
                        true,
                        isExpressive,
                        "Material You",
                        "Тональные карточки и фигуры",
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (DriggyConfig.uiThemeMode() != DriggyConfig.THEME_MATERIAL_YOU) {
                                    DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
                                    rebuildUi(true, "Включаем Material You...", 0);
                                }
                            }
                        }
                ),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        );
        themeCard.addView(previewsRow);

        // Живой превью-блок загрузки фигурами
        LinearLayout spinnerPreviewRow = new LinearLayout(this);
        spinnerPreviewRow.setOrientation(LinearLayout.HORIZONTAL);
        spinnerPreviewRow.setGravity(Gravity.CENTER_VERTICAL);
        spinnerPreviewRow.setPadding(dp(12), dp(10), dp(10), dp(10));
        GradientDrawable spBg = new GradientDrawable();
        spBg.setColor(m3.surfaceContainer);
        spBg.setCornerRadius(dp(m3.expressive ? 18 : 10));
        spinnerPreviewRow.setBackground(spBg);

        LoadingHook.MorphingSpinnerView miniSpinner = new LoadingHook.MorphingSpinnerView(this, m3.primary);
        spinnerPreviewRow.addView(miniSpinner, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout spCol = new LinearLayout(this);
        spCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams spColLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        spColLp.leftMargin = dp(12);
        spColLp.rightMargin = dp(8);

        TextView spTitle = new TextView(this);
        spTitle.setText("Загрузка с фигурами");
        spTitle.setTextColor(m3.onSurface);
        spTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        spTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        spCol.addView(spTitle);

        TextView spSub = new TextView(this);
        spSub.setText("Меняет двойной индикатор TikTok на фигуры Material You");
        spSub.setTextColor(m3.onSurfaceVariant);
        spSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        spCol.addView(spSub);
        spinnerPreviewRow.addView(spCol, spColLp);

        final DriggyMd3.M3SwitchView shapesSwitch = new DriggyMd3.M3SwitchView(
                this, m3, DriggyConfig.loadingShapes());
        shapesSwitch.setOnCheckedChangeListener(new DriggyMd3.M3SwitchView.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(DriggyMd3.M3SwitchView view, boolean isChecked) {
                DriggyConfig.setBool(DriggyConfig.KEY_LOADING_SHAPES, isChecked);
            }
        });
        spinnerPreviewRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shapesSwitch.toggle();
            }
        });
        DriggyMd3.attachPressMotion(spinnerPreviewRow);
        spinnerPreviewRow.addView(shapesSwitch);

        LinearLayout.LayoutParams spRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spRowLp.topMargin = dp(14);
        themeCard.addView(spinnerPreviewRow, spRowLp);
        parent.addView(themeCard);

        addSectionHeader(parent, "Акцентный цвет");
        LinearLayout card = makeSectionCard();

        boolean mySupported = Build.VERSION.SDK_INT >= 31;
        boolean myActive = mySupported && DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU;

        if (mySupported) {
            LinearLayout seg = makeSegmentContainer();
            seg.addView(buildSegmentedTab("Из обоев (Material You)", myActive, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    DriggyConfig.setAccentMaterialYou();
                    rebuildUi(true, "Считываем цвет обоев...", 0);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            seg.addView(buildSegmentedTab("Палитра / HEX", !myActive, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    DriggyConfig.setAccentCustom(DriggyConfig.storedAccentColor());
                    rebuildUi(false, null, 0);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            segLp.bottomMargin = dp(14);
            card.addView(seg, segLp);
        }

        TextView lbl = new TextView(this);
        lbl.setText("Реальный цвет TikTok (#FE2C55), обои Material You и точная палитра");
        lbl.setTextColor(m3.onSurfaceVariant);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl.setPadding(dp(2), 0, dp(2), dp(10));
        card.addView(lbl);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout swatchRow = new LinearLayout(this);
        swatchRow.setOrientation(LinearLayout.HORIZONTAL);
        swatchRow.setGravity(Gravity.TOP);

        for (int i = 0; i < AccentHook.PRESETS.length; i++) {
            final int preset = AccentHook.PRESETS[i];
            final String name = AccentHook.PRESET_NAMES[i];
            final boolean selected = !myActive && ((preset & 0xFFFFFF) == (m3.seedAccent & 0xFFFFFF));

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(dp(6), dp(2), dp(6), dp(2));

            int checkColor = DriggyThemeSkin.luminance(preset) > 0.62f ? 0xFF101814 : 0xFFFFFFFF;
            DriggyMd3.ShapeKind swatchShape = selected
                    ? (m3.expressive ? DriggyMd3.ShapeKind.SCALLOP : DriggyMd3.ShapeKind.SOFT_HEX)
                    : DriggyMd3.ShapeKind.SQUIRCLE;
            DriggyMd3.ShapeView shape = new DriggyMd3.ShapeView(
                    this,
                    swatchShape,
                    preset,
                    selected ? m3.onSurface : 0,
                    selected ? DriggyMd3.GlyphKind.CHECK : DriggyMd3.GlyphKind.NONE,
                    checkColor
            );
            int size = selected ? dp(48) : dp(42);
            item.addView(shape, new LinearLayout.LayoutParams(size, size));

            TextView cap = new TextView(this);
            cap.setText(name.replace("-", "-\n"));
            cap.setGravity(Gravity.CENTER_HORIZONTAL);
            cap.setTextColor(selected ? m3.primary : m3.onSurfaceVariant);
            cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            cap.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            cap.setPadding(0, dp(5), 0, 0);
            item.addView(cap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    DriggyConfig.setAccentCustom(preset);
                    rebuildUi(false, null, 0);
                    DriggyMd3.showOverlaySnackbar(DriggySettingsActivity.this, "Акцент: " + name, null, null);
                }
            });
            DriggyMd3.attachPressMotion(item);
            swatchRow.addView(item);
        }
        hsv.addView(swatchRow);
        card.addView(hsv);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(12), dp(10), dp(10), dp(10));
        GradientDrawable ftBg = new GradientDrawable();
        ftBg.setColor(m3.surfaceContainer);
        ftBg.setCornerRadius(dp(m3.expressive ? 18 : 10));
        footer.setBackground(ftBg);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = dp(12);

        DriggyMd3.ShapeView s1 = new DriggyMd3.ShapeView(
                this, DriggyMd3.ShapeKind.CLOVER, m3.primary, 0, DriggyMd3.GlyphKind.NONE, 0);
        DriggyMd3.ShapeView s2 = new DriggyMd3.ShapeView(
                this, DriggyMd3.ShapeKind.GEM, m3.primaryContainer, 0, DriggyMd3.GlyphKind.NONE, 0);
        DriggyMd3.ShapeView s3 = new DriggyMd3.ShapeView(
                this, DriggyMd3.ShapeKind.SOFT_HEX, m3.tertiaryContainer, 0, DriggyMd3.GlyphKind.NONE, 0);
        footer.addView(s1, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout.LayoutParams s2Lp = new LinearLayout.LayoutParams(dp(20), dp(20));
        s2Lp.leftMargin = -dp(4);
        footer.addView(s2, s2Lp);
        LinearLayout.LayoutParams s3Lp = new LinearLayout.LayoutParams(dp(20), dp(20));
        s3Lp.leftMargin = -dp(4);
        footer.addView(s3, s3Lp);

        TextView hexVal = new TextView(this);
        hexVal.setText(String.format("HEX #%06X", 0xFFFFFF & m3.seedAccent));
        hexVal.setTextColor(m3.onSurface);
        hexVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hexVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams hxLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hxLp.leftMargin = dp(10);
        footer.addView(hexVal, hxLp);

        TextView hexBtn = DriggyMd3.makeFilledButton(this, m3, "Свой HEX", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCustomHexSheet();
            }
        });
        footer.addView(hexBtn);

        card.addView(footer, ftLp);
        parent.addView(card);

        addSectionHeader(parent, "Ярлык и имя приложения");
        List<GroupItem> disguiseItems = new ArrayList<GroupItem>();
        disguiseItems.add(GroupItem.toggle(
                DriggyMd3.ShapeKind.GEM,
                DriggyMd3.GlyphKind.DISGUISE,
                "Притвориться TikTok",
                "Меняет иконку и имя приложения: Driggy \u2194 TikTok",
                DriggyConfig.disguiseAsTikTok(),
                new ToggleCallback() {
                    @Override
                    public void onChanged(boolean checked) {
                        boolean ok = AppIconSwitcher.applyDisguise(
                                DriggySettingsActivity.this,
                                checked,
                                DriggySettingsActivity.this
                        );
                        String toastText = ok
                                ? (checked
                                        ? "Включена маскировка под TikTok (обновится на рабочем столе)"
                                        : "Возвращены иконка и имя Driggy")
                                : "Пересобери APK через Driggy Builder для смены ярлыка";
                        DriggyMd3.showOverlaySnackbar(DriggySettingsActivity.this, toastText, null, null);
                    }
                }
        ));
        addGroupedSection(parent, disguiseItems);
    }

    private View buildThemePreviewTile(
            boolean expressivePreview,
            boolean selected,
            String titleText,
            String subText,
            View.OnClickListener listener
    ) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(10), dp(10), dp(10), dp(12));

        GradientDrawable tileBg = new GradientDrawable();
        tileBg.setColor(selected ? m3.primaryContainer : m3.surfaceContainer);
        tileBg.setCornerRadius(dp(m3.expressive ? 20 : 12));
        tileBg.setStroke(selected ? dp(2) : Math.max(1, dp(1)), selected ? m3.primary : m3.outlineVariant);
        tile.setBackground(tileBg);

        View mockup = new ThemeMockupView(this, m3.dark, expressivePreview,
                expressivePreview ? m3.primary : AccentHook.TIKTOK_PINK);
        tile.addView(mockup, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(106)));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(2), dp(8), dp(2), 0);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(selected ? m3.onPrimaryContainer : m3.onSurface);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            DriggyMd3.ShapeView check = new DriggyMd3.ShapeView(
                    this,
                    expressivePreview ? DriggyMd3.ShapeKind.SCALLOP : DriggyMd3.ShapeKind.SQUIRCLE,
                    m3.primary,
                    0,
                    DriggyMd3.GlyphKind.CHECK,
                    m3.onPrimary
            );
            titleRow.addView(check, new LinearLayout.LayoutParams(dp(18), dp(18)));
        }
        tile.addView(titleRow);

        TextView tvSub = new TextView(this);
        tvSub.setText(subText);
        tvSub.setTextColor(selected ? DriggyMd3.applyAlpha(m3.onPrimaryContainer, 0.85f) : m3.onSurfaceVariant);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvSub.setPadding(dp(2), dp(2), dp(2), 0);
        tile.addView(tvSub);

        tile.setOnClickListener(listener);
        DriggyMd3.attachPressMotion(tile);
        return tile;
    }

    /**
     * Миниатюра примера интерфейса для карточки выбора темы («Базовая TikTok» vs «Material You»).
     */
    private static final class ThemeMockupView extends View {
        private final boolean dark;
        private final boolean expressive;
        private final int accent;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        ThemeMockupView(Context context, boolean dark, boolean expressive, int accent) {
            super(context);
            this.dark = dark;
            this.expressive = expressive;
            this.accent = 0xFF000000 | accent;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float d = getResources().getDisplayMetrics().density;

            int screenBg = expressive
                    ? DriggyMd3.blend(dark ? 0xFF101315 : 0xFFF5F6F8, accent, dark ? 0.08f : 0.05f)
                    : (dark ? 0xFF0F1014 : 0xFFF4F4F6);
            int cardBg = expressive
                    ? DriggyMd3.blend(dark ? 0xFF1A2024 : 0xFFFFFFFF, accent, dark ? 0.12f : 0.06f)
                    : (dark ? 0xFF1E2025 : 0xFFFFFFFF);
            int lineMuted = dark ? 0x38FFFFFF : 0x26000000;
            int lineStrong = dark ? 0x7AFFFFFF : 0x55000000;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(screenBg);
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, 12f * d, 12f * d, paint);

            // Мини-шапка экрана внутри макета
            paint.setColor(lineStrong);
            rect.set(10f * d, 9f * d, 48f * d, 14f * d);
            canvas.drawRoundRect(rect, 3f * d, 3f * d, paint);

            // Верхняя карточка настроек
            float rOuter = (expressive ? 11f : 7f) * d;
            paint.setColor(cardBg);
            rect.set(9f * d, 21f * d, w - 9f * d, 49f * d);
            canvas.drawRoundRect(rect, rOuter, rOuter, paint);

            if (expressive) {
                Path shape = DriggyMd3.buildExpressivePath(
                        DriggyMd3.ShapeKind.SCALLOP, 22f * d, 35f * d, 7.5f * d);
                paint.setColor(DriggyMd3.applyAlpha(accent, 0.25f));
                canvas.drawPath(shape, paint);
                paint.setColor(accent);
                Path inner = DriggyMd3.buildExpressivePath(
                        DriggyMd3.ShapeKind.CLOVER, 22f * d, 35f * d, 4f * d);
                canvas.drawPath(inner, paint);
            } else {
                paint.setColor(0xFFFE2C55);
                canvas.drawCircle(19.5f * d, 35f * d, 4.2f * d, paint);
                paint.setColor(0xFF25F4EE);
                canvas.drawCircle(25.5f * d, 35f * d, 4.2f * d, paint);
            }

            paint.setColor(lineStrong);
            rect.set(34f * d, 30f * d, w - 34f * d, 34f * d);
            canvas.drawRoundRect(rect, 2f * d, 2f * d, paint);
            paint.setColor(lineMuted);
            rect.set(34f * d, 37f * d, w - 48f * d, 40f * d);
            canvas.drawRoundRect(rect, 2f * d, 2f * d, paint);

            // Нижняя карточка + переключатель/кнопка цвета темы
            paint.setColor(cardBg);
            rect.set(9f * d, 54f * d, w - 9f * d, 84f * d);
            canvas.drawRoundRect(rect, rOuter, rOuter, paint);

            paint.setColor(lineStrong);
            rect.set(16f * d, 65f * d, w - 48f * d, 70f * d);
            canvas.drawRoundRect(rect, 2f * d, 2f * d, paint);

            paint.setColor(accent);
            rect.set(w - 38f * d, 62f * d, w - 16f * d, 75f * d);
            canvas.drawRoundRect(rect, 7f * d, 7f * d, paint);

            // Мини-превью пилюли внизу
            paint.setColor(expressive ? DriggyMd3.applyAlpha(accent, 0.35f) : lineMuted);
            rect.set(w * 0.25f, h - 13f * d, w * 0.75f, h - 7f * d);
            canvas.drawRoundRect(rect, 3f * d, 3f * d, paint);
        }
    }

    // ------------------- Подраздел 2: Плеер и скачивание

    private void buildVideoPage(LinearLayout parent) {
        addSectionHeader(parent, "Управление просмотром");
        List<GroupItem> controlItems = new ArrayList<GroupItem>();
        controlItems.add(featureItem(DriggyMd3.ShapeKind.SCALLOP, DriggyMd3.GlyphKind.HEART_OFF,
                DriggyConfig.KEY_ANTI_DOUBLE_LIKE, false,
                "Защита от случайного лайка",
                "Отключает лайк двойным тапом по видео — работает только кнопка \u2665"));
        controlItems.add(featureItem(DriggyMd3.ShapeKind.SOFT_HEX, DriggyMd3.GlyphKind.MUTE,
                DriggyConfig.KEY_MUTE_ON_START, false,
                "Тихий старт (звук 0%)",
                "При первом входе в приложение переводит громкость медиа в ноль"));
        controlItems.add(featureItem(DriggyMd3.ShapeKind.GEM, DriggyMd3.GlyphKind.PLAY,
                DriggyConfig.KEY_ALWAYS_SEEKBAR, true,
                "Шкала перемотки на всех роликах",
                "Показывает прогресс-бар даже на сверхкоротких видео"));
        controlItems.add(featureItem(DriggyMd3.ShapeKind.CLOVER, DriggyMd3.GlyphKind.SPEED,
                DriggyConfig.KEY_SPEED_LOCK, true,
                "Закрепление скорости 2x",
                "Порог свайпа вниз 72 dp — без случайных срабатываний"));
        controlItems.add(featureItem(DriggyMd3.ShapeKind.SQUIRCLE, DriggyMd3.GlyphKind.EYE_OFF,
                DriggyConfig.KEY_HIDE_PAUSE_SEARCH, false,
                "Убрать поиск при паузе",
                "Скрывает кнопку «Найти похожее» по кадру при остановке видео"));
        addGroupedSection(parent, controlItems);

        addSectionHeader(parent, "Загрузки медиа");
        List<GroupItem> dlItems = new ArrayList<GroupItem>();
        dlItems.add(featureItem(DriggyMd3.ShapeKind.SQUIRCLE, DriggyMd3.GlyphKind.DOWNLOAD,
                DriggyConfig.KEY_NO_WATERMARK, true,
                "Скачивать без водяного знака",
                "Сохраняет видеоролики и карусели без логотипа TikTok"));
        dlItems.add(featureItem(DriggyMd3.ShapeKind.SOFT_HEX, DriggyMd3.GlyphKind.SHIELD,
                DriggyConfig.KEY_ALWAYS_SAVE, true,
                "Снимать запрет на сохранение",
                "Разблокирует кнопку загрузки, даже если автор её скрыл"));
        addGroupedSection(parent, dlItems);

        addSectionHeader(parent, "Обучение ИИ-фильтра рекламы");
        List<GroupItem> aiItems = new ArrayList<GroupItem>();
        aiItems.add(featureItem(DriggyMd3.ShapeKind.CLOVER, DriggyMd3.GlyphKind.FEED,
                DriggyConfig.KEY_REPORT_AD_SHARE, true,
                "«Сообщить о рекламе» в Поделиться",
                "Кнопка в начале меню Поделиться: вырезка клипа от/до сек для обучения фильтра рекламы"));
        addGroupedSection(parent, aiItems);
    }

    // ------------------- Подраздел 3: Контроль ленты

    private void buildFeedPage(LinearLayout parent) {
        addSectionHeader(parent, "Умные фильтры ленты");
        List<GroupItem> items = new ArrayList<GroupItem>();
        items.add(featureItem(DriggyMd3.ShapeKind.CLOVER, DriggyMd3.GlyphKind.FEED,
                DriggyConfig.KEY_HIDE_ADS, true,
                "Скрывать рекламу",
                "Убирает рекламные карточки в ленте и прелоад-баннеры"));
        items.add(featureItem(DriggyMd3.ShapeKind.SQUIRCLE, DriggyMd3.GlyphKind.CLIP_SHORT,
                DriggyConfig.KEY_HIDE_SHORT_CLIPS, false,
                "Фильтр коротких клипов (< 7 сек)",
                "Пропускает короткие нарезки и спам-ролики короче 7 секунд"));
        items.add(featureItem(DriggyMd3.ShapeKind.SCALLOP, DriggyMd3.GlyphKind.REPOST,
                DriggyConfig.KEY_HIDE_REPOSTS, false,
                "Скрывать репосты друзей",
                "Убирает из ленты публикации с пометкой «Репостнул»"));
        items.add(featureItem(DriggyMd3.ShapeKind.GEM, DriggyMd3.GlyphKind.MIC,
                DriggyConfig.KEY_HIDE_AUTO_DUB, false,
                "Скрывать авто-дубляж ИИ",
                "Отсеивает видео с автоматической нейросетевой переозвучкой"));
        items.add(featureItem(DriggyMd3.ShapeKind.GEM, DriggyMd3.GlyphKind.LIVE,
                DriggyConfig.KEY_HIDE_TOP_LIVE, false,
                "Убрать кнопку LIVE",
                "Скрывает иконку прямых эфиров LIVE в верхнем углу главного экрана"));
        items.add(featureItem(DriggyMd3.ShapeKind.SOFT_HEX, DriggyMd3.GlyphKind.LIVE,
                DriggyConfig.KEY_HIDE_LIVE, false,
                "Скрывать трансляции LIVE",
                "Убирает прямые эфиры из общего потока рекомендаций"));
        items.add(featureItem(DriggyMd3.ShapeKind.SQUIRCLE, DriggyMd3.GlyphKind.PHOTO,
                DriggyConfig.KEY_HIDE_PHOTOS, false,
                "Только видео (убрать фото)",
                "Скрывает слайд-шоу и статичные фото-посты"));
        items.add(featureItem(DriggyMd3.ShapeKind.CLOVER, DriggyMd3.GlyphKind.SHIELD,
                DriggyConfig.KEY_HIDE_SHOP, false,
                "Убрать витрины и товары",
                "Скрывает коммерческие плашки и ссылки TikTok Shop"));
        addGroupedSection(parent, items);
    }

    // ------------------- Подраздел 4: Фокус, ссылки и UID

    private void buildToolkitPage(LinearLayout parent) {
        addSectionHeader(parent, "Фокус-таймер ленты");
        LinearLayout timerCard = makeSectionCard();
        TextView timerDesc = new TextView(this);
        timerDesc.setText("Напомнит сделать паузу после выбранного времени непрерывного скролла (локально, без учёта в фоне)");
        timerDesc.setTextColor(m3.onSurfaceVariant);
        timerDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        timerDesc.setPadding(dp(2), 0, dp(2), dp(12));
        timerCard.addView(timerDesc);

        final int activeMin = DriggyConfig.focusLimitMinutes();
        LinearLayout seg = makeSegmentContainer();
        int[] options = new int[]{0, 15, 30, 45};
        String[] labels = new String[]{"Выкл", "15 мин", "30 мин", "45 мин"};
        for (int i = 0; i < options.length; i++) {
            final int mins = options[i];
            seg.addView(buildSegmentedTab(labels[i], activeMin == mins, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    DriggyConfig.setFocusLimitMinutes(mins);
                    DriggySettingsInjector.resetFocusCounter();
                    rebuildUi(false, null, 0);
                    DriggyMd3.showOverlaySnackbar(
                            DriggySettingsActivity.this,
                            mins == 0 ? "Фокус-таймер отключён" : "Напоминание каждые " + mins + " мин",
                            null, null
                    );
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        timerCard.addView(seg);
        parent.addView(timerCard);

        addSectionHeader(parent, "Ссылки, комментарии и аккаунт");
        List<GroupItem> items = new ArrayList<GroupItem>();
        items.add(GroupItem.action(
                DriggyMd3.ShapeKind.SCALLOP,
                DriggyMd3.GlyphKind.UID,
                "Инспектор UID аккаунта",
                "Твой числовой ID и список недавно открытых профилей",
                "Открыть",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openUidFinderSheet();
                    }
                }
        ));
        items.add(featureItem(DriggyMd3.ShapeKind.SOFT_HEX, DriggyMd3.GlyphKind.LINK,
                DriggyConfig.KEY_CLEAN_SHARE_LINKS, true,
                "Очистка трекинга в ссылках",
                "Удаляет параметры отслеживания при копировании ссылки"));
        items.add(featureItem(DriggyMd3.ShapeKind.CLOVER, DriggyMd3.GlyphKind.COPY,
                DriggyConfig.KEY_COPY_COMMENTS, true,
                "Копирование текста комментариев",
                "Открывает выбор и копирование текста по долгому нажатию"));
        items.add(featureItem(DriggyMd3.ShapeKind.GEM, DriggyMd3.GlyphKind.REPOST,
                DriggyConfig.KEY_COMMENT_REPOST, true,
                "Репост комментариев",
                "Включает репост комментариев в TikTok и кнопку репоста в меню Driggy"));
        addGroupedSection(parent, items);
    }

    // ------------------- Подраздел 5: Профиль и выданные значки

    private void buildProfilePage(LinearLayout parent) {
        if (!profileSyncAttempted && BadgeSyncClient.lastSyncTimestampMs() == 0L) {
            profileSyncAttempted = true;
            BadgeSyncClient.syncIfDueAsync(this, true, new BadgeSyncClient.SyncListener() {
                @Override
                public void onCompleted(final boolean ok, final boolean updated, final String statusMessage) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            if (updated && currentPage == PAGE_PROFILE) {
                                rebuildUi(false, null, 0);
                            }
                        }
                    });
                }
            });
        }

        final BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        addSectionHeader(parent, "Текущий аккаунт TikTok");
        LinearLayout accountCard = makeSectionCard();

        if (self != null) {
            String titleName = !self.nickname.isEmpty()
                    ? self.nickname
                    : (!self.handle.isEmpty() ? ("@" + self.handle) : "Аккаунт TikTok");
            String subHandle = !self.handle.isEmpty() ? ("@" + self.handle + "  •  ") : "";

            TextView tvAccount = new TextView(this);
            tvAccount.setText(titleName + "\n" + subHandle + "UID: " + self.uid);
            tvAccount.setTextColor(m3.onSurface);
            tvAccount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            tvAccount.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tvAccount.setLineSpacing(0f, 1.3f);
            accountCard.addView(tvAccount);

            TextView tvAuthNote = new TextView(this);
            tvAuthNote.setText("Вход через Google (AppAuth) и стандартный вход работают автоматически.");
            tvAuthNote.setTextColor(m3.onSurfaceVariant);
            tvAuthNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tvAuthNote.setPadding(0, dp(6), 0, dp(14));
            accountCard.addView(tvAuthNote);

            LinearLayout accBtns = new LinearLayout(this);
            accBtns.setOrientation(LinearLayout.HORIZONTAL);
            TextView copyBtn = DriggyMd3.makeFilledButton(this, m3, "Копировать UID", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("TikTok UID", self.uid));
                        DriggyMd3.showOverlaySnackbar(
                                DriggySettingsActivity.this,
                                "UID скопирован: " + self.uid,
                                null, null
                        );
                    }
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cLp.rightMargin = dp(8);
            accBtns.addView(copyBtn, cLp);

            TextView inspectorBtn = DriggyMd3.makeOutlinedButton(this, m3, "Другие UID", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openUidFinderSheet();
                }
            });
            accBtns.addView(inspectorBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            accountCard.addView(accBtns);
        } else {
            TextView tvMissing = new TextView(this);
            tvMissing.setText("Войдите в аккаунт и один раз откройте ленту или профиль TikTok, чтобы Driggy определил ваш числовой UID и показал выданные значки.");
            tvMissing.setTextColor(m3.onSurfaceVariant);
            tvMissing.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvMissing.setLineSpacing(0f, 1.25f);
            tvMissing.setPadding(0, 0, 0, dp(12));
            accountCard.addView(tvMissing);

            TextView inspectorBtn = DriggyMd3.makeOutlinedButton(this, m3, "Открыть инспектор UID", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openUidFinderSheet();
                }
            });
            accountCard.addView(inspectorBtn);
        }
        parent.addView(accountCard);

        List<BadgeHook.BadgeDef> myBadges = self != null
                ? BadgeHook.badgesForUid(this, self.uid)
                : java.util.Collections.<BadgeHook.BadgeDef>emptyList();
        float d = density();
        int count = myBadges.size();
        addSectionHeader(parent, "Ваши значки (" + count + ")");
        StringBuilder badgeIdsLog = new StringBuilder();
        for (int bIdx = 0; bIdx < count; bIdx++) {
            if (bIdx > 0) badgeIdsLog.append(',');
            badgeIdsLog.append(myBadges.get(bIdx).id);
        }
        Log.i("DriggyBadges", "profile badges count=" + count + " ids=[" + badgeIdsLog + "]");
        float outerDp = m3.expressive ? 22f : 14f;
        float innerDp = m3.expressive ? 6f : 2f;

        if (count == 0) {
            LinearLayout empty = makeSectionCard();
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText(self == null
                    ? "После определения UID здесь отобразятся только значки вашего профиля."
                    : "У UID " + self.uid + " пока нет выданных значков.");
            tvEmpty.setTextColor(m3.onSurfaceVariant);
            tvEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            empty.addView(tvEmpty);
            parent.addView(empty);
        } else {
            for (int i = 0; i < count; i++) {
                final BadgeHook.BadgeDef badge = myBadges.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(64));
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                row.setBackground(DriggyMd3.groupedCardDrawable(
                        i, count, m3.surfaceContainerLow, m3.outlineVariant, d, outerDp, innerDp));

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = (i == count - 1) ? dp(8) : dp(3);
                row.setLayoutParams(rLp);

                FrameLayout iconWrap = new FrameLayout(this);
                GradientDrawable iconBg = new GradientDrawable();
                iconBg.setColor(m3.secondaryContainer);
                iconBg.setCornerRadius(dp(m3.expressive ? 16 : 12));
                iconWrap.setBackground(iconBg);
                Bitmap bmp = BadgeHook.loadBadgeBitmap(this, badge, dp(36));
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(34), dp(34));
                ivLp.gravity = Gravity.CENTER;
                iconWrap.addView(iv, ivLp);
                row.addView(iconWrap, new LinearLayout.LayoutParams(dp(44), dp(44)));

                LinearLayout textCol = new LinearLayout(this);
                textCol.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                colLp.leftMargin = dp(12);
                colLp.rightMargin = dp(10);

                TextView tvTitle = new TextView(this);
                tvTitle.setText(badge.title);
                tvTitle.setTextColor(m3.onSurface);
                tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                textCol.addView(tvTitle);

                TextView tvDesc = new TextView(this);
                tvDesc.setText((badge.text == null || badge.text.trim().isEmpty()) ? ("ID: " + badge.id) : badge.text);
                tvDesc.setTextColor(m3.onSurfaceVariant);
                tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tvDesc.setMaxLines(2);
                tvDesc.setEllipsize(TextUtils.TruncateAt.END);
                tvDesc.setPadding(0, dp(2), 0, 0);
                textCol.addView(tvDesc);
                row.addView(textCol, colLp);

                TextView chev = new TextView(this);
                chev.setText("\u203A");
                chev.setTextColor(m3.onSurfaceVariant);
                chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                chev.setPadding(dp(4), 0, dp(4), dp(2));
                row.addView(chev);

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        DriggyMd3.showBadgeDetailsDialog(DriggySettingsActivity.this, badge);
                    }
                });
                DriggyMd3.attachPressMotion(row);
                parent.addView(row);
            }
        }
    }

    // ------------------- Подраздел 6: О приложении Driggy

    private void buildAboutPage(LinearLayout parent) {
        boolean hasRepo = UpdateChecker.isRepoConfigured();
        addSectionHeader(parent, hasRepo ? "Версия и обновления" : "О сборке");
        LinearLayout verCard = makeSectionCard();

        TextView verTitle = new TextView(this);
        verTitle.setText("Driggy для TikTok " + tiktokVersion);
        verTitle.setTextColor(m3.onSurface);
        verTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        verTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        verCard.addView(verTitle);

        final TextView verStatus = new TextView(this);
        if (hasRepo) {
            verStatus.setText("Сборка с локальной конфигурацией и оффлайн-патчами.\n"
                    + UpdateChecker.repositoryHtmlUrl());
            verStatus.setPadding(0, dp(6), 0, dp(14));
        } else {
            verStatus.setText("Автономная сборка с локальной конфигурацией, "
                    + "встроенными патчами dexlib2 и профилем значков.");
            verStatus.setPadding(0, dp(6), 0, 0);
        }
        verStatus.setTextColor(m3.onSurfaceVariant);
        verStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        verStatus.setLineSpacing(0f, 1.25f);
        verCard.addView(verStatus);

        if (hasRepo) {
            LinearLayout verBtns = new LinearLayout(this);
            verBtns.setOrientation(LinearLayout.HORIZONTAL);
            TextView checkBtn = DriggyMd3.makeFilledButton(this, m3, "Обновления", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    verStatus.setText("Проверяем GitHub Releases...");
                    UpdateChecker.checkLatestAsync(new UpdateChecker.Callback() {
                        @Override
                        public void onResult(final UpdateChecker.Result result) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing() || isDestroyed()) return;
                                    verStatus.setText(result.message);
                                    if (result.ok && result.releaseUrl != null && !result.releaseUrl.isEmpty()) {
                                        DriggyMd3.showOverlaySnackbar(
                                                DriggySettingsActivity.this,
                                                result.message,
                                                "Открыть",
                                                new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        openExternalUrl(result.releaseUrl);
                                                    }
                                                }
                                        );
                                    } else {
                                        DriggyMd3.showOverlaySnackbar(DriggySettingsActivity.this, result.message, null, null);
                                    }
                                }
                            });
                        }
                    });
                }
            });
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cbLp.rightMargin = dp(8);
            verBtns.addView(checkBtn, cbLp);

            TextView repoBtn = DriggyMd3.makeTonalButton(
                    this,
                    m3,
                    "Репозиторий",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openExternalUrl(UpdateChecker.repositoryHtmlUrl());
                        }
                    }
            );
            verBtns.addView(repoBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            verCard.addView(verBtns);
        }
        parent.addView(verCard);

        addSectionHeader(parent, "Открытые стандарты и лицензия");
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(DriggyMd3.groupedCardDrawable(
                0, 1, m3.surfaceContainerLow, m3.outlineVariant, density(),
                m3.expressive ? 22f : 14f, m3.expressive ? 6f : 2f
        ));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.TOP);

        DriggyMd3.ShapeView badge = new DriggyMd3.ShapeView(
                this,
                m3.expressive ? DriggyMd3.ShapeKind.SOFT_HEX : DriggyMd3.ShapeKind.SQUIRCLE,
                m3.primaryContainer,
                0,
                DriggyMd3.GlyphKind.INFO,
                m3.onPrimaryContainer
        );
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        bLp.topMargin = dp(2);
        headerRow.addView(badge, bLp);

        TextView aboutText = new TextView(this);
        aboutText.setText(
                "Driggy — самостоятельный открытый проект модификации TikTok с независимым интерфейсом Material 3, "
                        + "профилем значков и обучением фильтра рекламных вставок.\n\n"
                        + "Каталог регионов (" + RegionCatalog.ENTRIES.length + " стран, ISO 3166-1 и ITU-T E.212) "
                        + "сгенерирован независимо по открытому MIT-датасету pbakondy/mcc-mnc-list.\n\n"
                        + "Отдельные точки перехвата байткода адаптированы и переписаны по мотивам открытого проекта "
                        + "MargyT (@narezany, @ttcuz, GNU GPL-3.0-or-later).\n\n"
                        + "Дизайн-система Material You / Material 3 принадлежит Google LLC (Google Corporation)."
        );
        aboutText.setTextColor(m3.onSurfaceVariant);
        aboutText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        aboutText.setLineSpacing(0f, 1.24f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(14);
        headerRow.addView(aboutText, tLp);
        card.addView(headerRow);

        parent.addView(card);
    }

    private void openExternalUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось открыть ссылку: " + url, t);
            DriggyMd3.showOverlaySnackbar(this, "Не удалось открыть браузер", null, null);
        }
    }

    // ------------------- Построители карточек

    private interface ToggleCallback {
        void onChanged(boolean checked);
    }

    private static final class GroupItem {
        final DriggyMd3.ShapeKind shape;
        final DriggyMd3.GlyphKind glyph;
        final String title;
        final String subtitle;
        final int mode; // 0 = action pill, 1 = toggle switch, 2 = navigation chevron
        final boolean initialChecked;
        final ToggleCallback toggleCallback;
        final String actionLabel;
        final View.OnClickListener clickListener;

        private GroupItem(
                DriggyMd3.ShapeKind shape,
                DriggyMd3.GlyphKind glyph,
                String title,
                String subtitle,
                int mode,
                boolean initialChecked,
                ToggleCallback toggleCallback,
                String actionLabel,
                View.OnClickListener clickListener
        ) {
            this.shape = shape;
            this.glyph = glyph;
            this.title = title;
            this.subtitle = subtitle;
            this.mode = mode;
            this.initialChecked = initialChecked;
            this.toggleCallback = toggleCallback;
            this.actionLabel = actionLabel;
            this.clickListener = clickListener;
        }

        static GroupItem toggle(DriggyMd3.ShapeKind s, DriggyMd3.GlyphKind g, String title,
                                String sub, boolean checked, ToggleCallback cb) {
            return new GroupItem(s, g, title, sub, 1, checked, cb, null, null);
        }

        static GroupItem action(DriggyMd3.ShapeKind s, DriggyMd3.GlyphKind g, String title,
                                String sub, String btn, View.OnClickListener l) {
            return new GroupItem(s, g, title, sub, 0, false, null, btn, l);
        }

        static GroupItem nav(DriggyMd3.ShapeKind s, DriggyMd3.GlyphKind g, String title,
                             String sub, View.OnClickListener l) {
            return new GroupItem(s, g, title, sub, 2, false, null, null, l);
        }
    }

    private GroupItem featureItem(
            DriggyMd3.ShapeKind shape,
            DriggyMd3.GlyphKind glyph,
            final String key,
            boolean defValue,
            String title,
            String subtitle
    ) {
        return GroupItem.toggle(shape, glyph, title, subtitle, DriggyConfig.getBool(key, defValue), new ToggleCallback() {
            @Override
            public void onChanged(boolean checked) {
                DriggyConfig.setBool(key, checked);
                if (DriggyConfig.KEY_ALWAYS_SEEKBAR.equals(key)) {
                    PlayerHook.refreshAll();
                }
            }
        });
    }

    private void addGroupedSection(LinearLayout parent, List<GroupItem> items) {
        float d = density();
        int count = items.size();
        float outerDp = m3.expressive ? 22f : 14f;
        float innerDp = m3.expressive ? 6f : 2f;

        for (int i = 0; i < count; i++) {
            final GroupItem item = items.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackground(DriggyMd3.groupedCardDrawable(
                    i, count, m3.surfaceContainerLow, m3.outlineVariant, d, outerDp, innerDp));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = (i == count - 1) ? dp(8) : dp(3);
            row.setLayoutParams(rowLp);

            final DriggyMd3.ShapeKind activeShape = m3.expressive ? item.shape : DriggyMd3.ShapeKind.SQUIRCLE;
            boolean activeBg = item.mode == 1 && item.initialChecked;
            DriggyMd3.ShapeView leading = new DriggyMd3.ShapeView(
                    this,
                    activeShape,
                    activeBg ? m3.primaryContainer : m3.secondaryContainer,
                    0,
                    item.glyph,
                    activeBg ? m3.onPrimaryContainer : m3.onSecondaryContainer
            );
            row.addView(leading, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            colLp.leftMargin = dp(12);
            colLp.rightMargin = dp(10);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(item.title);
            tvTitle.setTextColor(m3.onSurface);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            textCol.addView(tvTitle);

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                TextView tvSub = new TextView(this);
                tvSub.setText(item.subtitle);
                tvSub.setTextColor(m3.onSurfaceVariant);
                tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tvSub.setPadding(0, dp(2), 0, 0);
                textCol.addView(tvSub);
            }
            row.addView(textCol, colLp);

            if (item.mode == 1) {
                final DriggyMd3.M3SwitchView sw = new DriggyMd3.M3SwitchView(this, m3, item.initialChecked);
                final DriggyMd3.ShapeView badgeRef = leading;
                sw.setOnCheckedChangeListener(new DriggyMd3.M3SwitchView.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(DriggyMd3.M3SwitchView view, boolean isChecked) {
                        badgeRef.configure(
                                activeShape,
                                isChecked ? m3.primaryContainer : m3.secondaryContainer,
                                0,
                                item.glyph,
                                isChecked ? m3.onPrimaryContainer : m3.onSecondaryContainer
                        );
                        badgeRef.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L)
                                .withEndAction(new Runnable() {
                                    @Override
                                    public void run() {
                                        badgeRef.animate().scaleX(1f).scaleY(1f).setDuration(140L).start();
                                    }
                                }).start();
                        item.toggleCallback.onChanged(isChecked);
                    }
                });
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        sw.toggle();
                    }
                });
                row.addView(sw);
            } else if (item.mode == 2) {
                TextView chev = new TextView(this);
                chev.setText("\u203A");
                chev.setTextColor(m3.onSurfaceVariant);
                chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                chev.setPadding(dp(4), 0, dp(4), dp(2));
                row.addView(chev);
                row.setOnClickListener(item.clickListener);
            } else {
                TextView btn = makePillButton(item.actionLabel, m3.primaryContainer, m3.onPrimaryContainer);
                row.addView(btn);
                row.setOnClickListener(item.clickListener);
            }
            DriggyMd3.attachPressMotion(row);
            parent.addView(row);
        }
    }

    private LinearLayout makeSectionCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(m3.surfaceContainerLow);
        cardBg.setCornerRadius(dp(m3.expressive ? 24 : 14));
        cardBg.setStroke(Math.max(1, dp(1)), m3.outlineVariant);
        card.setBackground(cardBg);
        card.setPadding(dp(16), dp(14), dp(16), dp(16));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);
        return card;
    }

    private LinearLayout makeSegmentContainer() {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable segBg = new GradientDrawable();
        segBg.setColor(m3.surfaceContainer);
        segBg.setCornerRadius(dp(m3.expressive ? 999 : 14));
        seg.setBackground(segBg);
        return seg;
    }

    private void addSectionHeader(LinearLayout parent, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(m3.primary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(6), dp(12), dp(6), dp(8));
        parent.addView(tv);
    }

    private View buildSegmentedTab(String label, boolean selected, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setMinHeight(dp(48));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(selected ? m3.onPrimary : m3.onSurfaceVariant);
        tv.setPadding(dp(8), dp(10), dp(8), dp(10));

        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(m3.primary);
            bg.setCornerRadius(dp(m3.expressive ? 999 : 11));
            tv.setBackground(bg);
        }
        tv.setOnClickListener(listener);
        return tv;
    }

    private TextView makePillButton(String label, int bgColor, int fgColor) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(dp(48));
        btn.setMinimumWidth(dp(64));
        btn.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(m3.expressive ? 999 : 12));
        btn.setBackground(bg);
        return btn;
    }

    // ------------------- Внутренние модальные окна Material 3 (BottomSheet и Dialog)

    private void openUidFinderSheet() {
        LinearLayout sheetBody = new LinearLayout(this);
        sheetBody.setOrientation(LinearLayout.VERTICAL);

        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        if (self != null) {
            sheetBody.addView(buildUidRowCard("Ваш текущий аккаунт", self));
        } else {
            TextView notLogged = new TextView(this);
            notLogged.setText("Войдите в аккаунт TikTok, чтобы отобразить ваш UID. После открытия любого профиля он также появится ниже.");
            notLogged.setTextColor(m3.onSurfaceVariant);
            notLogged.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            notLogged.setPadding(0, 0, 0, dp(10));
            sheetBody.addView(notLogged);
        }

        List<BadgeHook.SeenProfile> seen = BadgeHook.recentViewedProfiles();
        if (!seen.isEmpty()) {
            TextView lbl = new TextView(this);
            lbl.setText("Недавно открытые профили");
            lbl.setTextColor(m3.primary);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            lbl.setPadding(dp(2), dp(6), dp(2), dp(8));
            sheetBody.addView(lbl);

            int limit = Math.min(seen.size(), 8);
            for (int i = 0; i < limit; i++) {
                BadgeHook.SeenProfile sp = seen.get(i);
                if (self != null && sp.uid.equals(self.uid)) continue;
                sheetBody.addView(buildUidRowCard(null, sp));
            }
        }

        final Dialog[] sheetRef = new Dialog[1];
        TextView close = DriggyMd3.makeFilledButton(this, m3, "Готово", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sheetRef[0] != null) sheetRef[0].dismiss();
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(10);
        sheetBody.addView(close, btnLp);

        sheetRef[0] = DriggyMd3.showM3BottomSheet(this, m3, "Получить UID аккаунта", sheetBody);
    }

    private View buildUidRowCard(String headerTag, final BadgeHook.SeenProfile profile) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(12), dp(10), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(m3.surfaceContainer);
        bg.setCornerRadius(dp(m3.expressive ? 16 : 12));
        row.setBackground(bg);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        String topLabel;
        if (headerTag != null) {
            topLabel = headerTag + (!profile.handle.isEmpty() ? " (@" + profile.handle + ")" : "");
        } else if (!profile.handle.isEmpty()) {
            topLabel = "@" + profile.handle + (!profile.nickname.isEmpty() ? " · " + profile.nickname : "");
        } else {
            topLabel = !profile.nickname.isEmpty() ? profile.nickname : "Профиль TikTok";
        }
        TextView tvName = new TextView(this);
        tvName.setText(topLabel);
        tvName.setTextColor(m3.onSurface);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        col.addView(tvName);

        TextView tvUid = new TextView(this);
        tvUid.setText("UID: " + profile.uid);
        tvUid.setTextColor(m3.onSurfaceVariant);
        tvUid.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        col.addView(tvUid);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyBtn = DriggyMd3.makeTonalButton(this, m3, "Копировать", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("TikTok UID", profile.uid));
                    DriggyMd3.showOverlaySnackbar(
                            DriggySettingsActivity.this,
                            "UID скопирован: " + profile.uid,
                            null, null
                    );
                }
            }
        });
        row.addView(copyBtn);
        return row;
    }

    private void openCustomHexSheet() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("#FE2C55");
        input.setText(String.format("#%06X", 0xFFFFFF & m3.seedAccent));
        input.setTextColor(m3.onSurface);
        input.setHintTextColor(m3.onSurfaceVariant);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setMinimumHeight(dp(48));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable inBg = new GradientDrawable();
        inBg.setColor(m3.surfaceContainer);
        inBg.setCornerRadius(dp(m3.expressive ? 16 : 12));
        inBg.setStroke(Math.max(1, dp(1)), m3.outline);
        input.setBackground(inBg);

        DriggyMd3.showM3Dialog(
                this,
                m3,
                null,
                "Свой HEX-цвет акцента",
                "Акцент автоматически пересчитает контрастную светлую и тёмную палитру Material 3.",
                input,
                "Применить",
                new DriggyMd3.OnDialogClickListener() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        String raw = input.getText().toString().trim();
                        if (!raw.startsWith("#")) raw = "#" + raw;
                        try {
                            int parsed = Color.parseColor(raw);
                            DriggyConfig.setAccentCustom(parsed);
                            rebuildUi(false, null, 0);
                            return true;
                        } catch (Throwable ignored) {
                            DriggyMd3.showOverlaySnackbar(
                                    DriggySettingsActivity.this,
                                    "Неверный HEX-формат (пример: #FE2C55)",
                                    null, null
                            );
                            return false;
                        }
                    }
                },
                "Отмена",
                null
        );
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    private int dp(int value) {
        return Math.round(value * density());
    }
}
