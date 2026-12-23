/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Кратковременная отмена («Отменить») для смены темы, шрифта и сброса настроек.
 *
 * Снимок хранит все связанные настройки и копию файла пользовательского шрифта,
 * а плашка прикрепляется к текущему верхнему экрану, поэтому отмена работает
 * даже после быстрого перехода на другой экран или возврата «Назад».
 */
public final class DriggyUndoManager {

    public static final long UNDO_WINDOW_MS = 8000L;
    private static final String TAG = "DriggyUndo";
    private static final Integer UNDO_BAR_TAG = Integer.valueOf(0x4452554E); // "DRUN"

    interface Clock {
        long nowMs();
    }

    private static final Clock SYSTEM_CLOCK = new Clock() {
        @Override
        public long nowMs() {
            return SystemClock.elapsedRealtime();
        }
    };

    public static final class StateSnapshot {
        final int uiThemeMode;
        final boolean amoledDark;
        final int accentMode;
        final int accentColor;
        final String fontPreset;
        final String customFontPath;
        final String customFontName;

        final boolean regionEnabled;
        final String regionCountry;
        final List<String> favoriteSettingIds;

        final boolean noWatermark;
        final boolean alwaysSave;
        final boolean alwaysSeekbar;
        final boolean speedLock;
        final int speedCancelLevel;
        final boolean antiDoubleLike;
        final boolean muteOnStart;
        final boolean videoChapters;
        final boolean chaptersEditorEnabled;
        final boolean hidePauseSearch;

        final boolean hideAds;
        final boolean hideAiContent;
        final boolean hideLive;
        final boolean hideTopLive;
        final boolean hideShop;
        final boolean hidePhotos;
        final boolean hideShortClips;
        final boolean hideReposts;
        final boolean hideAutoDub;
        final boolean reportAdShare;
        final boolean adDatasetContribute;
        final int focusLimitMin;

        final boolean cleanShareLinks;
        final boolean copyComments;
        final boolean commentRepost;
        final boolean russianVoiceSearch;
        final boolean tiktokNewEmojis;

        private StateSnapshot(
                int uiThemeMode,
                boolean amoledDark,
                int accentMode,
                int accentColor,
                String fontPreset,
                String customFontPath,
                String customFontName,
                boolean regionEnabled,
                String regionCountry,
                List<String> favoriteSettingIds,
                boolean noWatermark,
                boolean alwaysSave,
                boolean alwaysSeekbar,
                boolean speedLock,
                int speedCancelLevel,
                boolean antiDoubleLike,
                boolean muteOnStart,
                boolean videoChapters,
                boolean chaptersEditorEnabled,
                boolean hidePauseSearch,
                boolean hideAds,
                boolean hideAiContent,
                boolean hideLive,
                boolean hideTopLive,
                boolean hideShop,
                boolean hidePhotos,
                boolean hideShortClips,
                boolean hideReposts,
                boolean hideAutoDub,
                boolean reportAdShare,
                boolean adDatasetContribute,
                int focusLimitMin,
                boolean cleanShareLinks,
                boolean copyComments,
                boolean commentRepost,
                boolean russianVoiceSearch,
                boolean tiktokNewEmojis
        ) {
            this.uiThemeMode = uiThemeMode;
            this.amoledDark = amoledDark;
            this.accentMode = accentMode;
            this.accentColor = accentColor;
            this.fontPreset = fontPreset;
            this.customFontPath = customFontPath;
            this.customFontName = customFontName;
            this.regionEnabled = regionEnabled;
            this.regionCountry = regionCountry;
            this.favoriteSettingIds = favoriteSettingIds;
            this.noWatermark = noWatermark;
            this.alwaysSave = alwaysSave;
            this.alwaysSeekbar = alwaysSeekbar;
            this.speedLock = speedLock;
            this.speedCancelLevel = speedCancelLevel;
            this.antiDoubleLike = antiDoubleLike;
            this.muteOnStart = muteOnStart;
            this.videoChapters = videoChapters;
            this.chaptersEditorEnabled = chaptersEditorEnabled;
            this.hidePauseSearch = hidePauseSearch;
            this.hideAds = hideAds;
            this.hideAiContent = hideAiContent;
            this.hideLive = hideLive;
            this.hideTopLive = hideTopLive;
            this.hideShop = hideShop;
            this.hidePhotos = hidePhotos;
            this.hideShortClips = hideShortClips;
            this.hideReposts = hideReposts;
            this.hideAutoDub = hideAutoDub;
            this.reportAdShare = reportAdShare;
            this.adDatasetContribute = adDatasetContribute;
            this.focusLimitMin = focusLimitMin;
            this.cleanShareLinks = cleanShareLinks;
            this.copyComments = copyComments;
            this.commentRepost = commentRepost;
            this.russianVoiceSearch = russianVoiceSearch;
            this.tiktokNewEmojis = tiktokNewEmojis;
        }

