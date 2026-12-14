/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

/**
 * Внутренняя точка запуска Driggy при старте TikTok (до {@code Application.onCreate()}).
 * Провайдер не экспортируется, не отдаёт никаких данных наружу и не обращается в сеть.
 */
public final class DriggyInitProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) return true;
        AppContext.init(context);
        try {
            DriggyConfig.warmUp();
        } catch (Throwable ignored) {
        }
        try {
            BadgeHook.preload(context);
        } catch (Throwable ignored) {
        }
        try {
            AppIconSwitcher.syncOnStartup(context);
        } catch (Throwable ignored) {
        }
        try {
            Context app = context.getApplicationContext();
            if (app instanceof Application) {
                ((Application) app).registerActivityLifecycleCallbacks(new DriggySettingsInjector());
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
