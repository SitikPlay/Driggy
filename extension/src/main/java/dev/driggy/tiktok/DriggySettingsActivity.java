/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Экран настроек Driggy: единый слой тем {@link DriggyUiTheme} («Стандартная» и «Material You»),
 * глобальный поиск с подсветкой, 5 быстрых переключателей на главной, 8 подэкранов и простой русский язык.
 */
public final class DriggySettingsActivity extends Activity {

    private static final String TAG = "DriggyUI";
    private static final int REQ_REGION_PICK = 4102;
    private static final int REQ_ONBOARDING = 4103;

    private static final int PAGE_HOME = 0;
    private static final int PAGE_GENERAL = 1;
    private static final int PAGE_PLAYBACK = 2;
    private static final int PAGE_FEED = 3;
    private static final int PAGE_STREAKS = 4;
    private static final int PAGE_APPEARANCE = 5;
    private static final int PAGE_EXTRA = 6;
    private static final int PAGE_ABOUT = 7;
    private static final int PAGE_PROFILE = 8;
    private static final int PAGE_PRIVACY_DATA = 9;
    private static final int PAGE_ADMIN = 10;

    private static final String DRIGGY_VERSION = "1.0";

    private DriggyUiTheme.Spec spec;
    private int currentPage = PAGE_HOME;
    private ScrollView activeScrollView;
    private String searchQuery = "";
    private String highlightedSettingId = "";
    private int navigationDirection;

    private String pausedRegionIso = "";
    private int pausedAccentColor = 0;
    private boolean profileSyncAttempted;

    // Состояние админ-панели
    private String adminSearchInputText = "";
    private String adminTargetUid = "";
    private BadgeHook.SeenProfile adminTargetProfile;
    private boolean adminTargetLoaded;
    private String adminTargetStatus = "";
    private final List<String> adminTargetBadgeIds = new ArrayList<String>();
    private final List<BadgeSyncClient.AdminOwnerEntry> adminOwners = new ArrayList<BadgeSyncClient.AdminOwnerEntry>();
    private boolean adminOwnersLoaded;

    // Диагностика патчей (только для «Подробности для разработчиков»)
    private static volatile Properties cachedRuntimeProps;