        public static StateSnapshot capture(Context context) {
            if (context != null) {
                AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
                DriggyFontManager.snapshotCustomFontForUndo(context);
            }
            return new StateSnapshot(
                    DriggyConfig.uiThemeMode(),
                    DriggyConfig.amoledDark(),
                    DriggyConfig.accentMode(),
                    DriggyConfig.storedAccentColor(),
                    DriggyConfig.fontPreset(),
                    DriggyConfig.customFontPath(),
                    DriggyConfig.customFontName(),
                    DriggyConfig.isRegionEnabled(),
                    DriggyConfig.regionIso(),
                    DriggyConfig.favoriteSettingIds(),
                    DriggyConfig.noWatermark(),
                    DriggyConfig.alwaysAllowSave(),
                    DriggyConfig.alwaysSeekbar(),
                    DriggyConfig.speedLock(),
                    DriggyConfig.speedCancelLevel(),
                    DriggyConfig.antiAccidentalLike(),
                    DriggyConfig.muteOnLaunch(),
                    DriggyConfig.videoChaptersEnabled(),
                    DriggyConfig.chaptersEditorEnabled(),
                    DriggyConfig.hidePauseSearch(),
                    DriggyConfig.hideAds(),
                    DriggyConfig.hideAiContent(),
                    DriggyConfig.hideLive(),
                    DriggyConfig.hideTopLiveButton(),
                    DriggyConfig.hideShop(),
                    DriggyConfig.hidePhotos(),
                    DriggyConfig.hideShortClips(),
                    DriggyConfig.hideReposts(),
                    DriggyConfig.hideAutoDub(),
                    DriggyConfig.reportAdShare(),
                    DriggyConfig.adDatasetContribute(),
                    DriggyConfig.focusLimitMinutes(),
                    DriggyConfig.cleanShareLinks(),
                    DriggyConfig.copyComments(),
                    DriggyConfig.commentRepost(),
                    DriggyConfig.russianVoiceSearch(),
                    DriggyConfig.tiktokNewEmojis()
            );
        }
    }

    private static final class PendingEntry {
        final long id;
        final String message;
        final long expiresAtMs;
        final StateSnapshot snapshot;

        PendingEntry(long id, String message, long expiresAtMs, StateSnapshot snapshot) {
            this.id = id;
            this.message = message;
            this.expiresAtMs = expiresAtMs;
            this.snapshot = snapshot;
        }
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile Clock clockOverride;
    private static PendingEntry pending;
    private static long nextId = 1L;
    private static WeakReference<Activity> mountedActivityRef = new WeakReference<Activity>(null);

    private DriggyUndoManager() {}

    static void setClockForTest(Clock clock) {
        clockOverride = clock;
    }

    private static long nowMs() {
        Clock ov = clockOverride;
        return ov != null ? ov.nowMs() : SYSTEM_CLOCK.nowMs();
    }

    public static synchronized void record(Context context, String message, StateSnapshot before) {
        if (before == null) return;
        long now = nowMs();
        String msg = (message == null || message.trim().isEmpty()) ? "Изменение применено" : message.trim();
        pending = new PendingEntry(nextId++, msg, now + UNDO_WINDOW_MS, before);
        Activity host = context != null ? DriggyUiTheme.findActivity(context) : null;
        if (host != null) {
            attachToActivityIfActive(host);
        }
    }

