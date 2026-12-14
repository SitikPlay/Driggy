/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Application;
import android.content.Context;

/**
 * Хранит {@link Context} приложения TikTok, инициализируясь через {@link DriggyInitProvider}
 * ещё до запуска {@code Application.onCreate()}, с резервным чтением через {@code ActivityThread}.
 */
public final class AppContext {

    private static volatile Context sContext;

    private AppContext() {}

    public static void init(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        sContext = app != null ? app : context;
    }

    public static Context get() {
        Context cached = sContext;
        if (cached != null) return cached;
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object app = threadClass.getMethod("currentApplication").invoke(null);
            if (app instanceof Application) {
                sContext = ((Application) app).getApplicationContext();
            }
        } catch (Throwable ignored) {
        }
        return sContext;
    }
}
