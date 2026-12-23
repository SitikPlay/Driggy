/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Инъекция точки входа настроек вдохновлена MargyT (https://git.narez.xyz/narezany/MargyT,
 * @narezany, @ttcuz); тихий запуск и таймер перерыва (Focus) написаны независимо.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Наблюдает за активностями TikTok:
 * - применяет тихий старт (обнуление громкости при первом открытии) и фокус-таймер перерыва;
 * - считывает реальную светлую/тёмную палитру экрана настроек;
 * - при отсутствии встроенной Compose-строки {@link DriggyComposeRow} показывает компактную чип-кнопку.
 */
public final class DriggySettingsInjector implements Application.ActivityLifecycleCallbacks {

    public static final String TIKTOK_SETTINGS_ACTIVITY =
            "com.ss.android.ugc.aweme.setting.ui.SettingContainerActivity";
    private static final String MAIN_ACTIVITY = "com.ss.android.ugc.aweme.main.MainActivity";
    private static final String SPLASH_ACTIVITY = "com.ss.android.ugc.aweme.splash.SplashActivity";

    private static boolean isMainLaunchActivity(String className) {
        return MAIN_ACTIVITY.equals(className) || SPLASH_ACTIVITY.equals(className);
    }

    private static final int TAG_WATCHED = 0x44524948; // "DRIH"
    private static volatile WeakReference<Activity> activeSettingsRef = new WeakReference<Activity>(null);
    private static volatile WeakReference<Activity> activeTopRef = new WeakReference<Activity>(null);
    private static volatile boolean initialBadgeSyncTriggered;
    private static volatile boolean updateCheckTriggeredThisSession;
    private static int startedActivityCount;
    private static volatile boolean muteAppliedThisSession;
    private static volatile boolean onboardingScheduledThisSession;
    private static long activeResumeUptimeMs;
    private static long activeAccumulatedMs;
    private static boolean focusTickerRunning;
    private static final Handler FOCUS_HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable FOCUS_CHECK = new Runnable() {
        @Override
        public void run() {
            if (!focusTickerRunning) return;
            checkFocusReminder(AppContext.get());
            if (focusTickerRunning) {
                FOCUS_HANDLER.postDelayed(this, 15000L);
            }
        }
    };

    static void resetFocusCounter() {
        activeAccumulatedMs = 0L;
        if (activeResumeUptimeMs > 0L) {
            activeResumeUptimeMs = SystemClock.uptimeMillis();
        }
    }

    private static void checkFocusReminder(Context ctx) {
        if (ctx == null) return;
        int limitMin = DriggyConfig.focusLimitMinutes();
        if (limitMin <= 0 || activeResumeUptimeMs <= 0L) return;
        long totalMs = activeAccumulatedMs + (SystemClock.uptimeMillis() - activeResumeUptimeMs);
        long limitMs = limitMin * 60_000L;
        if (totalMs >= limitMs) {
            activeAccumulatedMs = 0L;
            activeResumeUptimeMs = SystemClock.uptimeMillis();
            try {
                DriggyUiTheme.showSnackbarWithAction(
                        currentTopActivity() != null ? currentTopActivity() : ctx,
                        "Driggy Фокус: уже " + limitMin + " мин в ленте — пора передохнуть",
                        "Сбросить",
                        new Runnable() {
                            @Override
                            public void run() {
                                resetFocusCounter();
                            }
                        }
                );
            } catch (Throwable t) {
                Log.w("DriggyUI", "Не удалось показать уведомление фокус-таймера", t);
            }
        }
    }