    private final Runnable themeObserver = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !isDestroyed()) {
                rebuildScreen(true);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            AppContext.init(getApplicationContext());
            DriggyThemeSkin skin = DriggyThemeSkin.remembered(this);
            setTheme(skin.dark
                    ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(savedInstanceState);

            currentPage = resolveInitialPage(getIntent());
            pausedRegionIso = DriggyConfig.regionIso();
            pausedAccentColor = AccentHook.colour();
            BadgeHook.preload(this);
            DriggyUiTheme.addThemeListener(themeObserver);
            rebuildScreen(false);
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка запуска настроек Driggy", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        DriggyUiTheme.removeThemeListener(themeObserver);
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausedRegionIso = DriggyConfig.regionIso();
        pausedAccentColor = AccentHook.colour();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!pausedRegionIso.equals(DriggyConfig.regionIso())
                || pausedAccentColor != AccentHook.colour()) {
            rebuildScreen(true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_REGION_PICK && resultCode == RESULT_OK) {
            RegionCatalog.RegionEntry picked = RegionCatalog.findByIso(DriggyConfig.regionIso());
            DriggyUiTheme.showSnackbar(
                    this,
                    DriggyConfig.isRegionEnabled()
                            ? ("Регион: " + picked.displayName)
                            : "Регион как в телефоне"
            );
            rebuildScreen(false);
        } else if (requestCode == REQ_ONBOARDING) {
            rebuildScreen(false);
        }
    }

    @Override
    public void onBackPressed() {
        if (currentPage == PAGE_PROFILE) {
            navigationDirection = -1;
            navigateTo(PAGE_GENERAL, "");
            return;
        }
        if (currentPage == PAGE_PRIVACY_DATA) {
            navigationDirection = -1;
            navigateTo(PAGE_ABOUT, "");
            return;
        }
        if (currentPage != PAGE_HOME) {
            navigationDirection = -1;
            navigateTo(PAGE_HOME, "");
            return;
        }
        if (!searchQuery.isEmpty()) {
            searchQuery = "";
            rebuildScreen(false);
            return;
        }
        super.onBackPressed();
    }

    private int resolveInitialPage(Intent intent) {
        if (intent == null) return PAGE_HOME;
        String p = intent.getStringExtra("open_page");
        if (p == null) return PAGE_HOME;
        p = p.trim().toLowerCase(Locale.ROOT);
        if ("general".equals(p)) return PAGE_GENERAL;
        if ("playback".equals(p)) return PAGE_PLAYBACK;
        if ("feed".equals(p)) return PAGE_FEED;
        if ("streaks".equals(p)) return PAGE_STREAKS;
        if ("appearance".equals(p)) return PAGE_APPEARANCE;
        if ("extra".equals(p)) return PAGE_EXTRA;
        if ("about".equals(p)) return PAGE_ABOUT;
        if ("profile".equals(p)) return PAGE_PROFILE;
        if ("privacy_data".equals(p)) return PAGE_PRIVACY_DATA;
        if ("admin".equals(p) && BadgeHook.isCurrentUserAdmin()) return PAGE_ADMIN;
        return PAGE_HOME;
    }

    private void navigateTo(int targetPage, String highlightId) {
        if (targetPage == PAGE_ADMIN && !BadgeHook.isCurrentUserAdmin()) {
            targetPage = PAGE_HOME;
        }
        if (targetPage != currentPage && navigationDirection == 0) navigationDirection = 1;
        currentPage = targetPage;
        highlightedSettingId = highlightId != null ? highlightId : "";
        rebuildScreen(false);
    }

    private void rebuildScreen(boolean preserveScroll) {
        int scrollY = (preserveScroll && activeScrollView != null) ? activeScrollView.getScrollY() : 0;
        spec = DriggyUiTheme.resolve(this);
        DriggyUiTheme.configureSystemBars(this, spec);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        View topTrailing = null;
        if (currentPage == PAGE_PROFILE) {
            topTrailing = DriggyUiTheme.makeTextButton(this, spec, "Обновить", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!DriggyConfig.consentBadgeSelfSync()) {
                        askProfileBadgeConsent(new Runnable() {
                            @Override
                            public void run() {
                                BadgeSyncClient.syncIfDueAsync(DriggySettingsActivity.this, true, new BadgeSyncClient.SyncListener() {
                                    @Override
                                    public void onCompleted(boolean ok, final boolean updated, final String message) {
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                                                if (currentPage == PAGE_PROFILE) rebuildScreen(true);
                                            }
                                        });
                                    }
                                });
                            }
                        });
                        return;
                    }
                    BadgeSyncClient.syncIfDueAsync(DriggySettingsActivity.this, true, new BadgeSyncClient.SyncListener() {
                        @Override
                        public void onCompleted(boolean ok, final boolean updated, final String message) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                                    if (currentPage == PAGE_PROFILE) rebuildScreen(true);
                                }
                            });
                        }
                    });
                }
            });
        }

        switch (currentPage) {
            case PAGE_GENERAL:
                renderGeneralPage(content);
                break;
            case PAGE_PLAYBACK:
                renderPlaybackPage(content);
                break;
            case PAGE_FEED:
                renderFeedPage(content);
                break;
            case PAGE_STREAKS:
                DriggyStreakUi.buildPage(this, content, new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing() && !isDestroyed() && currentPage == PAGE_STREAKS) {
                            rebuildScreen(true);
                        }
                    }
                });
                break;
            case PAGE_APPEARANCE:
                renderAppearancePage(content);
                break;
            case PAGE_EXTRA:
                renderExtraPage(content);
                break;
            case PAGE_ABOUT:
                renderAboutPage(content);
                break;
            case PAGE_PROFILE:
                renderProfilePage(content);
                break;
            case PAGE_PRIVACY_DATA:
                renderPrivacyDataPage(content);
                break;
            case PAGE_ADMIN:
                renderAdminPage(content);
                break;
            case PAGE_HOME:
            default:
                renderHomePage(content);
                break;
        }

        ScrollView[] outScroll = new ScrollView[1];
        boolean useLargeHeader = (currentPage == PAGE_HOME);
        View root = DriggyUiTheme.buildScreenScaffold(
                this,
                spec,
                titleForPage(currentPage),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onBackPressed();
                    }
                },
                topTrailing,
                useLargeHeader,
                content,
                scrollY,
                outScroll
        );
        activeScrollView = outScroll[0];
        int direction = navigationDirection;
        navigationDirection = 0;
        if (direction != 0) {
            root.setAlpha(0f);
            root.setTranslationX(dp(28) * direction);
        }
        setContentView(root);
        if (direction != 0) {
            root.animate().alpha(1f).translationX(0f).setDuration(230L).start();
        }
    }

    private String titleForPage(int page) {
        switch (page) {
            case PAGE_GENERAL: return "Основное";
            case PAGE_PLAYBACK: return "Скачивание и плеер";
            case PAGE_FEED: return "Лента и фильтры";
            case PAGE_STREAKS: return "Огоньки";
            case PAGE_APPEARANCE: return "Оформление";
            case PAGE_EXTRA: return "Дополнительно";
            case PAGE_ABOUT: return "О Driggy";
            case PAGE_PROFILE: return "Профиль и значки";
            case PAGE_PRIVACY_DATA: return "Что мы храним и отправляем";
            case PAGE_ADMIN: return "Панель администратора";
            case PAGE_HOME:
            default: return "Driggy";
        }
    }

    // ------------------- Главный экран: поиск, быстрые функции (5), переходы в подэкраны

    private LinearLayout searchResultsContainer;

    private void renderHomePage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makeSearchField(
                this,
                spec,
                "Поиск по настройкам Driggy",
                searchQuery,
                new DriggyUiTheme.SearchListener() {
                    @Override
                    public void onQueryChanged(String query) {
                        searchQuery = query != null ? query : "";
                        refreshHomeSearchResults();
                    }
                }
        ));

        searchResultsContainer = new LinearLayout(this);
        searchResultsContainer.setOrientation(LinearLayout.VERTICAL);
        parent.addView(searchResultsContainer);

        if (!searchQuery.trim().isEmpty()) {
            refreshHomeSearchResults();
            return;
        }
        renderHomeDefaultBody(searchResultsContainer);
    }

    private void refreshHomeSearchResults() {
        if (searchResultsContainer == null) return;
        searchResultsContainer.removeAllViews();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            renderHomeDefaultBody(searchResultsContainer);
            return;
        }

        List<SearchEntry> all = buildSearchIndex();
        List<View> rows = new ArrayList<View>();
        for (final SearchEntry entry : all) {
            String hay = (entry.title + " " + entry.subtitle + " " + entry.pageName).toLowerCase(Locale.ROOT);
            if (hay.contains(q)) {
                rows.add(DriggyUiTheme.makeNavRow(
                        this,
                        spec,
                        entry.icon,
                        entry.title,
                        entry.pageName + " • " + entry.subtitle,
                        null,
                        null,
                        false,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                navigateTo(entry.page, entry.highlightId);
                            }
                        }
                ));
            }
        }

        searchResultsContainer.addView(DriggyUiTheme.makeSectionHeader(
                this, spec, rows.isEmpty() ? "Ничего не найдено" : ("Найдено: " + rows.size())));
        if (!rows.isEmpty()) {
            DriggyUiTheme.addGroupedRows(this, spec, searchResultsContainer, rows);
        } else {
            searchResultsContainer.addView(DriggyUiTheme.makePageLead(
                    this, spec, "Попробуйте другое слово: например «реклама», «огоньки», «цвет» или «звук»."));
        }
    }

    private void renderHomeDefaultBody(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Быстрые функции"));
        List<View> quickRows = new ArrayList<View>();

        quickRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.SHIELD,
                "Скрывать рекламу",
                null,
                DriggyConfig.hideAds(),
                unavailableIfPatchBroken("feed-filter"),
                false,
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, checked);
                        PlayerHook.resetSkipGuards();
                    }
                }
        ));

        quickRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.DOWNLOAD,
                "Без водяного знака",
                null,
                DriggyConfig.noWatermark(),
                unavailableIfPatchBroken("download-no-watermark"),
                false,
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(DriggyConfig.KEY_NO_WATERMARK, checked);
                    }
                }
        ));

        quickRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.SPEED,
                "Ускорение по удержанию",
                null,
                DriggyConfig.speedLock(),
                unavailableIfPatchBroken("player-enhancements"),
                false,
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(DriggyConfig.KEY_SPEED_LOCK, checked);
                    }
                }
        ));

        quickRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.LIVE,
                "Скрыть кнопку LIVE",
                null,
                DriggyConfig.hideLive(),
                unavailableIfPatchBroken("feed-filter"),
                false,
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_LIVE, checked);
                    }
                }
        ));

        final StreakRuntimeMeta streakMeta = StreakRuntimeMeta.load(this);
        quickRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.FLAME,
                "Автопродление огоньков",
                null,
                StreakStore.isAutoEnabled(this),
                streakMeta.supported ? null : streakMeta.reason,
                false,
                new DriggyUiTheme.BeforeToggleCheck() {
                    @Override
                    public boolean allowToggle(boolean targetChecked) {
                        if (!targetChecked || StreakStore.isConsentGiven(DriggySettingsActivity.this)) {
                            return true;
                        }
                        DriggyUiTheme.showDialog(
                                DriggySettingsActivity.this,
                                spec,
                                DriggyUiTheme.makeIconBadge(DriggySettingsActivity.this, spec,
                                        DriggyUiTheme.IconKind.FLAME, spec.primaryContainer, spec.accent, 42),
                                "Включить автопродление?",
                                "Driggy будет сам отправлять выбранный стикер во все личные чаты, где сейчас есть огонёк (кроме тех, что вы отключите), один раз в сутки.\n\nTikTok может считать автоматическую отправку нарушением правил. Вы используете эту функцию на свой риск. Если телефон усыпил приложение, мы пришлём напоминание «Огонёк скоро погаснет».",
                                null,
                                "Включить",
                                new DriggyUiTheme.DialogAction() {
                                    @Override
                                    public boolean onClick(Dialog dialog) {
                                        StreakStore.setConsentGiven(DriggySettingsActivity.this, true);
                                        StreakStore.setAutoEnabled(DriggySettingsActivity.this, true);
                                        StreakScheduler.rescheduleAll(DriggySettingsActivity.this);
                                        DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Автопродление включено");
                                        rebuildScreen(true);
                                        return true;
                                    }
                                },
                                "Отмена",
                                null
                        );
                        return false;
                    }
                },
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        StreakStore.setAutoEnabled(DriggySettingsActivity.this, checked);
                        if (checked) {
                            StreakScheduler.rescheduleAll(DriggySettingsActivity.this);
                        } else {
                            StreakScheduler.cancelAll(DriggySettingsActivity.this);
                        }
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, quickRows);

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Разделы"));
        List<View> navRows = new ArrayList<View>();

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.GLOBE,
                "Основное", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_GENERAL, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.DOWNLOAD,
                "Скачивание и плеер", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_PLAYBACK, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.FEED,
                "Лента и фильтры", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_FEED, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.FLAME,
                "Огоньки", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_STREAKS, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.PALETTE,
                "Оформление", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_APPEARANCE, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.SLIDERS,
                "Дополнительно", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_EXTRA, "");
                    }
                }));

        navRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.INFO,
                "О Driggy", null, null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_ABOUT, "");
                    }
                }));

        if (BadgeHook.isCurrentUserAdmin()) {
            navRows.add(DriggyUiTheme.makeNavRow(
                    this, spec, DriggyUiTheme.IconKind.LOCK,
                    "Панель администратора", null, null, null, false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            navigateTo(PAGE_ADMIN, "");
                        }
                    }));
        }

        DriggyUiTheme.addGroupedRows(this, spec, parent, navRows);
    }

    // ------------------- Подэкран «Основное»

    private void renderGeneralPage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this, spec, "Выбор страны показа ленты, управление вашими значками и просмотр номера аккаунта."));

        RegionCatalog.RegionEntry reg = RegionCatalog.findByIso(DriggyConfig.regionIso());
        String regValue = DriggyConfig.isRegionEnabled() ? reg.displayName : "Как в телефоне";

        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        String profileSub;
        if (self == null) {
            profileSub = "Сначала откройте свой профиль в TikTok";
        } else {
            List<BadgeHook.BadgeDef> visible = BadgeHook.visibleBadgesForUid(this, self.uid);
            profileSub = visible.isEmpty()
                    ? ("Номер аккаунта: " + self.uid)
                    : ("Показано значков: " + visible.size());
        }

        List<View> rows = new ArrayList<View>();
        rows.add(DriggyUiTheme.makeNavRow(
                this,
                spec,
                DriggyUiTheme.IconKind.GLOBE,
                "Регион",
                "Показывает ленту выбранной страны без смены аккаунта",
                regValue,
                unavailableIfPatchBroken("spoof-region"),
                isHighlighted("region"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivityForResult(
                                new Intent(DriggySettingsActivity.this, DriggyRegionActivity.class),
                                REQ_REGION_PICK);
                    }
                }
        ));

        rows.add(DriggyUiTheme.makeNavRow(
                this,
                spec,
                DriggyUiTheme.IconKind.STAR,
                "Профиль и значки",
                profileSub,
                null,
                unavailableIfPatchBroken("badges"),
                isHighlighted("profile"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_PROFILE, "");
                    }
                }
        ));

        rows.add(DriggyUiTheme.makeActionRow(
                this,
                spec,
                DriggyUiTheme.IconKind.UID,
                "Посмотреть номер аккаунта",
                "Показывает ваш номер аккаунта и просмотренных профилей для копирования",
                "Открыть",
                false,
                unavailableIfPatchBroken("badges"),
                isHighlighted("uid_finder"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAccountNumberSheet();
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, rows);
    }

    // ------------------- Подэкран «Скачивание и плеер»

    private void renderPlaybackPage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this, spec, "Сохранение роликов и звука, управление скоростью удержания и удобством плеера."));

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Скачивание"));
        List<View> dlRows = new ArrayList<View>();
        dlRows.add(boolToggle(
                DriggyUiTheme.IconKind.DOWNLOAD,
                DriggyConfig.KEY_NO_WATERMARK,
                true,
                "Без водяного знака",
                "Скачивает ролики без логотипа TikTok",
                unavailableIfPatchBroken("download-no-watermark"),
                "no_watermark"
        ));
        dlRows.add(boolToggle(
                DriggyUiTheme.IconKind.SLIDERS,
                DriggyConfig.KEY_ALWAYS_SAVE,
                true,
                "Выбор качества перед загрузкой",
                "Показывает выбор высокого, среднего, низкого качества или только звука",
                unavailableIfPatchBroken("download-no-watermark"),
                "always_save"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, dlRows);

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Плеер"));
        List<View> plRows = new ArrayList<View>();
        plRows.add(boolToggle(
                DriggyUiTheme.IconKind.SPEED,
                DriggyConfig.KEY_SPEED_LOCK,
                true,
                "Ускорение по удержанию",
                "Сохраняет ускорение при удержании в обычном плеере",
                unavailableIfPatchBroken("player-enhancements"),
                "speed_lock"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, plRows);

        // Чувствительность отмены ускорения свайпом вниз (Меньше / Средне / Больше)
        LinearLayout cancelCard = DriggyUiTheme.makeCard(this, spec, 16, 14);
        if (isHighlighted("speed_cancel")) {
            cancelCard.setBackground(DriggyUiTheme.makeGroupedRowBackground(this, spec, 0, 1, true));
        }
        TextView csTitle = new TextView(this);
        csTitle.setText("Чувствительность отмены");
        csTitle.setTextColor(spec.text);
        csTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        csTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        cancelCard.addView(csTitle);

        TextView csSub = new TextView(this);
        csSub.setText("Насколько сильно нужно сдвинуть палец вниз, чтобы отменить ускорение");
        csSub.setTextColor(spec.mutedText);
        csSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        csSub.setPadding(0, dp(2), 0, dp(10));
        cancelCard.addView(csSub);

        cancelCard.addView(DriggyUiTheme.makeSegmentedChoice(
                this,
                spec,
                new String[]{"Меньше", "Средне", "Больше"},
                DriggyConfig.speedCancelLevel(),
                new DriggyUiTheme.ToggleChoiceListener() {
                    @Override
                    public void onSelected(int index) {
                        DriggyConfig.setSpeedCancelLevel(index);
                        rebuildScreen(true);
                    }
                }
        ));
        parent.addView(cancelCard);

        List<View> morePl = new ArrayList<View>();
        morePl.add(boolToggle(
                DriggyUiTheme.IconKind.PLAY,
                DriggyConfig.KEY_ALWAYS_SEEKBAR,
                true,
                "Перемотка на любом видео",
                "Показывает полосу перемотки даже на самых коротких роликах",
                unavailableIfPatchBroken("player-enhancements"),
                "seekbar"
        ));
        morePl.add(boolToggle(
                DriggyUiTheme.IconKind.CHAPTERS,
                DriggyConfig.KEY_VIDEO_CHAPTERS,
                true,
                "Части видео на полосе перемотки",
                "Показывает точки перехода к моментам ролика. Список роликов с оглавлением обновляется не чаще раза в 30 минут, проверка идёт на телефоне.",
                unavailableIfPatchBroken("player-enhancements"),
                "chapters"
        ));
        if (BadgeHook.isCurrentUserTesterOrDeveloper(this)) {
            morePl.add(boolToggleWithConsent(
                    DriggyUiTheme.IconKind.CHAPTERS,
                    DriggyConfig.KEY_CHAPTERS_EDITOR_ENABLED,
                    false,
                    "Редактор частей видео (для тестеров)",
                    "Позволяет делить ролик на части вручную или через ИИ. Кадры и описание ролика отправляются на сервер Driggy и в Google, а готовые части видят все.",
                    DriggyConfig.consentChaptersCreate(),
                    "Разрешить редактор частей?",
                    "Чтобы создавать и сохранять оглавление роликов, на сервер Driggy (и в Google при авторазбивке) отправляются номер вашего аккаунта, кадры и описание видео. Готовые части станут видны всем зрителям.",
                    new Runnable() {
                        @Override
                        public void run() {
                            DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_CHAPTERS_CREATE, true);
                        }
                    },
                    unavailableIfPatchBroken("share-report-ad"),
                    "chapters_editor"
            ));
        }
        morePl.add(boolToggle(
                DriggyUiTheme.IconKind.MUTE,
                DriggyConfig.KEY_MUTE_ON_START,
                false,
                "Запуск без звука",
                "Выключает громкость мультимедиа при открытии TikTok",
                null,
                "mute_start"
        ));
        morePl.add(boolToggle(
                DriggyUiTheme.IconKind.HEART_OFF,
                DriggyConfig.KEY_ANTI_DOUBLE_LIKE,
                false,
                "Защита от случайного лайка",
                "Отключает лайк двойным нажатием на видео",
                unavailableIfPatchBroken("player-enhancements"),
                "double_like"
        ));
        morePl.add(boolToggle(
                DriggyUiTheme.IconKind.SEARCH,
                DriggyConfig.KEY_HIDE_PAUSE_SEARCH,
                false,
                "Скрыть поиск на паузе",
                "Убирает кнопку поиска, когда вы ставите ролик на паузу",
                unavailableIfPatchBroken("player-enhancements"),
                "pause_search"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, morePl);
    }

    // ------------------- Подэкран «Лента и фильтры»

    private void renderFeedPage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this, spec, "Убирайте рекламу, прямые эфиры и ненужные категории из ленты рекомендаций."));

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Фильтр роликов"));
        List<View> feedRows = new ArrayList<View>();
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.SHIELD,
                DriggyConfig.KEY_HIDE_ADS,
                true,
                "Скрывать рекламу",
                "Автоматически пропускает рекламные ролики в ленте",
                unavailableIfPatchBroken("feed-filter"),
                "hide_ads"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.EYE_OFF,
                DriggyConfig.KEY_HIDE_AI_CONTENT,
                false,
                "Скрывать ролики от ИИ",
                "Пропускает видео, которые TikTok пометил как созданные с помощью ИИ",
                unavailableIfPatchBroken("feed-filter"),
                "hide_ai"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.LIVE,
                DriggyConfig.KEY_HIDE_LIVE,
                false,
                "Скрыть кнопку LIVE",
                "Убирает кнопку прямых эфиров на главном экране",
                unavailableIfPatchBroken("feed-filter"),
                "hide_live_btn"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.LIVE,
                DriggyConfig.KEY_HIDE_TOP_LIVE,
                false,
                "Скрывать эфиры в ленте",
                "Автоматически перелистывает прямые трансляции",
                unavailableIfPatchBroken("feed-filter"),
                "hide_top_live"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.PHOTO,
                DriggyConfig.KEY_HIDE_PHOTOS,
                false,
                "Скрывать фоторежим",
                "Пропускает публикации с набором фотографий",
                unavailableIfPatchBroken("feed-filter"),
                "hide_photos"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.CLIP_SHORT,
                DriggyConfig.KEY_HIDE_SHORT_CLIPS,
                false,
                "Скрывать короткие клипы",
                "Пропускает видео короче 5 секунд",
                unavailableIfPatchBroken("feed-filter"),
                "hide_short"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.REPOST,
                DriggyConfig.KEY_HIDE_REPOSTS,
                false,
                "Скрывать репосты",
                "Убирает чужие репосты из общей ленты",
                unavailableIfPatchBroken("feed-filter"),
                "hide_reposts"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.MIC,
                DriggyConfig.KEY_HIDE_AUTO_DUB,
                false,
                "Отключить автоперевод речи",
                "Оставляет оригинальную звуковую дорожку вместо дубляжа",
                unavailableIfPatchBroken("feed-filter"),
                "hide_autodub"
        ));
        feedRows.add(boolToggle(
                DriggyUiTheme.IconKind.INFO,
                DriggyConfig.KEY_HIDE_SHOP,
                false,
                "Скрывать магазин",
                "Убирает кнопки и вкладку покупок TikTok",
                unavailableIfPatchBroken("feed-filter"),
                "hide_shop"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, feedRows);

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Помощь фильтру рекламы"));
        List<View> adHelpRows = new ArrayList<View>();
        String shareErr = (!ShareHook.isSupported(this) || unavailableIfPatchBroken("share-report-ad") != null)
                ? ("Не работает в этой версии TikTok (" + DriggyUiTheme.resolveTikTokVersion(this) + ")")
                : null;
        adHelpRows.add(boolToggleWithConsent(
                DriggyUiTheme.IconKind.SHIELD,
                DriggyConfig.KEY_REPORT_AD_SHARE,
                false,
                "Кнопка «Сообщить о рекламе»",
                "В меню «Поделиться» можно вырезать фрагмент для проверки. Отрывок уйдёт через сервер Driggy в сервис Google и не сохранится.",
                DriggyConfig.consentAdReport(),
                "Разрешить отправку фрагментов?",
                "При проверке рекламы выбранный отрывок видео передаётся через сервер Driggy в сервис Google только для разового анализа и не сохраняется.",
                new Runnable() {
                    @Override
                    public void run() {
                        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_AD_REPORT, true);
                    }
                },
                shareErr,
                "report_ad_share"
        ));
        adHelpRows.add(boolToggleWithConsent(
                DriggyUiTheme.IconKind.CHECK,
                DriggyConfig.KEY_AD_DATASET_CONTRIBUTE,
                false,
                "Помогать улучшать фильтр рекламы",
                "Сохраняет на сервере Driggy только время рекламного отрезка и итог проверки. Сам ролик и номер автора не сохраняются.",
                DriggyConfig.consentAdReport(),
                "Помогать фильтру рекламы?",
                "Разработчики получат только время начала и конца рекламы в ролике и результат проверки — без видеофрагмента и номера автора.",
                new Runnable() {
                    @Override
                    public void run() {
                        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_AD_REPORT, true);
                    }
                },
                shareErr,
                "ad_dataset"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, adHelpRows);

        // Таймер перерыва в ленте
        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Таймер перерыва в ленте"));
        LinearLayout focusCard = DriggyUiTheme.makeCard(this, spec, 16, 14);
        if (isHighlighted("focus_timer")) {
            focusCard.setBackground(DriggyUiTheme.makeGroupedRowBackground(this, spec, 0, 1, true));
        }
        TextView fLead = new TextView(this);
        fLead.setText("Напомнит отдохнуть, если вы долго смотрите ленту подряд");
        fLead.setTextColor(spec.mutedText);
        fLead.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        fLead.setPadding(0, 0, 0, dp(10));
        focusCard.addView(fLead);

        final int[] limits = new int[]{0, 15, 30, 45, 60};
        final String[] labels = new String[]{"Выкл", "15 м", "30 м", "45 м", "60 м"};
        int activeMin = DriggyConfig.focusLimitMinutes();
        int activeIdx = 0;
        for (int i = 0; i < limits.length; i++) {
            if (limits[i] == activeMin) {
                activeIdx = i;
                break;
            }
        }
        focusCard.addView(DriggyUiTheme.makeSegmentedChoice(
                this, spec, labels, activeIdx,
                new DriggyUiTheme.ToggleChoiceListener() {
                    @Override
                    public void onSelected(int index) {
                        int val = limits[Math.max(0, Math.min(limits.length - 1, index))];
                        DriggyConfig.setFocusLimitMinutes(val);
                        DriggySettingsInjector.resetFocusCounter();
                        DriggyUiTheme.showSnackbar(
                                DriggySettingsActivity.this,
                                val == 0 ? "Таймер перерыва выключен" : ("Напоминание каждые " + val + " мин")
                        );
                        rebuildScreen(true);
                    }
                }
        ));
        parent.addView(focusCard);
    }

    // ------------------- Подэкран «Оформление»

    private static final String[] READY_COLOR_NAMES = new String[]{
            "Мятный", "Синий", "Коралловый", "Фиолетовый", "Янтарный", "Розовый TikTok"
    };
    private static final int[] READY_COLOR_VALUES = new int[]{
            0xFF2E7D5B, 0xFF1A73E8, 0xFFE5534B, 0xFF7B57E8, 0xFFC77700, 0xFFFE2C55
    };

    private void renderAppearancePage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this, spec, "Выберите между привычным оформлением TikTok и темой Material You. Изменения применяются сразу."));

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Тема настроек"));
        parent.addView(DriggyUiTheme.makeThemePreviewSelector(
                this,
                spec,
                new DriggyUiTheme.ThemePickedListener() {
                    @Override
                    public void onThemePicked(int themeMode) {
                        if (DriggyConfig.uiThemeMode() != themeMode) {
                            DriggyConfig.setUiThemeMode(themeMode);
                        }
                    }
                }
        ));

        boolean isM3 = DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU;
        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Цвета и фон"));

        if (!isM3) {
            LinearLayout infoCard = DriggyUiTheme.makeCard(this, spec, 16, 14);
            TextView tv = new TextView(this);
            tv.setText("В теме «Стандартная» используется родной акцент и фон TikTok. Чтобы выбрать цвета из обоев или свой цвет, включите «Material You» выше.");
            tv.setTextColor(spec.mutedText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            infoCard.addView(tv);
            parent.addView(infoCard);

            List<View> lockedRow = new ArrayList<View>();
            lockedRow.add(DriggyUiTheme.makeNavRow(
                    this,
                    spec,
                    DriggyUiTheme.IconKind.PALETTE,
                    "Акцентный цвет",
                    "Доступно только в теме «Material You»",
                    "TikTok",
                    null,
                    false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            DriggyUiTheme.showSnackbar(
                                    DriggySettingsActivity.this,
                                    "Включите тему «Material You», чтобы менять цвета");
                        }
                    }
            ));
            DriggyUiTheme.addGroupedRows(this, spec, parent, lockedRow);
        } else {
            List<View> m3Rows = new ArrayList<View>();
            m3Rows.add(DriggyUiTheme.makeToggleRow(
                    this,
                    spec,
                    DriggyUiTheme.IconKind.PALETTE,
                    "Чистый чёрный фон в тёмной теме",
                    "Подходит для экранов с глубоким чёрным (AMOLED)",
                    DriggyConfig.amoledDark(),
                    null,
                    isHighlighted("amoled"),
                    null,
                    new DriggyUiTheme.ToggleListener() {
                        @Override
                        public void onChanged(boolean checked) {
                            DriggyConfig.setAmoledDark(checked);
                            DriggyUiTheme.notifyThemeChanged();
                        }
                    }
            ));

            boolean dynSupported = Build.VERSION.SDK_INT >= 31;
            boolean isDyn = dynSupported && DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU;
            m3Rows.add(DriggyUiTheme.makeActionRow(
                    this,
                    spec,
                    DriggyUiTheme.IconKind.PALETTE,
                    "Цвета из обоев",
                    dynSupported
                            ? "Подбирает палитру автоматически под ваши обои"
                            : "Работает на Android 12 и выше",
                    isDyn ? "Выбран" : (dynSupported ? "Включить" : "Нет"),
                    false,
                    null,
                    isDyn,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (Build.VERSION.SDK_INT < 31) {
                                DriggyUiTheme.showSnackbar(
                                        DriggySettingsActivity.this,
                                        "Цвета из обоев доступны с Android 12");
                                return;
                            }
                            DriggyConfig.setAccentMaterialYou();
                            DriggyUiTheme.notifyThemeChanged();
                        }
                    }
            ));
            DriggyUiTheme.addGroupedRows(this, spec, parent, m3Rows);

            parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Готовые цвета"));
            List<View> colorRows = new ArrayList<View>();
            int curRaw = DriggyConfig.storedAccentColor();
            boolean customMode = DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_CUSTOM;
            for (int i = 0; i < READY_COLOR_VALUES.length; i++) {
                final int clr = READY_COLOR_VALUES[i];
                final boolean sel = customMode && (curRaw == clr);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(52));
                row.setPadding(dp(14), dp(10), dp(14), dp(10));
                if (sel) row.setTag(0x4452484C, Boolean.TRUE);

                View dot = new View(this);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(0xFF000000 | clr);
                dot.setBackground(gd);
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(28), dp(28));
                dLp.rightMargin = dp(12);
                row.addView(dot, dLp);

                TextView tv = new TextView(this);
                tv.setText(READY_COLOR_NAMES[i]);
                tv.setTextColor(spec.text);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (sel) {
                    row.addView(DriggyUiTheme.makeIconBadge(
                            this, spec, DriggyUiTheme.IconKind.CHECK, spec.accent, spec.onAccent, 24));
                }
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        DriggyConfig.setAccentCustom(clr);
                        DriggyUiTheme.notifyThemeChanged();
                    }
                });
                colorRows.add(row);
            }

            colorRows.add(DriggyUiTheme.makeActionRow(
                    this,
                    spec,
                    DriggyUiTheme.IconKind.PALETTE,
                    "Свой цвет",
                    "Укажите точный код цвета, например #FE2C55",
                    "Задать",
                    false,
                    null,
                    isHighlighted("custom_color"),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openCustomColorDialog();
                        }
                    }
            ));
            DriggyUiTheme.addGroupedRows(this, spec, parent, colorRows);
        }

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Значок приложения"));
        List<View> disguiseRows = new ArrayList<View>();
        disguiseRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.DISGUISE,
                "Обычный значок и название TikTok",
                "Меняет иконку «Driggy» на рабочем столе на стандартную «TikTok». После переключения приложение закроется.",
                DriggyConfig.disguiseAsTikTok(),
                null,
                isHighlighted("disguise"),
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        AppIconSwitcher.applyDisguise(DriggySettingsActivity.this, checked, DriggySettingsActivity.this);
                        DriggyUiTheme.showSnackbar(
                                DriggySettingsActivity.this,
                                checked
                                        ? "Включён обычный значок и название TikTok"
                                        : "Возвращён значок и название Driggy"
                        );
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, disguiseRows);
    }

    private void openCustomColorDialog() {
        final EditText input = DriggyUiTheme.makeInputField(
                this, spec, "#FE2C55", String.format("#%06X", 0xFFFFFF & spec.accent));
        DriggyUiTheme.showDialog(
                this,
                spec,
                null,
                "Свой цвет",
                "Введите код цвета, например #FE2C55",
                input,
                "Применить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        String raw = input.getText().toString().trim();
                        if (!raw.startsWith("#")) raw = "#" + raw;
                        try {
                            int parsed = Color.parseColor(raw);
                            DriggyConfig.setAccentCustom(0xFF000000 | (parsed & 0x00FFFFFF));
                            DriggyUiTheme.notifyThemeChanged();
                            return true;
                        } catch (Throwable ignored) {
                            DriggyUiTheme.showSnackbar(
                                    DriggySettingsActivity.this,
                                    "Неверный код цвета. Пример: #FE2C55");
                            return false;
                        }
                    }
                },
                "Отмена",
                null
        );
    }

    // ------------------- Подэкран «Дополнительно»

    private void renderExtraPage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this, spec, "Очистка ссылок, удобная работа с комментариями, эмодзи и голосовой поиск на русском."));

        List<View> rows = new ArrayList<View>();
        rows.add(boolToggle(
                DriggyUiTheme.IconKind.LINK,
                DriggyConfig.KEY_CLEAN_SHARE_LINKS,
                true,
                "Чистые ссылки",
                "Удаляет лишние параметры отслеживания при копировании и отправке ссылок",
                unavailableIfPatchBroken("privacy-and-comments"),
                "clean_links"
        ));
        rows.add(boolToggle(
                DriggyUiTheme.IconKind.COPY,
                DriggyConfig.KEY_COPY_COMMENTS,
                true,
                "Копировать комментарии",
                "Позволяет копировать текст любого комментария",
                unavailableIfPatchBroken("privacy-and-comments"),
                "copy_comments"
        ));
        rows.add(boolToggle(
                DriggyUiTheme.IconKind.REPOST,
                DriggyConfig.KEY_COMMENT_REPOST,
                true,
                "Делиться комментарием",
                "Отправляет текст комментария через системное меню «Поделиться»",
                unavailableIfPatchBroken("privacy-and-comments"),
                "comment_repost"
        ));
        rows.add(boolToggleWithConsent(
                DriggyUiTheme.IconKind.MIC,
                DriggyConfig.KEY_RUSSIAN_VOICE_SEARCH,
                false,
                "Русский голосовой поиск",
                "Запись вашего голоса (до 12 секунд) отправляется через сервер Driggy в сервис Google для распознавания речи. На сервере Driggy запись не сохраняется.",
                DriggyConfig.consentVoiceSearch(),
                "Включить русский голосовой поиск?",
                "Запись вашего голоса (до 12 секунд) отправляется через сервер Driggy в сервис Google для распознавания речи. На сервере Driggy запись не сохраняется.\n\nБез разрешения откроется обычный голосовой поиск TikTok.",
                new Runnable() {
                    @Override
                    public void run() {
                        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_VOICE_SEARCH, true);
                    }
                },
                unavailableIfPatchBroken("voice-search-ru"),
                "voice_ru"
        ));
        rows.add(boolToggle(
                DriggyUiTheme.IconKind.SMILE,
                DriggyConfig.KEY_TIKTOK_NEW_EMOJIS,
                false,
                "Дополнительные эмодзи",
                "Включает набор новых встроенных эмодзи TikTok (нужен перезапуск приложения)",
                unavailableIfPatchBroken("feed-filter"),
                "new_emojis"
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, rows);
    }

    // ------------------- Подэкран «О Driggy»

    private void renderAboutPage(LinearLayout parent) {
        String tiktokVersion = DriggyUiTheme.resolveTikTokVersion(this);
        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Версия"));
        List<View> verRows = new ArrayList<View>();
        verRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.INFO,
                "Версия Driggy", null, tiktokVersion + " • " + DRIGGY_VERSION, null, false, null));
        verRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.PLAY,
                "Версия TikTok", null, tiktokVersion, null, false, null));
        DriggyUiTheme.addGroupedRows(this, spec, parent, verRows);

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Управление и конфиденциальность"));
        List<View> actRows = new ArrayList<View>();
        actRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.PRIVACY,
                "Что мы храним и отправляем",
                "Честный список всех отправок на сервер и удаление ваших данных",
                null, null, isHighlighted("privacy_data"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        navigateTo(PAGE_PRIVACY_DATA, "");
                    }
                }));

        actRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.SLIDERS,
                "Пройти быструю настройку снова",
                "Откроет пошаговую настройку темы, региона и быстрых функций",
                null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent i = new Intent(DriggySettingsActivity.this, DriggyOnboardingActivity.class);
                        i.putExtra(DriggyOnboardingActivity.EXTRA_REPLAY, true);
                        startActivityForResult(i, REQ_ONBOARDING);
                    }
                }));

        actRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.REFRESH,
                "Проверить обновления",
                UpdateChecker.isRepoConfigured()
                        ? "Проверить выход новой версии Driggy"
                        : "Страница релизов откроется при настройке репозитория",
                null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Проверяем обновления...");
                        UpdateChecker.checkLatestAsync(new UpdateChecker.Callback() {
                            @Override
                            public void onResult(final UpdateChecker.Result res) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (res == null || !res.ok) {
                                            DriggyUiTheme.showSnackbar(
                                                    DriggySettingsActivity.this,
                                                    (res != null && res.message != null && !res.message.isEmpty())
                                                            ? res.message
                                                            : "Не удалось проверить обновления");
                                            return;
                                        }
                                        boolean hasTag = res.latestTag != null && !res.latestTag.isEmpty();
                                        boolean hasLink = res.releaseUrl != null && !res.releaseUrl.isEmpty();
                                        String body = hasTag
                                                ? ("Доступна версия " + res.latestTag + "\n\n" + res.message)
                                                : res.message;
                                        DriggyUiTheme.showDialog(
                                                DriggySettingsActivity.this,
                                                spec,
                                                null,
                                                hasTag ? "Обновления Driggy" : "Проверка обновлений",
                                                body,
                                                null,
                                                hasLink ? "Открыть страницу" : "Готово",
                                                hasLink ? new DriggyUiTheme.DialogAction() {
                                                    @Override
                                                    public boolean onClick(Dialog dialog) {
                                                        openExternalUrl(res.releaseUrl);
                                                        return true;
                                                    }
                                                } : null,
                                                hasLink ? "Закрыть" : null,
                                                null
                                        );
                                    }
                                });
                            }
                        });
                    }
                }));

        actRows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.OPEN_IN_NEW,
                "Исходный код и лицензия",
                "Открытый код по лицензии GNU GPL 3.0",
                null, null, false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String url = UpdateChecker.repositoryHtmlUrl();
                        if (!url.isEmpty()) {
                            openExternalUrl(url);
                        } else {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Лицензия: GNU GPL 3.0");
                        }
                    }
                }));

        actRows.add(DriggyUiTheme.makeActionRow(
                this, spec, DriggyUiTheme.IconKind.CODE,
                "Подробности для разработчиков",
                "Техническое состояние модулей на этой версии TikTok",
                "Показать",
                false,
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openDeveloperDetailsDialog();
                    }
                }));
        DriggyUiTheme.addGroupedRows(this, spec, parent, actRows);
    }

    private void openDeveloperDetailsDialog() {
        Properties props = loadRuntimeProps();
        StringBuilder sb = new StringBuilder();
        sb.append("TikTok version: ").append(DriggyUiTheme.resolveTikTokVersion(this)).append('\n');
        sb.append("Android SDK: ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("Relay endpoint: ").append(DriggyConfig.backendBaseUrl()).append("\n\n");

        StreakRuntimeMeta sm = StreakRuntimeMeta.load(this);
        sb.append("Streaks runtime: ").append(sm.supported ? "OK" : ("UNSUPPORTED — " + sm.reason)).append('\n');
        sb.append("Share hook ready: ").append(ShareHook.isSupported(this)).append("\n\n");

        if (props.isEmpty()) {
            sb.append("assets/driggy_runtime.properties: не загружен или пуст\n");
        } else {
            List<String> keys = new ArrayList<String>();
            Enumeration<?> en = props.propertyNames();
            while (en.hasMoreElements()) {
                String k = String.valueOf(en.nextElement());
                if (k.startsWith("patch.") && k.endsWith(".status")) {
                    keys.add(k);
                }
            }
            Collections.sort(keys);
            for (String k : keys) {
                String id = k.substring("patch.".length(), k.length() - ".status".length());
                String status = props.getProperty(k, "?");
                String repl = props.getProperty("patch." + id + ".replacements", "?");
                String miss = props.getProperty("patch." + id + ".missing", "");
                String det = props.getProperty("patch." + id + ".details", "");
                sb.append("• ").append(id).append(": ").append(status).append(" (repl=").append(repl).append(")");
                if (!miss.isEmpty()) sb.append("\n  missing: ").append(miss);
                if (!det.isEmpty()) sb.append("\n  ").append(det);
                sb.append('\n');
            }
        }

        final String dump = sb.toString().trim();
        DriggyUiTheme.showDialog(
                this,
                spec,
                null,
                "Подробности для разработчиков",
                dump,
                null,
                "Копировать",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Driggy Diagnostics", dump));
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Диагностика скопирована");
                        }
                        return true;
                    }
                },
                "Закрыть",
                null
        );
    }

    // ------------------- Подэкран «Что мы храним и отправляем» + «Удалить мои данные»

    private void renderPrivacyDataPage(LinearLayout parent) {
        parent.addView(DriggyUiTheme.makePageLead(
                this,
                spec,
                "Ниже описано простым языком, какие данные уходят с телефона и сохраняются ли они на сервере."
        ));

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Функции с выходом в сеть"));
        List<View> rows = new ArrayList<View>();

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.STAR,
                "Общий список значков",
                "В списке хранятся хеши номеров аккаунтов, проверка идёт на вашем телефоне. Ваш номер на сервер не уходит.",
                "По запросу", null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.USER,
                "Ваши значки и «Ранний пользователь»",
                "Номер аккаунта, видимость и главный значок сохраняются на driggy-api.vercel.app и восстанавливаются после входа в аккаунт. Можно отключить и удалить эти данные.",
                DriggyConfig.consentBadgeSelfSync() ? "Разрешено" : "Выключено",
                null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.MIC,
                "Русский голосовой поиск",
                "Запись вашего голоса (до 12 секунд) отправляется через сервер Driggy в Google для распознавания и не сохраняется.",
                DriggyConfig.consentVoiceSearch() ? "Разрешено" : "Выключено",
                null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.SHIELD,
                "Сообщить о рекламе",
                "Выбранный отрывок уходит в Google через сервер Driggy только для разовой проверки и сразу удаляется.",
                DriggyConfig.consentAdReport() ? "Разрешено" : "Выключено",
                null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.CHECK,
                "Помощь фильтру рекламы",
                "Сохраняются только время начала и конца рекламы и результат проверки — без видео и без номера автора.",
                DriggyConfig.adDatasetContribute() ? "Включено" : "Выключено",
                null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.CHAPTERS,
                "Просмотр частей видео",
                "С сервера загружается общий список роликов с оглавлением не чаще раза в 30 минут. История ваших просмотров не отправляется.",
                "По списку", null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.CHAPTERS,
                "Создание и правка частей",
                "Только для тестеров и разработчиков: номер вашего аккаунта, кадры и описание ролика уходят на сервер Driggy и в Google, готовые части сохраняются.",
                DriggyConfig.consentChaptersCreate() ? "Разрешено" : "Выключено",
                null, false, null));

        rows.add(DriggyUiTheme.makeNavRow(
                this, spec, DriggyUiTheme.IconKind.REFRESH,
                "Проверка обновлений и локальные функции",
                "Проверка версии заходит на GitHub. Огоньки, регион, скачивание и темы работают только внутри телефона.",
                "На устройстве", null, false, null));

        DriggyUiTheme.addGroupedRows(this, spec, parent, rows);

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Ваши права"));
        List<View> delRows = new ArrayList<View>();
        delRows.add(DriggyUiTheme.makeActionRow(
                this,
                spec,
                DriggyUiTheme.IconKind.DELETE,
                "Удалить мои данные",
                "Удаляет с сервера записи о вашем номере аккаунта (настройки значков и раннего пользователя) и отзывает все разрешения.",
                "Удалить",
                true,
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmAndDeleteMyData();
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, delRows);
    }

    private void confirmAndDeleteMyData() {
        DriggyUiTheme.showDialog(
                this,
                spec,
                DriggyUiTheme.makeIconBadge(this, spec, DriggyUiTheme.IconKind.DELETE, spec.dangerBg, spec.dangerFg, 42),
                "Удалить ваши данные?",
                "Настройки показа значков и отметка «Ранний пользователь» для вашего номера аккаунта будут удалены с сервера Driggy, а все разрешения на отправку голоса, видео и номера аккаунта — сброшены.",
                null,
                "Удалить мои данные",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
                        final String uid = self != null ? self.uid : DriggyConfig.lastSelfUid();
                        DriggyConfig.revokeAllPrivacyConsentsAndClearSelfData();
                        if (uid != null && !uid.trim().isEmpty()) {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Удаляем записи на сервере...");
                            BadgeSyncClient.deleteMyServerDataAsync(
                                    DriggySettingsActivity.this,
                                    uid,
                                    new BadgeSyncClient.SyncListener() {
                                        @Override
                                        public void onCompleted(final boolean ok, boolean updated, final String message) {
                                            runOnUiThread(new Runnable() {
                                                @Override
                                                public void run() {
                                                    BadgeHook.refreshTrackedViews();
                                                    DriggyUiTheme.showSnackbar(
                                                            DriggySettingsActivity.this,
                                                            ok ? "Ваши данные удалены с сервера, разрешения отозваны." : message
                                                    );
                                                    rebuildScreen(true);
                                                }
                                            });
                                        }
                                    }
                            );
                        } else {
                            BadgeHook.refreshTrackedViews();
                            DriggyUiTheme.showSnackbar(
                                    DriggySettingsActivity.this,
                                    "Все разрешения отозваны и данные очищены на телефоне."
                            );
                            rebuildScreen(true);
                        }
                        return true;
                    }
                },
                "Отмена",
                null
        );
    }

    // ------------------- Подэкран «Профиль и значки»

    private void renderProfilePage(LinearLayout parent) {
        final BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();

        if (!DriggyConfig.consentBadgeSelfSync()) {
            LinearLayout consentCard = DriggyUiTheme.makeBanner(
                    this,
                    spec,
                    DriggyUiTheme.BannerKind.WARNING,
                    "Синхронизация ваших значков выключена",
                    "Чтобы получать значок «Ранний пользователь» и сохранять выбранный главный значок на сервере, нужно ваше разрешение на отправку номера аккаунта."
            );
            TextView allowBtn = DriggyUiTheme.makePrimaryButton(this, spec, "Разрешить", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askProfileBadgeConsent(new Runnable() {
                        @Override
                        public void run() {
                            BadgeSyncClient.syncIfDueAsync(DriggySettingsActivity.this, true, new BadgeSyncClient.SyncListener() {
                                @Override
                                public void onCompleted(boolean ok, boolean updated, final String message) {
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                                            if (currentPage == PAGE_PROFILE) rebuildScreen(true);
                                        }
                                    });
                                }
                            });
                        }
                    });
                }
            });
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = dp(8);
            consentCard.addView(allowBtn, aLp);
            parent.addView(consentCard);
        } else if (!profileSyncAttempted
                && (BadgeSyncClient.lastSyncTimestampMs() == 0L || BadgeSyncClient.consumePostUpdateResyncNeeded())) {
            profileSyncAttempted = true;
            BadgeSyncClient.syncIfDueAsync(this, true, new BadgeSyncClient.SyncListener() {
                @Override
                public void onCompleted(boolean ok, final boolean updated, final String message) {
                    if (!updated) return;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing() && !isDestroyed() && currentPage == PAGE_PROFILE) {
                                rebuildScreen(true);
                            }
                        }
                    });
                }
            });
        }

        // Карточка аккаунта
        LinearLayout accountCard = DriggyUiTheme.makeCard(this, spec, 16, 14);
        TextView accTitle = new TextView(this);
        accTitle.setTextColor(spec.text);
        accTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        accTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        TextView accSub = new TextView(this);
        accSub.setTextColor(spec.mutedText);
        accSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f);
        accSub.setPadding(0, dp(3), 0, 0);

        if (self != null) {
            String handleStr = !self.handle.isEmpty() ? ("@" + self.handle) : "Профиль TikTok";
            accTitle.setText(handleStr);
            accSub.setText("Номер аккаунта: " + self.uid
                    + "\nВ списке хранятся хеши номеров аккаунтов, проверка идёт на вашем телефоне.");
            accountCard.addView(accTitle);
            accountCard.addView(accSub);
        } else {
            accTitle.setText("Номер аккаунта не определён");
            accSub.setText("Откройте свою страницу профиля в TikTok, чтобы появились ваши значки.");
            accountCard.addView(accTitle);
            accountCard.addView(accSub);
            TextView findBtn = DriggyUiTheme.makeTonalButton(this, spec, "Посмотреть номер аккаунта", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAccountNumberSheet();
                }
            });
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = dp(8);
            accountCard.addView(findBtn, fLp);
        }
        parent.addView(accountCard);

        final List<BadgeHook.BadgeDef> myBadges = self != null
                ? BadgeHook.badgesForUid(this, self.uid)
                : Collections.<BadgeHook.BadgeDef>emptyList();
        final List<BadgeHook.BadgeDef> visibleBadges = self != null
                ? BadgeHook.visibleBadgesForUid(this, self.uid)
                : Collections.<BadgeHook.BadgeDef>emptyList();
        String primaryId = DriggyConfig.primaryBadgeId();

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Показ значков"));
        List<View> toggleRows = new ArrayList<View>();
        toggleRows.add(DriggyUiTheme.makeToggleRow(
                this,
                spec,
                DriggyUiTheme.IconKind.STAR,
                "Показывать значки рядом с никами",
                "В профиле, ленте, комментариях и чатах по общему списку",
                DriggyConfig.badgesEnabled(),
                null,
                false,
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBadgesEnabled(checked);
                        BadgeHook.refreshTrackedViews();
                        rebuildScreen(true);
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, toggleRows);

        parent.addView(DriggyUiTheme.makeSectionHeader(
                this, spec, "Ваши значки (" + visibleBadges.size() + "/" + myBadges.size() + ")"));

        if (myBadges.isEmpty()) {
            LinearLayout empty = DriggyUiTheme.makeCard(this, spec, 16, 14);
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText(self == null
                    ? (DriggyConfig.isEarlyUserPromoActive()
                            ? "После определения номера аккаунта и разрешения синхронизации вы получите значок «Ранний пользователь» (акция действует до 1 января)."
                            : "После определения номера аккаунта здесь появятся ваши значки.")
                    : ("У номера аккаунта " + self.uid + " пока нет выданных значков."));
            tvEmpty.setTextColor(spec.mutedText);
            tvEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            empty.addView(tvEmpty);
            parent.addView(empty);
        } else {
            for (int i = 0; i < myBadges.size(); i++) {
                final BadgeHook.BadgeDef badge = myBadges.get(i);
                final boolean isVisible = DriggyConfig.isBadgeVisible(badge.id);
                final boolean isPrimary = isVisible && badge.id.equals(primaryId);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                row.setBackground(DriggyUiTheme.makeGroupedRowBackground(
                        this, spec, i, myBadges.size(), isPrimary));

                Bitmap bmp = BadgeHook.loadBadgeBitmap(this, badge, dp(36));
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setAlpha(isVisible ? 1f : 0.4f);
                row.addView(iv, new LinearLayout.LayoutParams(dp(38), dp(38)));

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cLp.leftMargin = dp(12);
                cLp.rightMargin = dp(8);

                TextView tvT = new TextView(this);
                tvT.setText(badge.title);
                tvT.setTextColor(spec.text);
                tvT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                tvT.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                col.addView(tvT);

                TextView tvS = new TextView(this);
                tvS.setText(isPrimary ? "Главный значок • показан первым" : (isVisible ? "Показан рядом с именем" : "Скрыт"));
                tvS.setTextColor(isPrimary ? spec.accent : spec.mutedText);
                tvS.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                col.addView(tvS);

                TextView priBtn = DriggyUiTheme.makeTextButton(
                        this,
                        spec,
                        isPrimary ? "★ Главный" : "☆ Сделать главным",
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (isPrimary) {
                                    DriggyConfig.setPrimaryBadgeId("");
                                } else {
                                    DriggyConfig.setBadgeVisible(badge.id, true);
                                    DriggyConfig.setPrimaryBadgeId(badge.id);
                                }
                                BadgeHook.refreshTrackedViews();
                                rebuildScreen(true);
                            }
                        }
                );
                priBtn.setPadding(0, dp(4), dp(8), dp(2));
                col.addView(priBtn);
                row.addView(col, cLp);

                row.addView(DriggyUiTheme.makeToggle(this, spec, isVisible, new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBadgeVisible(badge.id, checked);
                        BadgeHook.refreshTrackedViews();
                        rebuildScreen(true);
                    }
                }));

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = i < myBadges.size() - 1 ? dp(2) : dp(8);
                parent.addView(row, rLp);
            }
        }
    }

    private void askProfileBadgeConsent(final Runnable onAllowed) {
        DriggyUiTheme.showConsentDialog(
                this,
                DriggyUiTheme.IconKind.STAR,
                "Разрешить синхронизацию значков?",
                "Для сохранения выбранных вами значков и получения значка «Ранний пользователь» ваш номер аккаунта и настройки видимости значков отправляются на сервер Driggy и сохраняются там.\n\nВы можете отказаться и в любой момент удалить эти данные в разделе «Что мы храним и отправляем».",
                new Runnable() {
                    @Override
                    public void run() {
                        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_BADGE_SELF_SYNC, true);
                        String uid = DriggyConfig.lastSelfUid();
                        if (!uid.isEmpty()) {
                            BadgeSyncClient.syncSelfBadgePrefsOnLoginAsync(
                                    DriggySettingsActivity.this, uid, new BadgeSyncClient.SyncListener() {
                                        @Override
                                        public void onCompleted(boolean ok, boolean updated, String message) {
                                            if (updated) runOnUiThread(new Runnable() {
                                                @Override public void run() {
                                                    if (!isFinishing() && !isDestroyed() && currentPage == PAGE_PROFILE) {
                                                        rebuildScreen(true);
                                                    }
                                                }
                                            });
                                        }
                                    });
                        }
                        if (onAllowed != null) onAllowed.run();
                        rebuildScreen(true);
                    }
                },
                null
        );
    }

    // ------------------- Посмотреть номер аккаунта

    private void openAccountNumberSheet() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        if (self != null) {
            body.addView(buildUidRowCard("Ваш аккаунт", self));
        } else {
            body.addView(DriggyUiTheme.makePageLead(
                    this, spec, "Откройте свой профиль в TikTok, чтобы Driggy увидел номер аккаунта."));
        }

        List<BadgeHook.SeenProfile> seen = BadgeHook.recentViewedProfiles();
        if (!seen.isEmpty()) {
            body.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Недавно открытые профили"));
            int limit = Math.min(seen.size(), 8);
            for (int i = 0; i < limit; i++) {
                BadgeHook.SeenProfile sp = seen.get(i);
                if (self != null && sp.uid.equals(self.uid)) continue;
                body.addView(buildUidRowCard(null, sp));
            }
        }
        DriggyUiTheme.showBottomSheet(this, spec, "Номер аккаунта", body);
    }

    private View buildUidRowCard(String headerTag, final BadgeHook.SeenProfile profile) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(12), dp(10), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(spec.cardAlt);
        bg.setCornerRadius(dp(spec.smallRadiusDp));
        row.setBackground(bg);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        String topLabel = headerTag != null
                ? (headerTag + (!profile.handle.isEmpty() ? " (@" + profile.handle + ")" : ""))
                : (!profile.handle.isEmpty()
                        ? ("@" + profile.handle + (!profile.nickname.isEmpty() ? " · " + profile.nickname : ""))
                        : (!profile.nickname.isEmpty() ? profile.nickname : "Профиль TikTok"));

        TextView tvName = new TextView(this);
        tvName.setText(topLabel);
        tvName.setTextColor(spec.text);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        col.addView(tvName);

        TextView tvUid = new TextView(this);
        tvUid.setText("Номер аккаунта: " + profile.uid);
        tvUid.setTextColor(spec.mutedText);
        tvUid.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        col.addView(tvUid);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyBtn = DriggyUiTheme.makeTonalButton(this, spec, "Копировать", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Номер аккаунта TikTok", profile.uid));
                    DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Скопировано: " + profile.uid);
                }
            }
        });
        row.addView(copyBtn);
        return row;
    }

    // ------------------- Панель администратора (только проверенные администраторы)

    private void renderAdminPage(LinearLayout parent) {
        BadgeHook.SeenProfile self = BadgeHook.readCurrentAccount();
        if (!BadgeHook.isAdminAccount(self)) {
            parent.addView(DriggyUiTheme.makeBanner(
                    this, spec, DriggyUiTheme.BannerKind.DANGER,
                    "Доступ ограничен",
                    "Панель администратора доступна только подтверждённым аккаунтам."
            ));
            return;
        }

        final String secret = DriggyConfig.adminSecret();
        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Ключ доступа"));
        List<View> keyRows = new ArrayList<View>();
        keyRows.add(DriggyUiTheme.makeActionRow(
                this,
                spec,
                DriggyUiTheme.IconKind.LOCK,
                "Пароль администратора",
                secret.isEmpty() ? "Не введён — введите пароль для управления значками" : "Пароль задан",
                secret.isEmpty() ? "Ввести" : "Сменить",
                false,
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAdminSecretDialog();
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, keyRows);

        if (secret.isEmpty()) return;

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Поиск пользователя"));
        LinearLayout searchCard = DriggyUiTheme.makeCard(this, spec, 14, 14);
        final EditText targetInput = DriggyUiTheme.makeInputField(
                this, spec, "Номер аккаунта или @имя", adminSearchInputText);
        searchCard.addView(targetInput);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);

        TextView findBtn = DriggyUiTheme.makePrimaryButton(this, spec, "Найти", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adminSearchInputText = targetInput.getText().toString().trim();
                resolveAndLoadAdminTarget(adminSearchInputText);
            }
        });
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fLp.rightMargin = dp(8);
        btnRow.addView(findBtn, fLp);

        TextView recentBtn = DriggyUiTheme.makeTonalButton(this, spec, "Недавние", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openRecentProfilesSheet(targetInput, targetInput.getText().toString().trim());
            }
        });
        btnRow.addView(recentBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchCard.addView(btnRow, brLp);
        parent.addView(searchCard);

        if (!adminTargetUid.isEmpty()) {
            parent.addView(DriggyUiTheme.makeSectionHeader(
                    this, spec, "Значки для номера аккаунта " + adminTargetUid));
            if (!adminTargetStatus.isEmpty()) {
                parent.addView(DriggyUiTheme.makePageLead(this, spec, adminTargetStatus));
            }
            List<BadgeHook.BadgeDef> catalog = BadgeHook.catalogBadges(this);
            List<View> badgeRows = new ArrayList<View>();
            for (final BadgeHook.BadgeDef badge : catalog) {
                final boolean hasBadge = adminTargetBadgeIds.contains(badge.id);
                badgeRows.add(DriggyUiTheme.makeActionRow(
                        this,
                        spec,
                        DriggyUiTheme.IconKind.STAR,
                        badge.title,
                        badge.text,
                        hasBadge ? "Снять" : "Выдать",
                        hasBadge,
                        null,
                        hasBadge,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                mutateAdminBadge(adminTargetUid, badge, !hasBadge);
                            }
                        }
                ));
            }
            DriggyUiTheme.addGroupedRows(this, spec, parent, badgeRows);
        }

        parent.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Выданные значки"));
        List<View> ownersAction = new ArrayList<View>();
        ownersAction.add(DriggyUiTheme.makeActionRow(
                this,
                spec,
                DriggyUiTheme.IconKind.REFRESH,
                "Список пользователей со значками",
                adminOwnersLoaded ? ("Загружено записей: " + adminOwners.size()) : "Нажмите, чтобы загрузить",
                "Загрузить",
                false,
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        loadAdminOwners(true);
                    }
                }
        ));
        DriggyUiTheme.addGroupedRows(this, spec, parent, ownersAction);

        if (!adminOwners.isEmpty()) {
            List<View> oRows = new ArrayList<View>();
            int max = Math.min(25, adminOwners.size());
            for (int i = 0; i < max; i++) {
                final BadgeSyncClient.AdminOwnerEntry o = adminOwners.get(i);
                BadgeHook.SeenProfile known = BadgeHook.findCachedProfile(o.uid);
                String lbl = (known != null && !known.handle.isEmpty())
                        ? ("@" + known.handle + " (" + o.uid + ")")
                        : ("Номер: " + o.uid);
                oRows.add(DriggyUiTheme.makeActionRow(
                        this, spec, DriggyUiTheme.IconKind.USER,
                        lbl, o.badgeIds != null ? TextUtils.join(", ", o.badgeIds) : "", "Выбрать", false, null, false,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                adminTargetUid = o.uid;
                                adminSearchInputText = o.uid;
                                loadAdminUserBadges(o.uid, true);
                            }
                        }
                ));
            }
            DriggyUiTheme.addGroupedRows(this, spec, parent, oRows);
        }
    }

    private void openAdminSecretDialog() {
        final EditText input = DriggyUiTheme.makeInputField(
                this, spec, "Введите пароль", DriggyConfig.adminSecret());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        DriggyUiTheme.showDialog(
                this,
                spec,
                null,
                "Пароль администратора",
                "Ключ хранится только на сервере и в настройках на вашем устройстве.",
                input,
                "Сохранить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        DriggyConfig.setAdminSecret(input.getText().toString().trim());
                        DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, "Пароль сохранён");
                        rebuildScreen(true);
                        return true;
                    }
                },
                "Очистить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        DriggyConfig.setAdminSecret("");
                        rebuildScreen(true);
                        return true;
                    }
                }
        );
    }

    private void resolveAndLoadAdminTarget(String queryRaw) {
        String clean = queryRaw == null ? "" : queryRaw.trim();
        if (clean.isEmpty()) {
            DriggyUiTheme.showSnackbar(this, "Введите номер аккаунта или @имя");
            return;
        }
        if (clean.startsWith("@")) {
            clean = clean.substring(1).trim();
        }
        boolean digitsOnly = true;
        for (int i = 0; i < clean.length(); i++) {
            if (!Character.isDigit(clean.charAt(i))) {
                digitsOnly = false;
                break;
            }
        }
        if (digitsOnly) {
            adminTargetUid = clean;
            adminTargetProfile = BadgeHook.findCachedProfile(clean);
            loadAdminUserBadges(clean, true);
            return;
        }

        List<BadgeHook.SeenProfile> localMatches = BadgeHook.searchCachedProfiles(clean);
        if (!localMatches.isEmpty()) {
            BadgeHook.SeenProfile m = localMatches.get(0);
            adminTargetUid = m.uid;
            adminTargetProfile = m;
            loadAdminUserBadges(m.uid, true);
            return;
        }

        DriggyUiTheme.showSnackbar(this, "Ищем профиль @" + clean + "...");
        BadgeHook.lookupProfileAsync(clean, new BadgeHook.ProfileLookupCallback() {
            @Override
            public void onResult(final boolean ok, final BadgeHook.SeenProfile profile, final String message) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (ok && profile != null) {
                            adminTargetUid = profile.uid;
                            adminTargetProfile = profile;
                            loadAdminUserBadges(profile.uid, true);
                        } else {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                        }
                    }
                });
            }
        });
    }

    private void openRecentProfilesSheet(final EditText targetInput, String initialQuery) {
        LinearLayout sheetBody = new LinearLayout(this);
        sheetBody.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout listWrap = new LinearLayout(this);
        listWrap.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] sheetRef = new Dialog[1];

        final String[] qHold = new String[]{initialQuery != null ? initialQuery : ""};
        final Runnable renderList = new Runnable() {
            @Override
            public void run() {
                listWrap.removeAllViews();
                List<BadgeHook.SeenProfile> matches = BadgeHook.searchCachedProfiles(qHold[0]);
                if (matches.isEmpty()) {
                    listWrap.addView(DriggyUiTheme.makePageLead(
                            DriggySettingsActivity.this, spec, "Профили ещё не встречались в этой сессии."));
                    return;
                }
                List<View> rows = new ArrayList<View>();
                int limit = Math.min(25, matches.size());
                for (int i = 0; i < limit; i++) {
                    final BadgeHook.SeenProfile prof = matches.get(i);
                    String t = !prof.handle.isEmpty() ? ("@" + prof.handle) : "Профиль TikTok";
                    rows.add(DriggyUiTheme.makeActionRow(
                            DriggySettingsActivity.this, spec, DriggyUiTheme.IconKind.USER,
                            t, "Номер аккаунта: " + prof.uid, "Выбрать", false, null, false,
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    adminTargetUid = prof.uid;
                                    adminTargetProfile = prof;
                                    adminSearchInputText = prof.uid;
                                    if (targetInput != null) targetInput.setText(prof.uid);
                                    if (sheetRef[0] != null) sheetRef[0].dismiss();
                                    loadAdminUserBadges(prof.uid, true);
                                }
                            }
                    ));
                }
                DriggyUiTheme.addGroupedRows(DriggySettingsActivity.this, spec, listWrap, rows);
            }
        };

        sheetBody.addView(DriggyUiTheme.makeSearchField(
                this, spec, "Поиск по номеру аккаунта или имени", qHold[0],
                new DriggyUiTheme.SearchListener() {
                    @Override
                    public void onQueryChanged(String query) {
                        qHold[0] = query != null ? query : "";
                        renderList.run();
                    }
                }
        ));
        sheetBody.addView(listWrap);
        renderList.run();
        sheetRef[0] = DriggyUiTheme.showBottomSheet(this, spec, "Недавние профили", sheetBody);
    }

    private void loadAdminUserBadges(final String uid, final boolean showToast) {
        final String secret = DriggyConfig.adminSecret();
        if (secret.isEmpty()) return;
        BadgeSyncClient.fetchAdminUserBadgesAsync(this, uid, secret, new BadgeSyncClient.AdminUserCallback() {
            @Override
            public void onResult(
                    final boolean ok,
                    final int code,
                    final List<String> badgeIds,
                    final List<BadgeHook.BadgeDef> catalog,
                    final String message
            ) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (ok) {
                            adminTargetLoaded = true;
                            adminTargetBadgeIds.clear();
                            adminTargetBadgeIds.addAll(badgeIds);
                            adminTargetStatus = "Выдано значков: " + badgeIds.size();
                        } else {
                            adminTargetLoaded = false;
                            adminTargetStatus = message;
                        }
                        if (currentPage == PAGE_ADMIN) rebuildScreen(true);
                        if (showToast && !message.isEmpty()) {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                        }
                    }
                });
            }
        });
    }

    private void loadAdminOwners(final boolean showToast) {
        final String secret = DriggyConfig.adminSecret();
        if (secret.isEmpty()) return;
        BadgeSyncClient.fetchAdminOwnersAsync(this, secret, new BadgeSyncClient.AdminOwnersCallback() {
            @Override
            public void onResult(
                    final boolean ok,
                    final int code,
                    final List<BadgeSyncClient.AdminOwnerEntry> owners,
                    final String message
            ) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (ok) {
                            adminOwners.clear();
                            adminOwners.addAll(owners);
                            adminOwnersLoaded = true;
                            if (currentPage == PAGE_ADMIN) rebuildScreen(true);
                        }
                        if (showToast && !message.isEmpty()) {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                        }
                    }
                });
            }
        });
    }

    private void mutateAdminBadge(final String uid, final BadgeHook.BadgeDef badge, final boolean grant) {
        final String secret = DriggyConfig.adminSecret();
        if (secret.isEmpty()) {
            openAdminSecretDialog();
            return;
        }
        DriggyUiTheme.showSnackbar(
                this,
                grant ? ("Выдаём «" + badge.title + "»...") : ("Снимаем «" + badge.title + "»...")
        );
        BadgeSyncClient.mutateAdminBadgeAsync(this, uid, badge.id, grant, secret, new BadgeSyncClient.AdminMutateCallback() {
            @Override
            public void onResult(final boolean ok, final int code, final String action, final String message) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (ok) {
                            if (grant && !adminTargetBadgeIds.contains(badge.id)) {
                                adminTargetBadgeIds.add(badge.id);
                            } else if (!grant) {
                                adminTargetBadgeIds.remove(badge.id);
                            }
                            loadAdminUserBadges(uid, false);
                        }
                        if (!message.isEmpty()) {
                            DriggyUiTheme.showSnackbar(DriggySettingsActivity.this, message);
                        }
                    }
                });
            }
        });
    }

    // ------------------- Вспомогательные методы и индекс глобального поиска

    private LinearLayout boolToggle(
            DriggyUiTheme.IconKind icon,
            final String key,
            boolean defValue,
            String title,
            String subtitle,
            String unavailableReason,
            String highlightId
    ) {
        return DriggyUiTheme.makeToggleRow(
                this,
                spec,
                icon,
                title,
                subtitle,
                DriggyConfig.getBool(key, defValue),
                unavailableReason,
                isHighlighted(highlightId),
                null,
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(key, checked);
                        onSettingChanged(key, checked);
                    }
                }
        );
    }

    private LinearLayout boolToggleWithConsent(
            DriggyUiTheme.IconKind icon,
            final String key,
            boolean defValue,
            String title,
            String subtitle,
            final boolean hasConsent,
            final String consentTitle,
            final String consentBody,
            final Runnable onConsentGranted,
            String unavailableReason,
            String highlightId
    ) {
        return DriggyUiTheme.makeToggleRow(
                this,
                spec,
                icon,
                title,
                subtitle,
                DriggyConfig.getBool(key, defValue) && hasConsent,
                unavailableReason,
                isHighlighted(highlightId),
                new DriggyUiTheme.BeforeToggleCheck() {
                    @Override
                    public boolean allowToggle(boolean targetChecked) {
                        if (!targetChecked || hasConsent) {
                            return true;
                        }
                        DriggyUiTheme.showConsentDialog(
                                DriggySettingsActivity.this,
                                DriggyUiTheme.IconKind.PRIVACY,
                                consentTitle,
                                consentBody,
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        if (onConsentGranted != null) onConsentGranted.run();
                                        DriggyConfig.setBool(key, true);
                                        onSettingChanged(key, true);
                                        rebuildScreen(true);
                                    }
                                },
                                null
                        );
                        return false;
                    }
                },
                new DriggyUiTheme.ToggleListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        DriggyConfig.setBool(key, checked);
                        onSettingChanged(key, checked);
                    }
                }
        );
    }

    private void onSettingChanged(String key, boolean checked) {
        if (DriggyConfig.KEY_ALWAYS_SEEKBAR.equals(key)) {
            PlayerHook.refreshAll();
        } else if (DriggyConfig.KEY_HIDE_ADS.equals(key)
                || DriggyConfig.KEY_HIDE_AI_CONTENT.equals(key)) {
            PlayerHook.resetSkipGuards();
        } else if (DriggyConfig.KEY_VIDEO_CHAPTERS.equals(key)) {
            VideoChaptersHelper.refreshSeekBarsUi();
        } else if (DriggyConfig.KEY_TIKTOK_NEW_EMOJIS.equals(key)) {
            DriggyUiTheme.showSnackbar(
                    this,
                    checked
                            ? "Дополнительные эмодзи включены (перезапустите TikTok)"
                            : "Дополнительные эмодзи выключены (перезапустите TikTok)"
            );
        }
    }

    private boolean isHighlighted(String id) {
        return id != null && !id.isEmpty() && id.equals(highlightedSettingId);
    }

    private String unavailableIfPatchBroken(String patchId) {
        Properties p = loadRuntimeProps();
        String status = p.getProperty("patch." + patchId + ".status", "APPLIED");
        if ("APPLIED".equalsIgnoreCase(status)) {
            return null;
        }
        return "Не работает в этой версии TikTok (" + DriggyUiTheme.resolveTikTokVersion(this) + ")";
    }

    private Properties loadRuntimeProps() {
        Properties existing = cachedRuntimeProps;
        if (existing != null) return existing;
        Properties props = new Properties();
        try (InputStream is = getAssets().open("driggy_runtime.properties")) {
            props.load(is);
        } catch (Throwable ignored) {
        }
        cachedRuntimeProps = props;
        return props;
    }

    private void openExternalUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
            startActivity(i);
        } catch (Throwable t) {
            DriggyUiTheme.showSnackbar(this, "Не удалось открыть ссылку");
        }
    }

    private int dp(int value) {
        return DriggyUiTheme.dp(this, value);
    }

    private static final class SearchEntry {
        final int page;
        final String pageName;
        final String highlightId;
        final DriggyUiTheme.IconKind icon;
        final String title;
        final String subtitle;

        SearchEntry(int page, String pageName, String highlightId, DriggyUiTheme.IconKind icon, String title, String subtitle) {
            this.page = page;
            this.pageName = pageName;
            this.highlightId = highlightId;
            this.icon = icon;
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private List<SearchEntry> buildSearchIndex() {
        List<SearchEntry> list = new ArrayList<SearchEntry>();
        list.add(new SearchEntry(PAGE_GENERAL, "Основное", "region", DriggyUiTheme.IconKind.GLOBE,
                "Регион", "Выбор страны показа ленты"));
        list.add(new SearchEntry(PAGE_GENERAL, "Основное", "profile", DriggyUiTheme.IconKind.STAR,
                "Профиль и значки", "Видимость и главный значок аккаунта"));
        list.add(new SearchEntry(PAGE_GENERAL, "Основное", "uid_finder", DriggyUiTheme.IconKind.UID,
                "Посмотреть номер аккаунта", "Копирование номера профиля"));

        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "no_watermark", DriggyUiTheme.IconKind.DOWNLOAD,
                "Без водяного знака", "Скачивать ролики без логотипа TikTok"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "always_save", DriggyUiTheme.IconKind.SLIDERS,
                "Выбор качества перед загрузкой", "Видео высокого, среднего, низкого качества или только звук"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "speed_lock", DriggyUiTheme.IconKind.SPEED,
                "Ускорение по удержанию", "Ускорение видео в обычном плеере"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "speed_cancel", DriggyUiTheme.IconKind.SPEED,
                "Чувствительность отмены", "Меньше, средне или больше для сдвига пальца вниз"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "seekbar", DriggyUiTheme.IconKind.PLAY,
                "Перемотка на любом видео", "Полоса перемотки для коротких видео"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "chapters", DriggyUiTheme.IconKind.CHAPTERS,
                "Части видео", "Точки разделения на полосе перемотки"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "mute_start", DriggyUiTheme.IconKind.MUTE,
                "Запуск без звука", "Тихий старт при открытии TikTok"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "double_like", DriggyUiTheme.IconKind.HEART_OFF,
                "Защита от случайного лайка", "Убирает лайк двойным касанием"));
        list.add(new SearchEntry(PAGE_PLAYBACK, "Скачивание и плеер", "pause_search", DriggyUiTheme.IconKind.SEARCH,
                "Скрыть поиск на паузе", "Кнопка поиска на паузе"));

        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_ads", DriggyUiTheme.IconKind.SHIELD,
                "Скрывать рекламу", "Автоматический пропуск рекламных видео"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_ai", DriggyUiTheme.IconKind.EYE_OFF,
                "Скрывать ролики от ИИ", "Пропуск видео с пометкой ИИ"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_live_btn", DriggyUiTheme.IconKind.LIVE,
                "Скрыть кнопку LIVE", "Кнопка прямых эфиров"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_top_live", DriggyUiTheme.IconKind.LIVE,
                "Скрывать эфиры в ленте", "Прямые трансляции"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_photos", DriggyUiTheme.IconKind.PHOTO,
                "Скрывать фоторежим", "Фотокарусели в ленте"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_short", DriggyUiTheme.IconKind.CLIP_SHORT,
                "Скрывать короткие клипы", "Видео короче 5 секунд"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_reposts", DriggyUiTheme.IconKind.REPOST,
                "Скрывать репосты", "Чужие репосты в ленте"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_autodub", DriggyUiTheme.IconKind.MIC,
                "Отключить автоперевод речи", "Оригинальный звук"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "hide_shop", DriggyUiTheme.IconKind.INFO,
                "Скрывать магазин", "Товары и вкладка покупок"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "report_ad_share", DriggyUiTheme.IconKind.SHIELD,
                "Кнопка «Сообщить о рекламе»", "Отправка фрагмента на проверку"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "ad_dataset", DriggyUiTheme.IconKind.CHECK,
                "Помогать улучшать фильтр рекламы", "Сохранять только время отрезка и итог"));
        list.add(new SearchEntry(PAGE_FEED, "Лента и фильтры", "focus_timer", DriggyUiTheme.IconKind.TIMER,
                "Таймер перерыва в ленте", "Напоминание отдохнуть от ленты"));

        list.add(new SearchEntry(PAGE_STREAKS, "Огоньки", "", DriggyUiTheme.IconKind.FLAME,
                "Автопродление огоньков", "Стикеры, время отправки, личные и групповые чаты"));

        list.add(new SearchEntry(PAGE_APPEARANCE, "Оформление", "amoled", DriggyUiTheme.IconKind.PALETTE,
                "Тема и цвета", "Стандартная, Material You, чёрный фон, свой цвет"));
        list.add(new SearchEntry(PAGE_APPEARANCE, "Оформление", "disguise", DriggyUiTheme.IconKind.DISGUISE,
                "Обычный значок и название TikTok", "Маскировка на рабочем столе"));

        list.add(new SearchEntry(PAGE_EXTRA, "Дополнительно", "clean_links", DriggyUiTheme.IconKind.LINK,
                "Чистые ссылки", "Удаление меток отслеживания"));
        list.add(new SearchEntry(PAGE_EXTRA, "Дополнительно", "copy_comments", DriggyUiTheme.IconKind.COPY,
                "Копировать комментарии", "Копирование текста"));
        list.add(new SearchEntry(PAGE_EXTRA, "Дополнительно", "comment_repost", DriggyUiTheme.IconKind.REPOST,
                "Делиться комментарием", "Отправка комментария"));
        list.add(new SearchEntry(PAGE_EXTRA, "Дополнительно", "voice_ru", DriggyUiTheme.IconKind.MIC,
                "Русский голосовой поиск", "Распознавание русской речи"));
        list.add(new SearchEntry(PAGE_EXTRA, "Дополнительно", "new_emojis", DriggyUiTheme.IconKind.SMILE,
                "Дополнительные эмодзи", "Новые встроенные эмодзи TikTok"));

        list.add(new SearchEntry(PAGE_ABOUT, "О Driggy", "privacy_data", DriggyUiTheme.IconKind.PRIVACY,
                "Что мы храним и отправляем", "Удалить мои данные, версии и лицензия"));
        return list;
    }
}
