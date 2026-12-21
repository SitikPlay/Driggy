/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Локальное хранилище настроек, выбранных чатов, стикера, расписания, суточных ограничений
 * и журнала работы автопродления огоньков. Все данные хранятся исключительно на устройстве.
 */
final class StreakStore {

    private static final String PREFS_NAME = "driggy_streaks_v1";
    private static final String KEY_CONSENT_GIVEN = "consent_given";
    private static final String KEY_ENABLED = "auto_enabled";
    private static final String KEY_HOUR = "schedule_hour";
    private static final String KEY_MINUTE = "schedule_minute";
    private static final String KEY_JITTER_DATE = "jitter_date";
    private static final String KEY_JITTER_MINUTES = "jitter_minutes";
    private static final String KEY_OTHER_DATE = "jitter_other_date";
    private static final String KEY_OTHER_MINUTES = "jitter_other_minutes";
    private static final String KEY_GLOBAL_STICKER = "global_sticker_json";
    private static final String KEY_PER_CHAT_STICKERS = "per_chat_stickers_json";
    private static final String KEY_CHAT_TOGGLES = "chat_toggles_json";
    private static final String KEY_SENT_TODAY = "sent_today_json";
    private static final String KEY_WARNED_EXPIRY = "warned_expiry_json";
    private static final String KEY_UNAVAILABLE_KEYS = "unavailable_sticker_keys";
    private static final String KEY_LOGS = "logs_json";

    private static final int MAX_LOG_ENTRIES = 150;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Object LOCK = new Object();

    static final class SavedSticker {
        final String kind; // "item" или "set"
        final long stickerId;
        final long setId;
        final int stickerType;
        final String title;
        final String uri;
        final String url;
        final int width;
        final int height;
        final String imageType;

        SavedSticker(
                String kind,
                long stickerId,
                long setId,
                int stickerType,
                String title,
                String uri,
                String url,
                int width,
                int height,
                String imageType
        ) {
            this.kind = "set".equals(kind) ? "set" : "item";
            this.stickerId = stickerId;
            this.setId = setId;
            this.stickerType = stickerType;
            this.title = title != null ? title : "";
            this.uri = uri != null ? uri : "";
            this.url = url != null ? url : "";
            this.width = width;
            this.height = height;
            this.imageType = imageType != null ? imageType : "";
        }

        String stableKey() {
            return kind + ":" + setId + ":" + stickerId;
        }

        String displayTitle() {
            if (!title.trim().isEmpty()) return title.trim();
            return "set".equals(kind) ? ("Стикер #" + stickerId) : ("Избранный стикер #" + stickerId);
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("kind", kind);
                o.put("stickerId", stickerId);
                o.put("setId", setId);
                o.put("stickerType", stickerType);
                o.put("title", title);
                o.put("uri", uri);
                o.put("url", url);
                o.put("width", width);
                o.put("height", height);
                o.put("imageType", imageType);
            } catch (Throwable ignored) {
            }
            return o;
        }

