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

import java.util.concurrent.Executors;

/**
 * Получатель суточного будильника {@code AlarmManager} для продления огоньков и гарантии уведомления.
 */
public final class DriggyStreakAlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null) return;
        final PendingResult pr = goAsync();
        Executors.newSingleThreadExecutor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    StreakScheduler.rescheduleDailyAlarmOnly(context);
                    StreakSender.runScheduledFromBackground(context, "alarm");
                } catch (Throwable ignored) {
                } finally {
                    try {
                        pr.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }
}
