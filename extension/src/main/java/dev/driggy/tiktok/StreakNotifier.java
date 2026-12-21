/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.util.List;

/**
 * Локальные системные уведомления Driggy для гарантийного напоминания об огоньке
 * и предупреждений об ошибках / удалённом стикере.
 */
final class StreakNotifier {

    private static final String TAG = "DriggyStreakNotif";
    private static final String CHANNEL_ID = "driggy_streaks_alerts";
    private static final String CHANNEL_NAME = "Огоньки Driggy";
    private static final int NOTIF_EXPIRING_ID = 48101;
    private static final int NOTIF_STICKER_ERR_ID = 48102;

    private StreakNotifier() {}

    static boolean canPostNotifications(Context ctx) {
        if (ctx == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) return false;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled())) return false;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = nm.getNotificationChannel(CHANNEL_ID);
                if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean notifyStreakExpiring(Context ctx, List<StreakInspector.StreakChatInfo> atRisk) {
        if (ctx == null || atRisk == null || atRisk.isEmpty() || !canPostNotifications(ctx)) {
            return false;
        }
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            ensureChannel(nm);

            StreakInspector.StreakChatInfo first = atRisk.get(0);
            String title = "Огонёк скоро погаснет, откройте чат";
            String body;
            if (atRisk.size() == 1) {
                body = first.displayName + " (" + first.streakDays + " дн.) — осталось "
                        + StreakInspector.formatDurationShort(first.remainingToLoseMs);
            } else {
                body = first.displayName + " и ещё " + (atRisk.size() - 1)
                        + " чат(а). Ближайший: осталось "
                        + StreakInspector.formatDurationShort(first.remainingToLoseMs);
            }

            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            if (launch == null) {
                launch = new Intent(ctx, DriggySettingsActivity.class);
                launch.putExtra("driggy_page", "streaks");
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    ctx,
                    NOTIF_EXPIRING_ID,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | immutableFlag()
            );

            Notification.Builder b = buildNotification(ctx, title, body, pi, first.displayName);
            nm.notify(NOTIF_EXPIRING_ID, b.build());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось показать уведомление об огоньке", t);
            return false;
        }
    }

    static void notifyActionNeeded(Context ctx, String title, String body) {
        if (ctx == null || title == null || body == null || !canPostNotifications(ctx)) {
            return;
        }
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm);

            Intent settingsIntent = new Intent(ctx, DriggySettingsActivity.class);
            settingsIntent.putExtra("driggy_page", "streaks");
            settingsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    ctx,
                    NOTIF_STICKER_ERR_ID,
                    settingsIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | immutableFlag()
            );

            Notification.Builder b = buildNotification(ctx, title, body, pi, null);
            nm.notify(NOTIF_STICKER_ERR_ID, b.build());
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось показать сервисное уведомление", t);
        }
    }

    private static Notification.Builder buildNotification(
            Context ctx,
            String title,
            String body,
            PendingIntent pi,
            String bigPrefix
    ) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
        b.setSmallIcon(ctx.getApplicationInfo().icon)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH);
        if (pi != null) {
            b.setContentIntent(pi);
        }
        return b;
    }

    private static void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
        if (existing != null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
        );
        ch.setDescription("Напоминания о скором угасании огонька и статусе автоотправки");
        nm.createNotificationChannel(ch);
    }

    private static int immutableFlag() {
        return Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
    }
}