        static SavedSticker fromJson(JSONObject o) {
            if (o == null) return null;
            long sid = o.optLong("stickerId", 0L);
            if (sid <= 0L) return null;
            return new SavedSticker(
                    o.optString("kind", "item"),
                    sid,
                    o.optLong("setId", 0L),
                    o.optInt("stickerType", 1),
                    o.optString("title", ""),
                    o.optString("uri", ""),
                    o.optString("url", ""),
                    o.optInt("width", 0),
                    o.optInt("height", 0),
                    o.optString("imageType", "")
            );
        }
    }

    static final class LogEntry {
        final long timestampMs;
        final String level; // "OK", "SKIP", "ERR", "WARN", "INFO"
        final String convId;
        final String targetName;
        final String message;

        LogEntry(long timestampMs, String level, String convId, String targetName, String message) {
            this.timestampMs = timestampMs;
            this.level = level != null ? level : "INFO";
            this.convId = convId != null ? convId : "";
            this.targetName = targetName != null ? targetName : "";
            this.message = message != null ? message : "";
        }
    }

    private StreakStore() {}

    private static SharedPreferences prefs(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : AppContext.get();
        if (c == null) return null;
        return c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String scopeUid(String uid) {
        String clean = uid != null ? uid.trim() : "";
        if (!clean.isEmpty()) return clean;
        String cur = DriggyConfig.lastSelfUid();
        return (cur != null && !cur.isEmpty()) ? cur : "default";
    }

    static boolean isConsentGiven(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean(KEY_CONSENT_GIVEN, false);
    }

    static void setConsentGiven(Context ctx, boolean given) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_CONSENT_GIVEN, given).apply();
    }

    static boolean isAutoEnabled(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean(KEY_CONSENT_GIVEN, false) && sp.getBoolean(KEY_ENABLED, false);
    }

    static void setAutoEnabled(Context ctx, boolean enabled) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        SharedPreferences.Editor ed = sp.edit().putBoolean(KEY_ENABLED, enabled);
        if (enabled) {
            ed.putBoolean(KEY_CONSENT_GIVEN, true);
        }
        ed.apply();
    }

    static void disableAll(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_ENABLED, false).apply();
        addLog(ctx, "INFO", "", "Система", "Автопродление огоньков полностью выключено пользователем.");
    }

    static int getScheduleHour(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        int h = sp != null ? sp.getInt(KEY_HOUR, 20) : 20;
        return Math.max(0, Math.min(23, h));
    }

    static int getScheduleMinute(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        int m = sp != null ? sp.getInt(KEY_MINUTE, 0) : 0;
        return Math.max(0, Math.min(59, m));
    }

    static void setScheduleTime(Context ctx, int hour, int minute) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        int h = Math.max(0, Math.min(23, hour));
        int m = Math.max(0, Math.min(59, minute));
        sp.edit().putInt(KEY_HOUR, h).putInt(KEY_MINUTE, m).apply();
    }

    /**
     * Возвращает случайное смещение вперёд 0–12 минут, стабильное на текущие календарные сутки.
     */
    static int getTodayJitterMinutes(Context ctx) {
        return jitterForDay(prefs(ctx), Calendar.getInstance(), getScheduleHour(ctx), getScheduleMinute(ctx));
    }

    // Сохраняем обе даты, чтобы планирование завтра не меняло проверку за сегодня.
    private static int jitterForDay(SharedPreferences sp, Calendar day, int hour, int minute) {
        if (sp == null) return 0;
        String date = dateKeyFromCal(day);
        synchronized (LOCK) {
            String recent = sp.getString(KEY_JITTER_DATE, "");
            int value;
            if (date.equals(recent)) {
                value = sp.getInt(KEY_JITTER_MINUTES, 0);
            } else if (date.equals(sp.getString(KEY_OTHER_DATE, ""))) {
                value = sp.getInt(KEY_OTHER_MINUTES, 0);
            } else {
                value = RNG.nextInt(13);
                sp.edit()
                        .putString(KEY_OTHER_DATE, recent)
                        .putInt(KEY_OTHER_MINUTES, sp.getInt(KEY_JITTER_MINUTES, 0))
                        .putString(KEY_JITTER_DATE, date)
                        .putInt(KEY_JITTER_MINUTES, value)
                        .apply();
            }
            int remaining = (23 - hour) * 60 + 59 - minute;
            return Math.max(0, Math.min(remaining, Math.min(12, value)));
        }
    }

    static long scheduledTriggerMs(SharedPreferences sp, long nowMs, int hour, int minute, boolean next) {
        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(nowMs);
        day.set(Calendar.HOUR_OF_DAY, hour);
        day.set(Calendar.MINUTE, minute);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        long trigger = day.getTimeInMillis() + jitterForDay(sp, day, hour, minute) * 60_000L;
        if (!next || trigger > nowMs) return trigger;
        day.add(Calendar.DAY_OF_YEAR, 1);
        return day.getTimeInMillis() + jitterForDay(sp, day, hour, minute) * 60_000L;
    }

    static long computeNextScheduledTriggerMs(Context ctx, long nowMs) {
        return scheduledTriggerMs(prefs(ctx), nowMs, getScheduleHour(ctx), getScheduleMinute(ctx), true);
    }

    static long todayScheduledTriggerMs(Context ctx, long nowMs) {
        return scheduledTriggerMs(prefs(ctx), nowMs, getScheduleHour(ctx), getScheduleMinute(ctx), false);
    }

    static boolean isChatEnabled(Context ctx, String uid, String convId, boolean isGroupChat) {
        if (convId == null || convId.trim().isEmpty()) return false;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            String key = scopeUid(uid) + "|" + convId;
            if (sp != null) {
                JSONObject map = readObject(sp.getString(KEY_CHAT_TOGGLES, "{}"));
                if (map.has(key)) {
                    return map.optBoolean(key, !isGroupChat);
                }
            }
            // Личные 1-на-1 по умолчанию включены и автоподключаются, группы — выключены по умолчанию.
            return !isGroupChat;
        }
    }

    static void setChatEnabled(Context ctx, String uid, String convId, boolean enabled) {
        if (convId == null || convId.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_CHAT_TOGGLES, "{}"));
            try {
                map.put(scopeUid(uid) + "|" + convId, enabled);
            } catch (Throwable ignored) {
            }
            sp.edit().putString(KEY_CHAT_TOGGLES, map.toString()).apply();
        }
    }

    static void setAllChatsEnabled(Context ctx, String uid, List<StreakInspector.StreakChatInfo> chats, boolean enabled) {
        if (chats == null) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_CHAT_TOGGLES, "{}"));
            String suid = scopeUid(uid);
            for (StreakInspector.StreakChatInfo info : chats) {
                if (info == null || info.convId == null || info.convId.isEmpty()) continue;
                try {
                    map.put(suid + "|" + info.convId, enabled);
                } catch (Throwable ignored) {
                }
            }
            sp.edit().putString(KEY_CHAT_TOGGLES, map.toString()).apply();
        }
    }

    static SavedSticker getGlobalSticker(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return null;
        String raw = sp.getString(KEY_GLOBAL_STICKER, "");
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return SavedSticker.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void setGlobalSticker(Context ctx, SavedSticker sticker) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        if (sticker == null) {
            sp.edit().remove(KEY_GLOBAL_STICKER).apply();
        } else {
            sp.edit().putString(KEY_GLOBAL_STICKER, sticker.toJson().toString()).apply();
            clearStickerUnavailable(ctx, sticker.stableKey());
        }
    }

    static SavedSticker getPerChatSticker(Context ctx, String uid, String convId) {
        if (convId == null || convId.trim().isEmpty()) return null;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return null;
        JSONObject map = readObject(sp.getString(KEY_PER_CHAT_STICKERS, "{}"));
        JSONObject item = map.optJSONObject(scopeUid(uid) + "|" + convId);
        return SavedSticker.fromJson(item);
    }

    static void setPerChatSticker(Context ctx, String uid, String convId, SavedSticker sticker) {
        if (convId == null || convId.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_PER_CHAT_STICKERS, "{}"));
            String k = scopeUid(uid) + "|" + convId;
            if (sticker == null) {
                map.remove(k);
            } else {
                try {
                    map.put(k, sticker.toJson());
                } catch (Throwable ignored) {
                }
                clearStickerUnavailable(ctx, sticker.stableKey());
            }
            sp.edit().putString(KEY_PER_CHAT_STICKERS, map.toString()).apply();
        }
    }

    static SavedSticker resolveEffectiveSticker(Context ctx, String uid, String convId) {
        SavedSticker override = getPerChatSticker(ctx, uid, convId);
        return override != null ? override : getGlobalSticker(ctx);
    }

    static void markStickerUnavailable(Context ctx, String stableKey) {
        if (stableKey == null || stableKey.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_UNAVAILABLE_KEYS, "{}"));
            try {
                map.put(stableKey.trim(), System.currentTimeMillis());
            } catch (Throwable ignored) {
            }
            sp.edit().putString(KEY_UNAVAILABLE_KEYS, map.toString()).apply();
        }
    }

    static void clearStickerUnavailable(Context ctx, String stableKey) {
        if (stableKey == null || stableKey.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_UNAVAILABLE_KEYS, "{}"));
            if (map.has(stableKey.trim())) {
                map.remove(stableKey.trim());
                sp.edit().putString(KEY_UNAVAILABLE_KEYS, map.toString()).apply();
            }
        }
    }

    static boolean isStickerMarkedUnavailable(Context ctx, SavedSticker sticker) {
        if (sticker == null) return false;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return false;
        JSONObject map = readObject(sp.getString(KEY_UNAVAILABLE_KEYS, "{}"));
        return map.has(sticker.stableKey());
    }

    static boolean hasSentToday(Context ctx, String uid, String convId, String tzId) {
        if (convId == null || convId.trim().isEmpty()) return false;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return false;
        String dateKey = todayDateKey(tzId);
        String k = scopeUid(uid) + "|" + convId + "|" + dateKey;
        JSONObject map = readObject(sp.getString(KEY_SENT_TODAY, "{}"));
        return map.optLong(k, 0L) > 0L;
    }

    static void markSentToday(Context ctx, String uid, String convId, String tzId) {
        if (convId == null || convId.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_SENT_TODAY, "{}"));
            String dateKey = todayDateKey(tzId);
            String k = scopeUid(uid) + "|" + convId + "|" + dateKey;
            long now = System.currentTimeMillis();
            try {
                map.put(k, now);
            } catch (Throwable ignored) {
            }
            pruneOldTimestamps(map, now - 8L * 86400_000L);
            sp.edit().putString(KEY_SENT_TODAY, map.toString()).apply();
        }
    }

    static boolean shouldNotifyExpiring(Context ctx, String uid, String convId, long endAtSec) {
        if (convId == null || convId.trim().isEmpty()) return false;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return true;
        String k = scopeUid(uid) + "|" + convId + "|" + endAtSec;
        JSONObject map = readObject(sp.getString(KEY_WARNED_EXPIRY, "{}"));
        long prev = map.optLong(k, 0L);
        return prev <= 0L || (System.currentTimeMillis() - prev) > 6L * 3600_000L;
    }

    static void markExpiringNotified(Context ctx, String uid, String convId, long endAtSec) {
        if (convId == null || convId.trim().isEmpty()) return;
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject map = readObject(sp.getString(KEY_WARNED_EXPIRY, "{}"));
            long now = System.currentTimeMillis();
            String k = scopeUid(uid) + "|" + convId + "|" + endAtSec;
            try {
                map.put(k, now);
            } catch (Throwable ignored) {
            }
            pruneOldTimestamps(map, now - 8L * 86400_000L);
            sp.edit().putString(KEY_WARNED_EXPIRY, map.toString()).apply();
        }
    }

    static void addLog(Context ctx, String level, String convId, String targetName, String message) {
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONArray arr = readArray(sp.getString(KEY_LOGS, "[]"));
            JSONArray next = new JSONArray();
            try {
                JSONObject item = new JSONObject();
                item.put("ts", System.currentTimeMillis());
                item.put("lvl", level != null ? level : "INFO");
                item.put("cid", convId != null ? convId : "");
                item.put("name", targetName != null ? targetName : "");
                item.put("msg", message != null ? message : "");
                next.put(item);
            } catch (Throwable ignored) {
            }
            int cap = Math.min(arr.length(), MAX_LOG_ENTRIES - 1);
            for (int i = 0; i < cap; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj != null) next.put(obj);
            }
            sp.edit().putString(KEY_LOGS, next.toString()).apply();
        }
    }

    static List<LogEntry> getLogs(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return Collections.emptyList();
        JSONArray arr = readArray(sp.getString(KEY_LOGS, "[]"));
        List<LogEntry> out = new ArrayList<LogEntry>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new LogEntry(
                    o.optLong("ts", 0L),
                    o.optString("lvl", "INFO"),
                    o.optString("cid", ""),
                    o.optString("name", ""),
                    o.optString("msg", "")
            ));
        }
        return out;
    }

    static void clearLogs(Context ctx) {
        synchronized (LOCK) {
            SharedPreferences sp = prefs(ctx);
            if (sp != null) sp.edit().putString(KEY_LOGS, "[]").apply();
        }
    }

    static String todayDateKey(String tzId) {
        TimeZone tz = TimeZone.getDefault();
        if (tzId != null && !tzId.trim().isEmpty()) {
            try {
                TimeZone candidate = TimeZone.getTimeZone(tzId.trim());
                if (candidate != null) tz = candidate;
            } catch (Throwable ignored) {
            }
        }
        Calendar cal = Calendar.getInstance(tz);
        return dateKeyFromCal(cal);
    }

    private static String dateKeyFromCal(Calendar cal) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(cal.getTimeZone());
        return fmt.format(new Date(cal.getTimeInMillis()));
    }

    private static void pruneOldTimestamps(JSONObject obj, long cutoffMs) {
        List<String> drop = new ArrayList<String>();
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (obj.optLong(k, 0L) < cutoffMs) {
                drop.add(k);
            }
        }
        for (String k : drop) {
            obj.remove(k);
        }
    }

    private static JSONObject readObject(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static JSONArray readArray(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }
}
