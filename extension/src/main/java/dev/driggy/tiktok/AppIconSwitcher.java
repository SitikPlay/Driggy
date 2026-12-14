/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Переключение ярлыка через activity-alias основано на идее MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany).
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.io.InputStream;
import java.util.Properties;

/**
 * Переключатель иконки и имени приложения в лаунчере и списке недавних:
 * по умолчанию «Driggy» с фирменной эмблемой, при включении «Притвориться TikTok» —
 * оригинальная иконка и название «TikTok».
 */
public final class AppIconSwitcher {

    public static final String ALIAS_DRIGGY = "dev.driggy.tiktok.LauncherDriggy";
    public static final String ALIAS_TIKTOK = "dev.driggy.tiktok.LauncherTikTok";
    private static final String RUNTIME_PROPS = "driggy_runtime.properties";

    private static volatile boolean idsLoaded;
    private static int cachedDriggyResId;
    private static int cachedTiktokResId;
    private static volatile Bitmap cachedDriggyBitmap;
    private static volatile Bitmap cachedTiktokBitmap;

    private AppIconSwitcher() {}

    public static void syncOnStartup(Context context) {
        if (context == null) return;
        syncLauncherComponents(context, DriggyConfig.disguiseAsTikTok());
    }

    public static boolean applyDisguise(Context context, boolean disguise, Activity currentActivity) {
        DriggyConfig.setBool(DriggyConfig.KEY_DISGUISE_TIKTOK, disguise);
        boolean switched = context != null && syncLauncherComponents(context, disguise);
        if (currentActivity != null) {
            applyTaskAppearance(currentActivity);
        }
        return switched;
    }

    public static void applyTaskAppearance(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 21) return;
        try {
            boolean disguise = DriggyConfig.disguiseAsTikTok();
            String label = disguise ? "TikTok" : "Driggy";
            Bitmap icon = disguise ? getTiktokBitmap(activity) : getDriggyBitmap();
            if (icon != null && !icon.isRecycled()) {
                activity.setTaskDescription(new ActivityManager.TaskDescription(label, icon));
            } else {
                activity.setTaskDescription(new ActivityManager.TaskDescription(label));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean syncLauncherComponents(Context context, boolean disguise) {
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            String pkg = context.getPackageName();
            ComponentName driggyComp = new ComponentName(pkg, ALIAS_DRIGGY);
            ComponentName tiktokComp = new ComponentName(pkg, ALIAS_TIKTOK);

            // Проверяем, что оба <activity-alias> действительно есть в манифесте
            pm.getActivityInfo(driggyComp, PackageManager.MATCH_DISABLED_COMPONENTS);
            pm.getActivityInfo(tiktokComp, PackageManager.MATCH_DISABLED_COMPONENTS);

            ComponentName enableTarget = disguise ? tiktokComp : driggyComp;
            ComponentName disableTarget = disguise ? driggyComp : tiktokComp;

            int enableCur = pm.getComponentEnabledSetting(enableTarget);
            int disableCur = pm.getComponentEnabledSetting(disableTarget);

            // Сначала включаем новый ярлык, затем отключаем старый — система не теряет LAUNCHER.
            if (enableCur != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(
                        enableTarget,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                );
            }
            if (disableCur != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(
                        disableTarget,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                );
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureRuntimeIds(Context context) {
        if (idsLoaded || context == null) return;
        synchronized (AppIconSwitcher.class) {
            if (idsLoaded) return;
            try (InputStream is = context.getAssets().open(RUNTIME_PROPS)) {
                Properties p = new Properties();
                p.load(is);
                cachedDriggyResId = parseHexId(p.getProperty("app_icon_driggy_id"));
                cachedTiktokResId = parseHexId(p.getProperty("app_icon_tiktok_id"));
            } catch (Throwable ignored) {
            }
            idsLoaded = true;
        }
    }

    private static int parseHexId(String raw) {
        if (raw == null) return 0;
        String t = raw.trim().toLowerCase();
        try {
            if (t.startsWith("0x")) {
                return (int) Long.parseLong(t.substring(2), 16);
            }
            return Integer.parseInt(t);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Bitmap getDriggyBitmap() {
        Bitmap cached = cachedDriggyBitmap;
        if (cached != null && !cached.isRecycled()) return cached;
        synchronized (AppIconSwitcher.class) {
            if (cachedDriggyBitmap != null && !cachedDriggyBitmap.isRecycled()) return cachedDriggyBitmap;
            Bitmap bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            DriggyThemeSkin.drawEmblem(c, 0f, 0f, 128f, 0xFF0D9D6B, 255);
            cachedDriggyBitmap = bmp;
            return bmp;
        }
    }

    private static Bitmap getTiktokBitmap(Context context) {
        Bitmap cached = cachedTiktokBitmap;
        if (cached != null && !cached.isRecycled()) return cached;
        ensureRuntimeIds(context);
        int resId = cachedTiktokResId != 0 ? cachedTiktokResId : 0x7f0e0002;
        try {
            Drawable d = context.getResources().getDrawable(resId, context.getTheme());
            if (d == null) return null;
            Bitmap bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, 128, 128);
            d.draw(c);
            cachedTiktokBitmap = bmp;
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