    private static void maybeMuteOnFirstLaunch(Activity activity) {
        if (muteAppliedThisSession || !DriggyConfig.muteOnLaunch()) return;
        muteAppliedThisSession = true;
        try {
            AudioManager am = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void maybeScheduleOnboarding(final Activity mainActivity) {
        if (onboardingScheduledThisSession || DriggyConfig.onboardingCompleted() || mainActivity == null) {
            return;
        }
        if (DriggyChangelog.isRealApkUpgrade(mainActivity)) {
            DriggyConfig.setOnboardingCompleted(true);
            return;
        }
        try {
            final View decor = mainActivity.getWindow() != null ? mainActivity.getWindow().getDecorView() : null;
            if (decor == null) return;

            final Runnable tryLaunch = new Runnable() {
                @Override
                public void run() {
                    if (onboardingScheduledThisSession || DriggyConfig.onboardingCompleted()) return;
                    if (mainActivity.isFinishing() || mainActivity.isDestroyed()) return;
                    if (activeTopRef.get() != mainActivity) return;
                    if (!mainActivity.hasWindowFocus()) return;

                    onboardingScheduledThisSession = true;
                    try {
                        Intent intent = new Intent(mainActivity, DriggyOnboardingActivity.class);
                        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        mainActivity.startActivity(intent);
                        mainActivity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                    } catch (Throwable t) {
                        Log.e("DriggyUI", "Не удалось открыть быструю настройку Driggy", t);
                    }
                }
            };

            if (mainActivity.hasWindowFocus()) {
                FOCUS_HANDLER.postDelayed(tryLaunch, 450L);
            }

            if (decor.getTag(TAG_WATCHED) == null) {
                decor.setTag(TAG_WATCHED, Boolean.TRUE);
                decor.getViewTreeObserver().addOnWindowFocusChangeListener(
                        new ViewTreeObserver.OnWindowFocusChangeListener() {
                            @Override
                            public void onWindowFocusChanged(boolean hasFocus) {
                                if (hasFocus && !onboardingScheduledThisSession && !DriggyConfig.onboardingCompleted()) {
                                    FOCUS_HANDLER.removeCallbacks(tryLaunch);
                                    FOCUS_HANDLER.postDelayed(tryLaunch, 450L);
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            Log.e("DriggyUI", "Ошибка планирования быстрой настройки Driggy", t);
        }
    }

    static Activity currentSettingsActivity() {
        Activity a = activeSettingsRef.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        return a;
    }

    static Activity currentTopActivity() {
        Activity a = activeTopRef.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        return a;
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        AppIconSwitcher.applyTaskAppearance(activity);
    }

    @Override
    public void onActivityStarted(Activity activity) {
        startedActivityCount++;
        if (startedActivityCount == 1 && activity != null) {
            BadgeSyncClient.setAppInForeground(activity.getApplicationContext(), true);
        }
    }

    @Override
    public void onActivityResumed(final Activity activity) {
        if (activity == null) return;
        activeTopRef = new WeakReference<Activity>(activity);
        BadgeSyncClient.setAppInForeground(activity.getApplicationContext(), true);
        boolean postUpdateResync = BadgeSyncClient.consumePostUpdateResyncNeeded();
        String className = activity.getClass().getName();
        boolean isMainHost = isMainLaunchActivity(className);
        if (!initialBadgeSyncTriggered || postUpdateResync || isMainHost) {
            initialBadgeSyncTriggered = true;
            BadgeSyncClient.syncIfDueAsync(activity.getApplicationContext(), postUpdateResync, null);
        }
        AppIconSwitcher.applyTaskAppearance(activity);
        if (isMainHost) {
            maybeMuteOnFirstLaunch(activity);
            StreakScheduler.onAppResumedCatchUp(activity);
            maybeScheduleOnboarding(activity);
            if (DriggyChangelog.shouldShowAfterUpdate(activity)) {
                FOCUS_HANDLER.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        Activity top = currentTopActivity();
                        if (top == activity && !activity.isFinishing() && !activity.isDestroyed()) {
                            DriggyChangelog.maybeShowAfterUpdate(activity);
                        }
                    }
                }, 1200L);
            }
            maybeCheckAppUpdates(activity);
        }
        DriggyUndoManager.attachToActivityIfActive(activity);
        if (!className.startsWith("dev.driggy.tiktok.")) {
            BadgeHook.refreshTrackedViews();
            if (activeResumeUptimeMs == 0L) {
                activeResumeUptimeMs = SystemClock.uptimeMillis();
            }
            if (!focusTickerRunning && DriggyConfig.focusLimitMinutes() > 0) {
                focusTickerRunning = true;
                FOCUS_HANDLER.removeCallbacks(FOCUS_CHECK);
                FOCUS_HANDLER.postDelayed(FOCUS_CHECK, 15000L);
            }
        }
        if (!TIKTOK_SETTINGS_ACTIVITY.equals(className)) return;

        activeSettingsRef = new WeakReference<Activity>(activity);
        try {
            final View decor = activity.getWindow().getDecorView();
            if (decor == null) return;
            final ViewGroup contentExisting = decor.findViewById(android.R.id.content);
            if (contentExisting != null && contentExisting.getChildCount() > 0) {
                View first = contentExisting.getChildAt(0);
                if (first != null && first.getWidth() >= 160) {
                    DriggyThemeSkin.sampleAndSave(activity, first);
                }
            }
            if (decor.getTag(TAG_WATCHED) != null) return;
            decor.setTag(TAG_WATCHED, Boolean.TRUE);

            decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                private boolean scheduled;

                @Override
                public void onGlobalLayout() {
                    if (scheduled || activity.isFinishing() || activity.isDestroyed()) {
                        detach(decor, this);
                        return;
                    }
                    final ViewGroup content = decor.findViewById(android.R.id.content);
                    if (content == null || content.getChildCount() == 0) return;
                    final View screen = content.getChildAt(0);
                    if (screen == null || screen.getWidth() < 160 || screen.getHeight() < 300) return;

                    scheduled = true;
                    detach(decor, this);
                    DriggyThemeSkin.sampleAndSave(activity, screen);

                    // Даём Compose 250 мс на первый кадр меню (если он рисует нативную строку).
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            DriggyThemeSkin skin = DriggyThemeSkin.sampleAndSave(activity, screen);
                            if (DriggyComposeRow.wasDrawnRecently()) {
                                return;
                            }
                            attachCornerChipFallback(activity, content, skin);
                        }
                    }, 250L);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (activeResumeUptimeMs > 0L) {
            activeAccumulatedMs += Math.max(0L, SystemClock.uptimeMillis() - activeResumeUptimeMs);
            activeResumeUptimeMs = 0L;
        }
        focusTickerRunning = false;
        FOCUS_HANDLER.removeCallbacks(FOCUS_CHECK);
    }

    @Override
    public void onActivityStopped(Activity activity) {
        startedActivityCount = Math.max(0, startedActivityCount - 1);
        if (startedActivityCount == 0 && activity != null) {
            BadgeSyncClient.setAppInForeground(activity.getApplicationContext(), false);
        }
    }

    private static void maybeCheckAppUpdates(final Activity mainActivity) {
        if (mainActivity == null || updateCheckTriggeredThisSession || !DriggyConfig.onboardingCompleted()) {
            return;
        }
        updateCheckTriggeredThisSession = true;
        UpdateChecker.maybeCheckInBackgroundAsync(mainActivity.getApplicationContext(), new UpdateChecker.Callback() {
            @Override
            public void onResult(final UpdateChecker.Result res) {
                if (res == null || !res.ok || !res.updateAvailable) return;
                FOCUS_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        final Activity top = currentTopActivity();
                        if (top == null || top.isFinishing() || top.isDestroyed()) return;
                        if (top instanceof DriggyOnboardingActivity) return;
                        if (!UpdateChecker.shouldNotifyAutoUpdate(
                                res.latestTag,
                                DriggyConfig.updateDismissedTag(),
                                "")) {
                            return;
                        }
                        UpdateChecker.markBannerShownInSession(res.latestTag);
                        final String url = (res.releaseUrl != null && !res.releaseUrl.isEmpty())
                                ? res.releaseUrl
                                : UpdateChecker.repositoryHtmlUrl();
                        DriggyUiTheme.showUpdateBanner(
                                top,
                                res.latestTag,
                                url,
                                new View.OnClickListener() {
                                    @Override
                                    public void onClick(View v) {
                                        UpdateChecker.dismissUpdateForLater(res.latestTag);
                                        if (url != null && !url.isEmpty()) {
                                            try {
                                                top.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    }
                                },
                                new View.OnClickListener() {
                                    @Override
                                    public void onClick(View v) {
                                        UpdateChecker.dismissUpdateForLater(res.latestTag);
                                    }
                                }
                        );
                    }
                });
            }
        });
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}

    @Override
    public void onActivityDestroyed(Activity activity) {
        if (activeSettingsRef.get() == activity) {
            activeSettingsRef.clear();
        }
        if (activeTopRef.get() == activity) {
            activeTopRef.clear();
        }
    }

    private static void detach(View view, ViewTreeObserver.OnGlobalLayoutListener listener) {
        try {
            view.getViewTreeObserver().removeOnGlobalLayoutListener(listener);
        } catch (Throwable ignored) {
        }
    }

    private static void attachCornerChipFallback(
            final Activity activity,
            ViewGroup content,
            DriggyThemeSkin skin
    ) {
        try {
            if (!(content instanceof FrameLayout)) return;
            int accent = AccentHook.colour();

            LinearLayout chip = new LinearLayout(activity);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 12), dp(activity, 6));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(skin.card);
            bg.setCornerRadius(dp(activity, 999));
            bg.setStroke(Math.max(1, dp(activity, 1)), skin.stroke);
            chip.setBackground(bg);
            chip.setElevation(dp(activity, 2));

            View dot = DriggyThemeSkin.createEmblemView(activity, accent);
            chip.addView(dot, new LinearLayout.LayoutParams(dp(activity, 20), dp(activity, 20)));

            TextView label = new TextView(activity);
            label.setText("Driggy \u203A");
            label.setTextColor(skin.text);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams lpText = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpText.leftMargin = dp(activity, 7);
            chip.addView(label, lpText);

            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        activity.startActivity(new Intent(activity, DriggySettingsActivity.class));
                    } catch (Throwable t) {
                        Log.e("DriggyUI", "Не удалось открыть DriggySettingsActivity с чипа", t);
                    }
                }
            });

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.gravity = Gravity.TOP | Gravity.END;
            params.topMargin = resolveStatusBarHeight(activity) + dp(activity, 10);
            params.rightMargin = dp(activity, 16);
            content.addView(chip, params);
        } catch (Throwable ignored) {
        }
    }

    private static int resolveStatusBarHeight(Activity activity) {
        try {
            WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
            if (insets != null && insets.getSystemWindowInsetTop() > 0) {
                return insets.getSystemWindowInsetTop();
            }
        } catch (Throwable ignored) {
        }
        try {
            int resId = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) return activity.getResources().getDimensionPixelSize(resId);
        } catch (Throwable ignored) {
        }
        return dp(activity, 28);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
