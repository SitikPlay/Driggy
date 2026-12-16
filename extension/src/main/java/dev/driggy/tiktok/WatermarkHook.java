/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея подавления рисования водяного знака в Canvas (класс с маркером "[tiktok_logo]")
 * основана на проекте MargyT (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany
 * и авторы MargyT, GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 */
package dev.driggy.tiktok;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * Подавляет нанесение штампа TikTok поверх локально сохраняемых медиафайлов.
 */
public final class WatermarkHook {

    private WatermarkHook() {}

    public static void drawBitmap(Canvas targetCanvas, Bitmap stampBitmap, float x, float y, Paint paint) {
        if (shouldSkipWatermark(targetCanvas, stampBitmap)) {
            return;
        }
        targetCanvas.drawBitmap(stampBitmap, x, y, paint);
    }

    private static boolean shouldSkipWatermark(Canvas targetCanvas, Bitmap stampBitmap) {
        if (targetCanvas == null || stampBitmap == null || stampBitmap.isRecycled()) {
            return true;
        }
        Boolean override = DownloadHook.getActiveNoWatermarkOverride();
        if (override != null) {
            return override.booleanValue();
        }
        return DriggyConfig.noWatermark();
    }
}