    public static synchronized boolean hasActiveUndo() {
        if (pending == null) return false;
        if (nowMs() >= pending.expiresAtMs) {
            pending = null;
            return false;
        }
        return true;
    }

    public static synchronized long remainingMillis() {
        if (!hasActiveUndo() || pending == null) return 0L;
        return Math.max(0L, pending.expiresAtMs - nowMs());
    }

    public static synchronized String activeMessage() {
        return hasActiveUndo() && pending != null ? pending.message : "";
    }

    public static synchronized void clear() {
        pending = null;
        detachFromMounted();
    }

    public static boolean undo(Context context) {
        final PendingEntry entry;
        synchronized (DriggyUndoManager.class) {
            if (!hasActiveUndo() || pending == null) {
                pending = null;
                detachFromMounted();
                return false;
            }
            entry = pending;
            pending = null;
        }
        boolean restored = restoreSnapshot(context, entry.snapshot);
        detachFromMounted();
        if (restored && context != null) {
            try {
                DriggyUiTheme.notifyThemeChanged();
            } catch (Throwable ignored) {
            }
            Activity host = DriggyUiTheme.findActivity(context);
            if (host == null) host = DriggySettingsInjector.currentTopActivity();
            if (host != null) {
                try {
                    DriggyUiTheme.showSnackbar(host, "Изменение отменено");
                } catch (Throwable ignored) {
                }
            }
        }
        return restored;
    }

