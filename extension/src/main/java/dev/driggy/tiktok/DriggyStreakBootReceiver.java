/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Обработчик загрузки устройства ({@code BOOT_COMPLETED} / {@code MY_PACKAGE_REPLACED}).
 * Строго по требованию: только заново ставит будильник и больше ничего не делает.
 */
public final class DriggyStreakBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            StreakScheduler.rescheduleDailyAlarmOnly(context);
        }
    }
}
