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
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Пошаговая быстрая настройка Driggy при первом запуске TikTok (или при повторе из раздела «О Driggy»).
 * Строится целиком через {@link DriggyUiTheme} и мгновенно меняет оформление при выборе темы.
 */
public final class DriggyOnboardingActivity extends Activity {

    static final String EXTRA_REPLAY = "replay";
    static final String EXTRA_INITIAL_STEP = "initial_step";

    private static final int STEP_THEME = 0;
    private static final int STEP_ACCENT = 1;
    private static final int STEP_REGION = 2;
    private static final int STEP_QUICK = 3;
    private static final int STEP_DONE = 4;

    private static final String[] READY_ACCENT_NAMES = new String[]{
            "Мятный", "Синий", "Коралловый", "Фиолетовый", "Янтарный", "Розовый TikTok"
    };
    private static final int[] READY_ACCENT_COLORS = new int[]{
            0xFF2E7D5B, 0xFF1A73E8, 0xFFE5534B, 0xFF7B57E8, 0xFFC77700, 0xFFFE2C55
    };

    private boolean isReplay;
    private int currentStep = STEP_THEME;
    private String regionQuery = "";
    private DriggyUiTheme.Spec spec;
    private android.window.OnBackInvokedCallback backCallback;

    private final Runnable themeObserver = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !isDestroyed()) {
                renderStep();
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

            Intent in = getIntent();
            if (savedInstanceState != null) {
                isReplay = savedInstanceState.getBoolean(EXTRA_REPLAY, false);
                currentStep = savedInstanceState.getInt(EXTRA_INITIAL_STEP, STEP_THEME);
                regionQuery = savedInstanceState.getString("region_query", "");
            } else if (in != null) {
                isReplay = in.getBooleanExtra(EXTRA_REPLAY, false);
                currentStep = Math.max(STEP_THEME, Math.min(STEP_DONE, in.getIntExtra(EXTRA_INITIAL_STEP, STEP_THEME)));
            }
            if (currentStep == STEP_ACCENT && !isMaterialYouSelected()) {
                currentStep = STEP_REGION;
            }
            DriggyUiTheme.addThemeListener(themeObserver);
            if (Build.VERSION.SDK_INT >= 33) {
                backCallback = this::onBackPressed;
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
            }
            renderStep();
        } catch (Throwable t) {
            Log.e("DriggyUI", "Не удалось показать экран быстрой настройки", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(EXTRA_REPLAY, isReplay);
        outState.putInt(EXTRA_INITIAL_STEP, currentStep);
        outState.putString("region_query", regionQuery);
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        }
        DriggyUiTheme.removeThemeListener(themeObserver);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        if (currentStep <= STEP_THEME) {
            skipOnboarding();
            return;
        }
        currentStep = prevStep(currentStep);
        renderStep();
    }

    private boolean isMaterialYouSelected() {
        return DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU;
    }

    private int nextStep(int step) {
        if (step == STEP_THEME) {
            return isMaterialYouSelected() ? STEP_ACCENT : STEP_REGION;
        }
        if (step >= STEP_DONE) return STEP_DONE;
        return step + 1;
    }

    private int prevStep(int step) {
        if (step == STEP_REGION && !isMaterialYouSelected()) {
            return STEP_THEME;
        }
        if (step <= STEP_THEME) return STEP_THEME;
        return step - 1;
    }

    private int displayStepNumber() {
        if (isMaterialYouSelected()) {
            return currentStep + 1;
        }
        if (currentStep == STEP_THEME) return 1;
        return currentStep; // STEP_REGION=2 -> 2, STEP_QUICK=3 -> 3, STEP_DONE=4 -> 4
    }

    private int totalStepsCount() {
        return isMaterialYouSelected() ? 5 : 4;
    }

    private void skipOnboarding() {
        DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        DriggyConfig.setOnboardingCompleted(true);
        DriggyConfig.markChangelogSeen(DriggyConfig.DRIGGY_RELEASE_VERSION);
        setResult(RESULT_CANCELED);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void completeOnboarding() {
        DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        DriggyConfig.setOnboardingCompleted(true);
        DriggyConfig.markChangelogSeen(DriggyConfig.DRIGGY_RELEASE_VERSION);
        setResult(RESULT_OK);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void renderStep() {
        if (currentStep != STEP_REGION) {
            DriggyMd3.hideSoftInput(getWindow() != null ? getWindow().getDecorView() : null);
        }
        spec = DriggyUiTheme.resolve(this);
        DriggyUiTheme.configureSystemBars(this, spec);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(spec.surface);
        root.setFitsSystemWindows(true);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);

        // Верхняя полоса: индикатор шага + «Пропустить»
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setMinimumHeight(dp(52));
        topBar.setPadding(dp(16), dp(8), dp(12), dp(4));

        LinearLayout dotsRow = buildStepIndicator();
        topBar.addView(dotsRow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView skipBtn = DriggyUiTheme.makeTextButton(this, spec, "Пропустить", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skipOnboarding();
            }
        });
        topBar.addView(skipBtn);
        shell.addView(topBar);

        // Прокручиваемое содержимое шага с адаптивной шириной до 600dp
        LinearLayout bodyWrap = new LinearLayout(this);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        bodyWrap.setGravity(Gravity.CENTER_HORIZONTAL);

        int maxW = dp(600);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int colW = Math.min(screenW, maxW);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(10), dp(20), dp(24));

        addStepContent(col);
        bodyWrap.addView(col, new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.addView(bodyWrap, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        shell.addView(scroller, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Нижняя панель навигации: «Назад» + «Далее» / «Начать»
        shell.addView(buildBottomNav());

        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DriggyUiTheme.applySelectedFont(this, root);
        setContentView(root);
    }

    private LinearLayout buildStepIndicator() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);

        int total = totalStepsCount();
        int active = displayStepNumber() - 1;
        for (int i = 0; i < total; i++) {
            boolean isActive = (i == active);
            boolean isPassed = (i < active);
            View pill = new View(this);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(isActive ? spec.accent : (isPassed ? DriggyUiTheme.applyAlpha(spec.accent, 0.45f) : spec.stroke));
            gd.setCornerRadius(dp(999));
            pill.setBackground(gd);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(isActive ? 26 : 10), dp(7));
            if (i < total - 1) pLp.rightMargin = dp(6);
            wrap.addView(pill, pLp);
        }

        TextView stepLbl = new TextView(this);
        stepLbl.setText("Шаг " + displayStepNumber() + " из " + total);
        stepLbl.setTextColor(spec.mutedText);
        stepLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        stepLbl.setPadding(dp(12), 0, 0, 0);
        wrap.addView(stepLbl);
        return wrap;
    }

    private void addStepContent(LinearLayout col) {
        switch (currentStep) {
            case STEP_THEME:
                addStepHeader(col, "Как должен выглядеть Driggy?",
                        "По умолчанию настройки повторяют обычный TikTok. Вы можете включить оформление Material You.");
                col.addView(DriggyUiTheme.makeThemePreviewSelector(this, spec, new DriggyUiTheme.ThemePickedListener() {
                    @Override
                    public void onThemePicked(int themeMode) {
                        if (DriggyConfig.uiThemeMode() != themeMode) {
                            DriggyConfig.setUiThemeMode(themeMode);
                        }
                    }
                }));

                TextView previewCap = DriggyUiTheme.makeSectionHeader(this, spec, "Живой пример");
                col.addView(previewCap);

                List<View> sampleRows = new ArrayList<View>();
                sampleRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.SHIELD,
                        "Скрывать рекламу", null, DriggyConfig.hideAds(), null, false, null,
                        checked -> DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, checked)));
                sampleRows.add(DriggyUiTheme.makeNavRow(
                        this, spec, DriggyUiTheme.IconKind.GLOBE,
                        "Регион", "Выбрать страну", selectedRegionName(), null, false,
                        v -> goToStep(STEP_REGION)));
                DriggyUiTheme.addGroupedRows(this, spec, col, sampleRows);
                break;

            case STEP_ACCENT:
                addStepHeader(col, "Выберите основной цвет",
                        "Доступно только в теме Material You. Можно взять цвета из обоев телефона или выбрать готовый вариант.");

                List<View> dynamicList = new ArrayList<View>();
                boolean isDyn = DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU;
                dynamicList.add(DriggyUiTheme.makeActionRow(
                        this,
                        spec,
                        DriggyUiTheme.IconKind.PALETTE,
                        "Цвета из обоев",
                        "Автоматически подбирается под оформление системы",
                        isDyn ? "Выбран" : "Выбрать",
                        false,
                        null,
                        isDyn,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                DriggyConfig.setAccentMaterialYou();
                            }
                        }
                ));
                DriggyUiTheme.addGroupedRows(this, spec, col, dynamicList);

                col.addView(DriggyUiTheme.makeSectionHeader(this, spec, "Готовые цвета"));
                List<View> swatches = new ArrayList<View>();
                int curColor = DriggyConfig.storedAccentColor();
                boolean customMode = DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_CUSTOM;
                for (int i = 0; i < READY_ACCENT_COLORS.length; i++) {
                    final int clr = READY_ACCENT_COLORS[i];
                    boolean active = customMode && (curColor == clr);
                    swatches.add(buildColorOptionRow(READY_ACCENT_NAMES[i], clr, active, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            DriggyConfig.setAccentCustom(clr);
                        }
                    }));
                }
                DriggyUiTheme.addGroupedRows(this, spec, col, swatches);
                break;

            case STEP_REGION:
                addStepHeader(col, "Регион показа ленты",
                        "Можно оставить ваш обычный регион или выбрать другую страну без смены аккаунта.");

                List<View> defaultRegRow = new ArrayList<View>();
                final boolean regEnabled = DriggyConfig.isRegionEnabled();
                defaultRegRow.add(DriggyUiTheme.makeActionRow(
                        this,
                        spec,
                        DriggyUiTheme.IconKind.GLOBE,
                        "Не менять регион",
                        "Оставить текущую страну как в телефоне",
                        !regEnabled ? "Выбран" : "Выбрать",
                        false,
                        null,
                        !regEnabled,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                DriggyConfig.setRegionEnabled(false);
                                renderStep();
                            }
                        }
                ));
                DriggyUiTheme.addGroupedRows(this, spec, col, defaultRegRow);

                col.addView(DriggyUiTheme.makeSearchField(
                        this,
                        spec,
                        "Поиск страны или кода (nl, us, kz)",
                        regionQuery,
                        new DriggyUiTheme.SearchListener() {
                            @Override
                            public void onQueryChanged(String query) {
                                regionQuery = query != null ? query : "";
                                refreshInlineRegionContainer();
                            }
                        }
                ));

                inlineRegionContainer = new LinearLayout(this);
                inlineRegionContainer.setOrientation(LinearLayout.VERTICAL);
                col.addView(inlineRegionContainer);
                refreshInlineRegionContainer();
                break;

            case STEP_QUICK:
                addStepHeader(col, "Быстрые функции",
                        "Главные переключатели. Любой из них легко поменять позже в настройках Driggy.");

                List<View> qRows = new ArrayList<View>();
                qRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.SHIELD,
                        "Скрывать рекламу", "Убирает рекламные ролики из ленты",
                        DriggyConfig.hideAds(), null, false, null,
                        new DriggyUiTheme.ToggleListener() {
                            @Override
                            public void onChanged(boolean checked) {
                                DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, checked);
                            }
                        }));
                qRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.DOWNLOAD,
                        "Без водяного знака", "Скачивает ролики без логотипа TikTok",
                        DriggyConfig.noWatermark(), null, false, null,
                        new DriggyUiTheme.ToggleListener() {
                            @Override
                            public void onChanged(boolean checked) {
                                DriggyConfig.setBool(DriggyConfig.KEY_NO_WATERMARK, checked);
                            }
                        }));
                qRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.SPEED,
                        "Ускорение по удержанию", "Ускорение без случайного сброса в обычном плеере",
                        DriggyConfig.speedLock(), null, false, null,
                        new DriggyUiTheme.ToggleListener() {
                            @Override
                            public void onChanged(boolean checked) {
                                DriggyConfig.setBool(DriggyConfig.KEY_SPEED_LOCK, checked);
                            }
                        }));
                qRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.LIVE,
                        "Скрыть кнопку LIVE", "Убирает кнопку прямых эфиров",
                        DriggyConfig.hideTopLiveButton(), null, false, null,
                        new DriggyUiTheme.ToggleListener() {
                            @Override
                            public void onChanged(boolean checked) {
                                DriggyConfig.setBool(DriggyConfig.KEY_HIDE_TOP_LIVE, checked);
                            }
                        }));
                qRows.add(DriggyUiTheme.makeToggleRow(
                        this, spec, DriggyUiTheme.IconKind.FLAME,
                        "Автопродление огоньков", "Напоминает о серии и продлевает её выбранным стикером",
                        StreakStore.isAutoEnabled(this), null, false,
                        new DriggyUiTheme.BeforeToggleCheck() {
                            @Override
                            public boolean allowToggle(boolean targetChecked) {
                                if (!targetChecked || StreakStore.isConsentGiven(DriggyOnboardingActivity.this)) {
                                    return true;
                                }
                                DriggyUiTheme.showDialog(
                                        DriggyOnboardingActivity.this,
                                        spec,
                                        DriggyUiTheme.makeIconBadge(DriggyOnboardingActivity.this, spec,
                                                DriggyUiTheme.IconKind.FLAME, spec.primaryContainer, spec.accent, 42),
                                        "Включить автопродление?",
                                        "Driggy будет сам отправлять выбранный стикер во все личные чаты, где сейчас есть огонёк (кроме тех, что вы отключите), один раз в сутки.\n\nTikTok может считать автоматическую отправку нарушением правил. Вы используете эту функцию на свой риск. Если телефон усыпил приложение, мы пришлём напоминание «Огонёк скоро погаснет».",
                                        null,
                                        "Включить",
                                        new DriggyUiTheme.DialogAction() {
                                            @Override
                                            public boolean onClick(Dialog dialog) {
                                                StreakStore.setConsentGiven(DriggyOnboardingActivity.this, true);
                                                StreakStore.setAutoEnabled(DriggyOnboardingActivity.this, true);
                                                StreakScheduler.rescheduleAll(DriggyOnboardingActivity.this);
                                                renderStep();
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
                                StreakStore.setAutoEnabled(DriggyOnboardingActivity.this, checked);
                                if (checked) {
                                    StreakScheduler.rescheduleAll(DriggyOnboardingActivity.this);
                                } else {
                                    StreakScheduler.cancelAll(DriggyOnboardingActivity.this);
                                }
                            }
                        }));
                DriggyUiTheme.addGroupedRows(this, spec, col, qRows);
                break;

            case STEP_DONE:
            default:
                addStepHeader(col, "Всё готово",
                        "Настройки сохранены. В любой момент их можно изменить в разделе «Настройки и конфиденциальность» → «Driggy».");

                List<View> summary = new ArrayList<View>();
                summary.add(DriggyUiTheme.makeNavRow(
                        this, spec, DriggyUiTheme.IconKind.PALETTE,
                        "Оформление",
                        isMaterialYouSelected()
                                ? (DriggyConfig.accentMode() == DriggyConfig.ACCENT_MODE_MATERIAL_YOU
                                        ? "Цвета из обоев"
                                        : "Свой цвет")
                                : "Родное оформление TikTok",
                        isMaterialYouSelected() ? "Material You" : "Стандартная",
                        null, false, v -> goToStep(STEP_THEME)));
                summary.add(DriggyUiTheme.makeNavRow(
                        this, spec, DriggyUiTheme.IconKind.GLOBE,
                        "Регион", null, selectedRegionName(), null, false,
                        v -> goToStep(STEP_REGION)));
                summary.add(DriggyUiTheme.makeNavRow(
                        this, spec, DriggyUiTheme.IconKind.PRIVACY,
                        "Личные данные",
                        "Функции с отправкой видео или голоса выключены, пока вы не согласитесь сами",
                        null, null, false, null));
                DriggyUiTheme.addGroupedRows(this, spec, col, summary);
                break;
        }
    }

    private LinearLayout inlineRegionContainer;

    private String selectedRegionName() {
        return DriggyConfig.isRegionEnabled()
                ? RegionCatalog.findByIso(DriggyConfig.regionIso()).displayName
                : "Как в телефоне";
    }

    private void goToStep(int step) {
        currentStep = step;
        renderStep();
    }

    private void refreshInlineRegionContainer() {
        if (inlineRegionContainer == null) return;
        inlineRegionContainer.removeAllViews();

        String q = regionQuery.trim().toLowerCase(Locale.ROOT);
        List<RegionCatalog.RegionEntry> matches = new ArrayList<RegionCatalog.RegionEntry>();
        for (RegionCatalog.RegionEntry e : RegionCatalog.ENTRIES) {
            if (q.isEmpty()
                    || e.displayName.toLowerCase(Locale.ROOT).contains(q)
                    || e.iso.toLowerCase(Locale.ROOT).contains(q)) {
                matches.add(e);
                if (matches.size() >= (q.isEmpty() ? 18 : 35)) break;
            }
        }
        if (matches.isEmpty()) {
            inlineRegionContainer.addView(DriggyUiTheme.makePageLead(this, spec, "Ничего не найдено по запросу."));
            return;
        }

        boolean regOn = DriggyConfig.isRegionEnabled();
        String curIso = DriggyConfig.regionIso();
        List<View> rows = new ArrayList<View>();
        for (final RegionCatalog.RegionEntry e : matches) {
            boolean sel = regOn && e.iso.equalsIgnoreCase(curIso);
            String flag = RegionCatalog.flagEmoji(e.iso);
            String title = (flag.isEmpty() ? "" : (flag + " ")) + e.displayName;
            rows.add(DriggyUiTheme.makeActionRow(
                    this,
                    spec,
                    null,
                    title,
                    e.carrier,
                    sel ? "Выбран" : e.iso.toUpperCase(Locale.ROOT),
                    false,
                    null,
                    sel,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            DriggyConfig.setRegionCountry(e.iso);
                            renderStep();
                        }
                    }
            ));
        }
        DriggyUiTheme.addGroupedRows(this, spec, inlineRegionContainer, rows);
    }

    private LinearLayout buildColorOptionRow(
            String name,
            int colorValue,
            boolean selected,
            View.OnClickListener click
    ) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (selected) row.setTag(0x4452484C, Boolean.TRUE);

        View dot = new View(this);
        GradientDrawable dBg = new GradientDrawable();
        dBg.setShape(GradientDrawable.OVAL);
        dBg.setColor(0xFF000000 | colorValue);
        dot.setBackground(dBg);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        dLp.rightMargin = dp(14);
        row.addView(dot, dLp);

        TextView tv = new TextView(this);
        tv.setText(name);
        tv.setTextColor(spec.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            row.addView(DriggyUiTheme.makeIconBadge(
                    this, spec, DriggyUiTheme.IconKind.CHECK, spec.accent, spec.onAccent, 24));
        }
        row.setOnClickListener(click);
        return row;
    }

    private void addStepHeader(LinearLayout col, String title, String lead) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(spec.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(2), dp(6), dp(2), dp(6));
        col.addView(tv);

        TextView sub = new TextView(this);
        sub.setText(lead);
        sub.setTextColor(spec.mutedText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        sub.setLineSpacing(dp(2), 1.08f);
        sub.setPadding(dp(2), 0, dp(2), dp(14));
        col.addView(sub);
    }

    private LinearLayout buildBottomNav() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(20), dp(10), dp(20), dp(16));
        bar.setBackgroundColor(spec.surface);

        if (currentStep > STEP_THEME) {
            TextView backBtn = DriggyUiTheme.makeTonalButton(this, spec, "Назад", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    currentStep = prevStep(currentStep);
                    renderStep();
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bLp.rightMargin = dp(10);
            bar.addView(backBtn, bLp);
        }

        final boolean lastStep = (currentStep >= STEP_DONE);
        TextView nextBtn = DriggyUiTheme.makePrimaryButton(
                this,
                spec,
                lastStep ? "Начать" : "Далее",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (lastStep) {
                            completeOnboarding();
                        } else {
                            currentStep = nextStep(currentStep);
                            renderStep();
                        }
                    }
                }
        );
        bar.addView(nextBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, currentStep > STEP_THEME ? 1.4f : 1f));
        return bar;
    }

    private int dp(int value) {
        return DriggyUiTheme.dp(this, value);
    }
}