    static boolean restoreSnapshot(Context context, StateSnapshot snap) {
        if (snap == null) return false;
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        synchronized (DriggyConfig.class) {
            SharedPreferences sp = DriggyConfig.prefs();
            if (sp == null) return false;
            SharedPreferences.Editor ed = sp.edit();
            ed.putBoolean(DriggyConfig.KEY_INITIALIZED, true);
            ed.putInt(DriggyConfig.KEY_UI_THEME_MODE, snap.uiThemeMode);
            ed.putBoolean(DriggyConfig.KEY_AMOLED_DARK, snap.amoledDark);
            ed.putInt(DriggyConfig.KEY_ACCENT_MODE, snap.accentMode);
            ed.putInt(DriggyConfig.KEY_ACCENT_COLOR, snap.accentColor);
            ed.putBoolean(DriggyConfig.KEY_LOADING_SHAPES, false);
            ed.putString(DriggyConfig.KEY_FONT_PRESET, snap.fontPreset);

            ed.putBoolean(DriggyConfig.KEY_REGION_ENABLED, snap.regionEnabled);
            ed.putString(DriggyConfig.KEY_REGION_COUNTRY, snap.regionCountry);

            ed.putBoolean(DriggyConfig.KEY_NO_WATERMARK, snap.noWatermark);
            ed.putBoolean(DriggyConfig.KEY_ALWAYS_SAVE, snap.alwaysSave);
            ed.putBoolean(DriggyConfig.KEY_ALWAYS_SEEKBAR, snap.alwaysSeekbar);
            ed.putBoolean(DriggyConfig.KEY_SPEED_LOCK, snap.speedLock);
            ed.putInt(DriggyConfig.KEY_SPEED_CANCEL_LEVEL, snap.speedCancelLevel);
            ed.putBoolean(DriggyConfig.KEY_ANTI_DOUBLE_LIKE, snap.antiDoubleLike);
            ed.putBoolean(DriggyConfig.KEY_MUTE_ON_START, snap.muteOnStart);
            ed.putBoolean(DriggyConfig.KEY_VIDEO_CHAPTERS, snap.videoChapters);
            ed.putBoolean(DriggyConfig.KEY_CHAPTERS_EDITOR_ENABLED, snap.chaptersEditorEnabled);
            ed.putBoolean(DriggyConfig.KEY_HIDE_PAUSE_SEARCH, snap.hidePauseSearch);

            ed.putBoolean(DriggyConfig.KEY_HIDE_ADS, snap.hideAds);
            ed.putBoolean(DriggyConfig.KEY_HIDE_AI_CONTENT, snap.hideAiContent);
            ed.putBoolean(DriggyConfig.KEY_HIDE_LIVE, snap.hideLive);
            ed.putBoolean(DriggyConfig.KEY_HIDE_TOP_LIVE, snap.hideTopLive);
            ed.putBoolean(DriggyConfig.KEY_HIDE_SHOP, snap.hideShop);
            ed.putBoolean(DriggyConfig.KEY_HIDE_PHOTOS, snap.hidePhotos);
            ed.putBoolean(DriggyConfig.KEY_HIDE_SHORT_CLIPS, snap.hideShortClips);
            ed.putBoolean(DriggyConfig.KEY_HIDE_REPOSTS, snap.hideReposts);
            ed.putBoolean(DriggyConfig.KEY_HIDE_AUTO_DUB, snap.hideAutoDub);
            ed.putBoolean(DriggyConfig.KEY_REPORT_AD_SHARE, snap.reportAdShare);
            ed.putBoolean(DriggyConfig.KEY_AD_DATASET_CONTRIBUTE, snap.adDatasetContribute);
            ed.putInt(DriggyConfig.KEY_FOCUS_LIMIT_MIN, snap.focusLimitMin);

            ed.putBoolean(DriggyConfig.KEY_CLEAN_SHARE_LINKS, snap.cleanShareLinks);
            ed.putBoolean(DriggyConfig.KEY_COPY_COMMENTS, snap.copyComments);
            ed.putBoolean(DriggyConfig.KEY_COMMENT_REPOST, snap.commentRepost);
            ed.putBoolean(DriggyConfig.KEY_RUSSIAN_VOICE_SEARCH, snap.russianVoiceSearch);
            ed.putBoolean(DriggyConfig.KEY_TIKTOK_NEW_EMOJIS, snap.tiktokNewEmojis);
            ed.apply();

            DriggyConfig.setFavoriteSettingIds(snap.favoriteSettingIds);
            if (DriggyConfig.FONT_CUSTOM.equals(snap.fontPreset) && !snap.customFontPath.isEmpty()) {
                if (context != null) {
                    DriggyFontManager.restoreCustomFontFromUndo(context, snap.customFontPath, snap.customFontName);
                } else {
                    DriggyConfig.setCustomFont(snap.customFontPath, snap.customFontName);
                }
            } else {
                DriggyConfig.clearCustomFont();
                DriggyConfig.setFontPreset(snap.fontPreset);
            }

            DriggyConfig.invalidateFeatureCaches();
            AccentHook.invalidateCache();
            DriggyFontManager.invalidateCache();
        }
        try {
            PlayerHook.resetSkipGuards();
        } catch (Throwable ignored) {
        }
        try {
            PlayerHook.refreshAll();
        } catch (Throwable ignored) {
        }
        try {
            VideoChaptersHelper.refreshSeekBarsUi();
        } catch (Throwable ignored) {
        }
        try {
            DriggySettingsInjector.resetFocusCounter();
        } catch (Throwable ignored) {
        }
        return true;
    }

    static void attachToActivityIfActive(final Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (activity instanceof DriggyOnboardingActivity) return;
        final PendingEntry current;
        final long leftMs;
        synchronized (DriggyUndoManager.class) {
            if (!hasActiveUndo() || pending == null) {
                detachFromMounted();
                return;
            }
            current = pending;
            leftMs = Math.max(200L, current.expiresAtMs - nowMs());
        }

        Runnable mountTask = new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                synchronized (DriggyUndoManager.class) {
                    if (pending == null || pending.id != current.id || nowMs() >= current.expiresAtMs) {
                        return;
                    }
                }
                Activity prev = mountedActivityRef.get();
                if (prev != null && prev != activity) {
                    removeBarFromActivity(prev);
                }
                mountedActivityRef = new WeakReference<Activity>(activity);
                mountBarOnActivity(activity, current, leftMs);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mountTask.run();
        } else {
            MAIN_HANDLER.post(mountTask);
        }
    }

