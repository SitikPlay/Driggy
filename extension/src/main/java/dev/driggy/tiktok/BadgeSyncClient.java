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
import android.net.ConnectivityManager;
import android.net.Network;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Асинхронная синхронизация read-only снимка значков с ETag и оффлайн-кэшем.
 *
 * Приватность:
 * - клиент никогда не отправляет UID просматриваемых пользователей или своего аккаунта на сервер;
 * - запрашивает только публичный read-only снимок (badges + SHA-256 хеши владельцев) не чаще
 *   раза в {@link DriggyConfig#badgeSyncMinutes()} минут с заголовком {@code If-None-Match};
 * - при недоступности API или отсутствии URL безопасно работает по локальному кэшу.
 */
public final class BadgeSyncClient {

    private static final String TAG = "DriggyBadges";
    private static final String CACHE_FILE = "driggy_badges_snapshot.json";
    private static final String KEY_ETAG = "badge_snapshot_etag";
    private static final String KEY_LAST_ATTEMPT_MS = "badge_snapshot_last_attempt_ms";
    private static final String KEY_LAST_SUCCESS_MS = "badge_snapshot_last_success_ms";

    public interface SyncListener {
        void onCompleted(boolean ok, boolean updated, String statusMessage);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);

    private BadgeSyncClient() {}

    public static void syncIfDueAsync(final Context context, final boolean force, final SyncListener listener) {
        if (context == null) {
            if (listener != null) listener.onCompleted(false, false, "Контекст недоступен");
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String baseUrl = DriggyConfig.badgeApiUrl();
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            if (listener != null) {
                listener.onCompleted(false, false, "Сервер значков временно недоступен — используются локальные значки");
            }
            return;
        }

        SharedPreferences sp = DriggyConfig.prefs();
        long now = System.currentTimeMillis();
        long intervalMs = DriggyConfig.badgeSyncMinutes() * 60_000L;
        if (!force && sp != null) {
            long lastAttempt = sp.getLong(KEY_LAST_ATTEMPT_MS, 0L);
            if (lastAttempt > 0L && (now - lastAttempt) < intervalMs) {
                if (listener != null) listener.onCompleted(true, false, "Кэш актуален");
                return;
            }
        }

        if (!IN_FLIGHT.compareAndSet(false, true)) {
            if (listener != null) listener.onCompleted(false, false, "Синхронизация уже выполняется");
            return;
        }

        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                boolean updated = false;
                String msg = "Не удалось обновить — используются локальные значки";
                try {
                    SharedPreferences prefs = DriggyConfig.prefs();
                    long attemptAt = System.currentTimeMillis();
                    if (prefs != null) {
                        prefs.edit().putLong(KEY_LAST_ATTEMPT_MS, attemptAt).apply();
                    }

                    String etag = prefs != null ? prefs.getString(KEY_ETAG, "") : "";
                    String endpoint = baseUrl + "/v1/badges/snapshot";
                    HttpURLConnection conn = openDirectConnection(appCtx, endpoint);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(8000);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept", "application/json");
                    if (etag != null && !etag.isEmpty() && readCachedSnapshot(appCtx) != null) {
                        conn.setRequestProperty("If-None-Match", etag);
                    }

                    int code = conn.getResponseCode();
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                        ok = true;
                        msg = "Список значков актуален";
                        if (prefs != null) {
                            prefs.edit().putLong(KEY_LAST_SUCCESS_MS, attemptAt).apply();
                        }
                    } else if (code >= 200 && code < 300) {
                        String body = readStream(conn.getInputStream());
                        String newEtag = conn.getHeaderField("ETag");
                        if (body != null && body.trim().startsWith("{") && BadgeHook.isValidSnapshotJson(body)) {
                            writeCachedSnapshot(appCtx, body);
                            if (prefs != null) {
                                SharedPreferences.Editor ed = prefs.edit().putLong(KEY_LAST_SUCCESS_MS, attemptAt);
                                if (newEtag != null && !newEtag.trim().isEmpty()) {
                                    ed.putString(KEY_ETAG, newEtag.trim());
                                }
                                ed.apply();
                            }
                            BadgeHook.reload(appCtx);
                            ok = true;
                            updated = true;
                            msg = "Значки обновлены";
                        } else {
                            msg = "Некорректный ответ сервера — сохранены прежние значки";
                        }
                    } else if (code == HttpURLConnection.HTTP_FORBIDDEN) {
                        msg = "Сервер значков временно недоступен (403 — ограничение сети или VPN); используются локальные значки";
                    } else {
                        msg = "Сервер значков ответил кодом " + code + " — используются локальные значки";
                    }
                    conn.disconnect();
                } catch (Throwable t) {
                    Log.w(TAG, "Не удалось синхронизировать кэш значков", t);
                    msg = "Сервер временно недоступен — используются локальные значки";
                } finally {
                    IN_FLIGHT.set(false);
                }

                if (listener != null) {
                    listener.onCompleted(ok, updated, msg);
                }
            }
        });
    }

    static String readCachedSnapshot(Context context) {
        if (context == null) return null;
        File target = new File(context.getFilesDir(), CACHE_FILE);
        if (!target.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(target)) {
            return readStream(fis);
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка чтения кэша значков", t);
            return null;
        }
    }

    static long cacheLastModifiedMs(Context context) {
        if (context == null) return 0L;
        File target = new File(context.getFilesDir(), CACHE_FILE);
        return target.isFile() ? target.lastModified() : 0L;
    }

    static void clearStaleCache(Context context) {
        if (context != null) {
            File target = new File(context.getFilesDir(), CACHE_FILE);
            if (target.exists() && !target.delete()) {
                Log.w(TAG, "Не удалось удалить устаревший кэш значков");
            }
        }
        resetSyncState();
    }

    static void resetSyncState() {
        SharedPreferences sp = DriggyConfig.prefs();
        if (sp != null) {
            sp.edit()
                    .remove(KEY_ETAG)
                    .remove(KEY_LAST_ATTEMPT_MS)
                    .remove(KEY_LAST_SUCCESS_MS)
                    .apply();
        }
    }

    static long lastSyncTimestampMs() {
        SharedPreferences sp = DriggyConfig.prefs();
        return sp == null ? 0L : sp.getLong(KEY_LAST_SUCCESS_MS, 0L);
    }

    static String currentEtag() {
        SharedPreferences sp = DriggyConfig.prefs();
        return sp == null ? "" : sp.getString(KEY_ETAG, "");
    }

    private static void writeCachedSnapshot(Context context, String json) throws Exception {
        File dir = context.getFilesDir();
        if (dir == null) return;
        File tmp = new File(dir, CACHE_FILE + ".tmp");
        File target = new File(dir, CACHE_FILE);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        if (target.exists() && !target.delete()) {
            Log.w(TAG, "Не удалось заменить старый кэш значков");
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }

    /**
     * Открывает HTTPS-соединение напрямую через активную системную сеть Android (минуя возможные
     * прокси/обёртки внутри модифицируемого клиента) с fallback на стандартный URL.openConnection.
     */
    static HttpURLConnection openDirectConnection(Context context, String rawUrl) throws Exception {
        URL url = new URL(rawUrl);
        HttpURLConnection conn = null;
        if (context != null) {
            try {
                ConnectivityManager cm =
                        (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network activeNet = cm.getActiveNetwork();
                    if (activeNet != null) {
                        java.net.URLConnection rawConn = activeNet.openConnection(url);
                        if (rawConn instanceof HttpURLConnection) {
                            conn = (HttpURLConnection) rawConn;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Fallback на обычное открытие соединения ниже.
            }
        }
        if (conn == null) {
            conn = (HttpURLConnection) url.openConnection();
        }
        conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        );
        return conn;
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
