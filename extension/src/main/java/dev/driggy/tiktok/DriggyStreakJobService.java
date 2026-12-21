/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.Executors;

/**
 * Периодический системный {@code JobService}, страхующий пропуск будильника и
 * гарантирующий своевременное локальное уведомление «Огонёк скоро погаснет».
 */
public final class DriggyStreakJobService extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        Executors.newSingleThreadExecutor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (StreakStore.isConsentGiven(DriggyStreakJobService.this)
                            && StreakStore.isAutoEnabled(DriggyStreakJobService.this)) {
                        long now = System.currentTimeMillis();
                        if (now >= StreakScheduler.todayScheduledTriggerMs(DriggyStreakJobService.this, now)) {
                            StreakSender.runScheduledFromBackground(DriggyStreakJobService.this, "job");
                        } else {
                            StreakSender.checkExpiryGuaranteeOnly(DriggyStreakJobService.this);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    try {
                        jobFinished(params, false);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        StreakSender.requestStop();
        return false;
    }
}
