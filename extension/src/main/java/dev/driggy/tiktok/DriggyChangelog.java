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
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.util.Log;
import android.view.View;

/**
 * Экран «Что изменилось»: показывается один раз после обновления приложения
 * и доступен повторно в разделе «О Driggy».
 */
public final class DriggyChangelog {

    private static final String TAG = "DriggyChangelog";
    private static volatile boolean shownInProcess;

    private DriggyChangelog() {}

    public static String currentVersion() {
        return DriggyConfig.DRIGGY_RELEASE_VERSION;
    }

    public static String buildSummaryText() {
        return "В версии Driggy " + currentVersion() + " добавлено:\n\n"
                + "• Умный поиск по настройкам: ищет по названиям и описаниям, сразу открывает раздел, прокручивает к нужной строке и подсвечивает её.\n"
                + "• Предпросмотр темы: перед включением оформления можно посмотреть несколько реальных экранов и подтвердить выбор кнопкой «Применить».\n"
                + "• Свои шрифты: выбор из встроенных вариантов или импорт файла .ttf / .otf с проверкой и предпросмотром — только для экранов Driggy.\n"
                + "• Избранные настройки: долгое нажатие добавляет нужную настройку на главный экран или убирает её обратно.\n"
                + "• Быстрая отмена: после смены темы, шрифта или сброса настроек появляется кнопка «Отменить», работающая и после перехода на другой экран.\n"
                + "• Проверка резервной копии: перед сохранением показан состав копии, а перед импортом — дата, версия формата и список изменений.\n"
                + "• Сброс одного раздела: отдельные кнопки сброса для оформления, ленты, плеера и дополнительных настроек с просмотром изменений до подтверждения, плюс общий сброс.";
    }

    /**
     * Возвращает true только если приложение уже использовалось до обновления,
     * и пользователь ещё не видел список изменений текущей версии.
     */
    public static boolean shouldShowAfterUpdate(Context context) {
        if (context == null) return false;
        AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        SharedPreferences sp = DriggyConfig.prefs();
        if (sp == null) return false;
        boolean initialized = sp.getBoolean(DriggyConfig.KEY_INITIALIZED, false);
        if (!initialized) {
            return false;
        }
        boolean onboardingDone = sp.getBoolean(DriggyConfig.KEY_ONBOARDING_COMPLETED, false);
        boolean apkUpgraded = isRealApkUpgrade(context);
        if (!onboardingDone && !apkUpgraded) {
            return false;
        }
        String seen = DriggyConfig.lastSeenChangelogVersion();
        return !currentVersion().equals(seen);
    }

    static boolean isRealApkUpgrade(Context context) {
        if (context == null) return false;
        try {
            android.content.pm.PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            android.content.pm.PackageInfo pi = pm.getPackageInfo(context.getPackageName(), 0);
            return pi != null && pi.lastUpdateTime > pi.firstInstallTime + 15_000L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void markSeen(Context context) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        shownInProcess = true;
        DriggyConfig.markChangelogSeen(currentVersion());
    }

    static void resetSessionFlagForTest() {
        shownInProcess = false;
    }

    static void maybeShowAfterUpdate(final Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (shownInProcess) return;
        if (activity instanceof DriggyOnboardingActivity || activity instanceof DriggyAdEditorActivity) {
            return;
        }
        if (!shouldShowAfterUpdate(activity)) {
            return;
        }
        shownInProcess = true;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (!shouldShowAfterUpdate(activity)) return;
                markSeen(activity);
                showDialog(activity, DriggyUiTheme.resolve(activity));
            }
        });
    }

    static void showDialog(final Context ctx, DriggyUiTheme.Spec spec) {
        if (ctx == null) return;
        try {
            DriggyUiTheme.Spec active = spec != null ? spec : DriggyUiTheme.resolve(ctx);
            View badge = DriggyUiTheme.makeIconBadge(
                    ctx,
                    active,
                    DriggyUiTheme.IconKind.INFO,
                    active.standard ? Color.TRANSPARENT : active.primaryContainer,
                    active.standard ? active.accent : active.onPrimaryContainer,
                    active.standard ? 30 : 42
            );
            DriggyUiTheme.showDialog(
                    ctx,
                    active,
                    badge,
                    "Что изменилось в Driggy " + currentVersion(),
                    buildSummaryText(),
                    null,
                    "Понятно",
                    new DriggyUiTheme.DialogAction() {
                        @Override
                        public boolean onClick(Dialog dialog) {
                            markSeen(ctx);
                            return true;
                        }
                    },
                    null,
                    null
            );
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось показать окно «Что изменилось»", t);
        }
    }
}