    private static void mountBarOnActivity(final Activity activity, final PendingEntry entry, long leftMs) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof FrameLayout)) return;
            final FrameLayout hostFrame = (FrameLayout) content;
            removeBarFromFrame(hostFrame);

            DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(activity);
            DriggyMd3.Palette m3 = spec.palette;
            int barBg = spec.standard ? (spec.dark ? 0xFF25262C : 0xFF161823) : m3.inverseSurface;
            int barFg = spec.standard ? 0xFFF5F6FA : m3.inverseOnSurface;
            int barAction = spec.standard ? AccentHook.TIKTOK_PINK : m3.inversePrimary;

            final LinearLayout bar = new LinearLayout(activity);
            bar.setTag(UNDO_BAR_TAG);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setMinimumHeight(dp(activity, 52));
            bar.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 8), dp(activity, 10));
            bar.setElevation(dp(activity, 12));
            bar.setClickable(true);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(barBg);
            bg.setCornerRadius(dp(activity, spec.standard ? 12 : 16));
            bg.setStroke(Math.max(1, dp(activity, 1)), DriggyUiTheme.applyAlpha(barAction, 0.35f));
            bar.setBackground(bg);

            TextView msgTv = new TextView(activity);
            msgTv.setText(entry.message);
            msgTv.setTextColor(barFg);
            msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            msgTv.setMaxLines(2);
            bar.addView(msgTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView undoBtn = new TextView(activity);
            undoBtn.setText("Отменить");
            undoBtn.setTextColor(barAction);
            undoBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            undoBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            undoBtn.setGravity(Gravity.CENTER);
            undoBtn.setMinimumHeight(dp(activity, 40));
            undoBtn.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
            undoBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    removeBarFromFrame(hostFrame);
                    undo(activity);
                }
            });
            bar.addView(undoBtn);

            TextView closeBtn = new TextView(activity);
            closeBtn.setText("×");
            closeBtn.setTextColor(DriggyUiTheme.applyAlpha(barFg, 0.7f));
            closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            closeBtn.setGravity(Gravity.CENTER);
            closeBtn.setMinimumWidth(dp(activity, 36));
            closeBtn.setMinimumHeight(dp(activity, 40));
            closeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    clear();
                }
            });
            bar.addView(closeBtn);

            DriggyFontManager.FontPair fp = DriggyFontManager.resolveFontPair(activity);
            DriggyFontManager.applyToViewTree(bar, fp);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM;
            int margin = dp(activity, 16);
            int bottomInset = dp(activity, 20) + DriggyMd3.resolveBottomOverlayInset(activity, hostFrame);
            lp.setMargins(margin, 0, margin, bottomInset);
            hostFrame.addView(bar, lp);

            MAIN_HANDLER.postDelayed(new Runnable() {
                @Override
                public void run() {
                    synchronized (DriggyUndoManager.class) {
                        if (pending != null && pending.id == entry.id) {
                            if (nowMs() >= entry.expiresAtMs) {
                                pending = null;
                                removeBarFromFrame(hostFrame);
                            } else {
                                long left = Math.max(100L, entry.expiresAtMs - nowMs());
                                MAIN_HANDLER.postDelayed(this, left);
                            }
                        } else if (pending == null) {
                            removeBarFromFrame(hostFrame);
                        }
                    }
                }
            }, leftMs);
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось показать панель отмены", t);
        }
    }

    private static void detachFromMounted() {
        final Activity prev = mountedActivityRef.get();
        mountedActivityRef.clear();
        if (prev == null) return;
        Runnable task = new Runnable() {
            @Override
            public void run() {
                removeBarFromActivity(prev);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            MAIN_HANDLER.post(task);
        }
    }

    private static void removeBarFromActivity(Activity activity) {
        if (activity == null) return;
        try {
            View content = activity.findViewById(android.R.id.content);
            if (content instanceof FrameLayout) {
                removeBarFromFrame((FrameLayout) content);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void removeBarFromFrame(FrameLayout hostFrame) {
        if (hostFrame == null) return;
        for (int i = hostFrame.getChildCount() - 1; i >= 0; i--) {
            View c = hostFrame.getChildAt(i);
            if (UNDO_BAR_TAG.equals(c.getTag())) {
                hostFrame.removeViewAt(i);
            }
        }
    }

    private static int dp(Context ctx, int value) {
        return DriggyUiTheme.dp(ctx, value);
    }
}
