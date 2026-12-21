/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Планировщик расписания и запасной проверки огоньков.
 * Комбинирует суточный {@code AlarmManager.setAndAllowWhileIdle} (с перемещением на время + 0–12 мин),
 * периодический {@code JobScheduler} (~2ч) и догоняющую проверку при открытии TikTok.
 */
final class StreakScheduler {

    private static final String TAG = "DriggyStreakSched";
    private static final int ALARM_REQUEST_CODE = 48110;
    private static final int JOB_ID = 48120;
    private static final long RESUME_COOLDOWN_MS = 5L * 60_000L;

    private static final ExecutorService SCHED_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile long lastResumeCheckMs = 0L;

    private StreakScheduler() {}

    static void rescheduleAll(Context context) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null) return;
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.supported || !StreakStore.isConsentGiven(ctx) || !StreakStore.isAutoEnabled(ctx)) {
            cancelAll(ctx);
            return;
        }
        rescheduleDailyAlarmOnly(ctx);
        schedulePeriodicCheckJob(ctx);
    }

    static void rescheduleDailyAlarmOnly(Context context) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null) return;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = alarmPendingIntent(ctx, PendingIntent.FLAG_UPDATE_CURRENT);
            am.cancel(pi);

            if (!StreakStore.isConsentGiven(ctx) || !StreakStore.isAutoEnabled(ctx)) {
                return;
            }
            StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
            if (!meta.supported) return;

            long nextTriggerMs = StreakStore.computeNextScheduledTriggerMs(ctx, System.currentTimeMillis());
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextTriggerMs, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, nextTriggerMs, pi);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось установить будильник огоньков", t);
        }
    }

    static void cancelAll(Context context) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null) return;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                PendingIntent pi = alarmPendingIntent(ctx, PendingIntent.FLAG_NO_CREATE);
                if (pi != null) {
                    am.cancel(pi);
                    pi.cancel();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) {
                js.cancel(JOB_ID);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Вызывается при возврате главной активности TikTok.
     * Если пользователь открыл приложение после запланированного времени (и холодный фон был убит Doze/OEM),
     * аккуратно догоняет проверку в фоне после прогрева IM SDK.
     */
    static void onAppResumedCatchUp(Context context) {
        final Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null) return;
        if (!StreakStore.isConsentGiven(ctx) || !StreakStore.isAutoEnabled(ctx)) return;
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.supported) return;

        long now = System.currentTimeMillis();
        if (now - lastResumeCheckMs < RESUME_COOLDOWN_MS) return;
        lastResumeCheckMs = now;

        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                SCHED_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            rescheduleAll(ctx);
                            long curMs = System.currentTimeMillis();
                            if (curMs >= todayScheduledTriggerMs(ctx, curMs)) {
                                StreakSender.runScheduledFromBackground(ctx, "app_open");
                            } else {
                                StreakSender.checkExpiryGuaranteeOnly(ctx);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        }, 3500L);
    }

    private static void schedulePeriodicCheckJob(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(ctx, DriggyStreakJobService.class);
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, cn)
                    .setPersisted(true)
                    .setPeriodic(2L * 3600_000L);
            js.schedule(b.build());
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось запланировать периодическую проверку JobScheduler", t);
        }
    }

    static long todayScheduledTriggerMs(Context ctx, long nowMs) {
        return StreakStore.todayScheduledTriggerMs(ctx, nowMs);
    }

    private static PendingIntent alarmPendingIntent(Context ctx, int extraFlag) {
        Intent i = new Intent(ctx, DriggyStreakAlarmReceiver.class);
        i.setAction("dev.driggy.tiktok.ACTION_STREAK_ALARM");
        int mutability = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        return PendingIntent.getBroadcast(ctx, ALARM_REQUEST_CODE, i, extraFlag | mutability);
    }
}
