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
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONObject;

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

    public static final class AdminOwnerEntry {
        public final String uid;
        public final List<String> badgeIds;
        public final String lastGrantedAt;

        AdminOwnerEntry(String uid, List<String> badgeIds, String lastGrantedAt) {
            this.uid = uid;
            this.badgeIds = badgeIds;
            this.lastGrantedAt = lastGrantedAt;
        }
    }

    public interface AdminUserCallback {
        void onResult(boolean ok, int httpCode, List<String> badgeIds, List<BadgeHook.BadgeDef> catalog, String message);
    }

    public interface AdminOwnersCallback {
        void onResult(boolean ok, int httpCode, List<AdminOwnerEntry> owners, String message);
    }

    public interface AdminMutateCallback {
        void onResult(boolean ok, int httpCode, String action, String message);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService ADMIN_EXECUTOR = Executors.newSingleThreadExecutor();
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
                SyncOutcome res = null;
                try {
                    res = performSnapshotSyncBlocking(appCtx, baseUrl, !force);
                } finally {
                    IN_FLIGHT.set(false);
                }
                if (listener != null && res != null) {
                    listener.onCompleted(res.ok, res.updated, res.message);
                }
            }
        });
    }

    private static final class SyncOutcome {
        final boolean ok;
        final boolean updated;
        final String message;

        SyncOutcome(boolean ok, boolean updated, String message) {
            this.ok = ok;
            this.updated = updated;
            this.message = message;
        }
    }

    private static SyncOutcome performSnapshotSyncBlocking(Context appCtx, String baseUrl, boolean useEtag) {
        boolean ok = false;
        boolean updated = false;
        String msg = "Не удалось обновить — используются локальные значки";
        HttpURLConnection conn = null;
        try {
            SharedPreferences prefs = DriggyConfig.prefs();
            long attemptAt = System.currentTimeMillis();
            if (prefs != null) {
                prefs.edit().putLong(KEY_LAST_ATTEMPT_MS, attemptAt).apply();
            }

            String etag = (useEtag && prefs != null) ? prefs.getString(KEY_ETAG, "") : "";
            String endpoint = baseUrl + "/v1/badges/snapshot";
            conn = openDirectConnection(appCtx, endpoint);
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
                        } else {
                            ed.remove(KEY_ETAG);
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
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось синхронизировать кэш значков", t);
            msg = "Сервер временно недоступен — используются локальные значки";
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
        return new SyncOutcome(ok, updated, msg);
    }

    public static void fetchAdminUserBadgesAsync(
            final Context context,
            final String uid,
            final String adminSecret,
            final AdminUserCallback callback
    ) {
        if (context == null || callback == null) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String baseUrl = DriggyConfig.badgeApiUrl();
        final String cleanUid = uid == null ? "" : uid.trim();
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "Сначала укажите ключ администратора");
            return;
        }
        if (!cleanUid.matches("^\\d{4,32}$")) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "UID должен содержать от 4 до 32 цифр");
            return;
        }
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "Не задан HTTPS-адрес API значков");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    String endpoint = baseUrl + "/v1/admin/badges/user?uid="
                            + URLEncoder.encode(cleanUid, "UTF-8");
                    conn = openDirectConnection(appCtx, endpoint);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(7000);
                    conn.setReadTimeout(10000);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Authorization", "Bearer " + secret);

                    int code = conn.getResponseCode();
                    String body = readStream(code >= 200 && code < 400
                            ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300 && body != null) {
                        JSONObject root = new JSONObject(body);
                        List<String> ids = readStringArray(root.optJSONArray("badges"));
                        List<BadgeHook.BadgeDef> catalog = parseCatalogArray(root.optJSONArray("catalog"));
                        callback.onResult(true, code, ids, catalog, "Загружено значков: " + ids.size());
                    } else {
                        callback.onResult(false, code, Collections.<String>emptyList(),
                                Collections.<BadgeHook.BadgeDef>emptyList(),
                                extractAdminError(code, body));
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка запроса admin user badges", t);
                    callback.onResult(false, 0, Collections.<String>emptyList(),
                            Collections.<BadgeHook.BadgeDef>emptyList(),
                            "Ошибка сети при запросе к серверу");
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
    }

    public static void fetchAdminOwnersAsync(
            final Context context,
            final String adminSecret,
            final AdminOwnersCallback callback
    ) {
        if (context == null || callback == null) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String baseUrl = DriggyConfig.badgeApiUrl();
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, Collections.<AdminOwnerEntry>emptyList(), "Сначала укажите ключ администратора");
            return;
        }
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            callback.onResult(false, 0, Collections.<AdminOwnerEntry>emptyList(), "Не задан HTTPS-адрес API значков");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    String endpoint = baseUrl + "/v1/admin/badges/owners";
                    conn = openDirectConnection(appCtx, endpoint);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(7000);
                    conn.setReadTimeout(10000);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Authorization", "Bearer " + secret);

                    int code = conn.getResponseCode();
                    String body = readStream(code >= 200 && code < 400
                            ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300 && body != null) {
                        JSONObject root = new JSONObject(body);
                        JSONArray arr = root.optJSONArray("owners");
                        List<AdminOwnerEntry> owners = new ArrayList<AdminOwnerEntry>();
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject row = arr.optJSONObject(i);
                                if (row == null) continue;
                                String ownerUid = row.optString("uid", "").trim();
                                if (ownerUid.isEmpty()) continue;
                                List<String> badgeIds = readStringArray(row.optJSONArray("badges"));
                                String grantedAt = row.optString("last_granted_at", "").trim();
                                owners.add(new AdminOwnerEntry(ownerUid, badgeIds, grantedAt));
                            }
                        }
                        callback.onResult(true, code, owners, "Пользователей со значками: " + owners.size());
                    } else {
                        callback.onResult(false, code, Collections.<AdminOwnerEntry>emptyList(),
                                extractAdminError(code, body));
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка запроса admin owners", t);
                    callback.onResult(false, 0, Collections.<AdminOwnerEntry>emptyList(),
                            "Ошибка сети при загрузке владельцев");
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
    }

    public static void mutateAdminBadgeAsync(
            final Context context,
            final String uid,
            final String badgeId,
            final boolean grant,
            final String adminSecret,
            final AdminMutateCallback callback
    ) {
        if (context == null || callback == null) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String baseUrl = DriggyConfig.badgeApiUrl();
        final String cleanUid = uid == null ? "" : uid.trim();
        final String cleanBadgeId = badgeId == null ? "" : badgeId.trim();
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, "", "Сначала укажите ключ администратора");
            return;
        }
        if (!cleanUid.matches("^\\d{4,32}$")) {
            callback.onResult(false, 0, "", "UID должен содержать от 4 до 32 цифр");
            return;
        }
        if (cleanBadgeId.isEmpty()) {
            callback.onResult(false, 0, "", "Не выбран идентификатор значка");
            return;
        }
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            callback.onResult(false, 0, "", "Не задан HTTPS-адрес API значков");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    String endpoint = baseUrl + (grant ? "/v1/admin/badges/grant" : "/v1/admin/badges/revoke");
                    conn = openDirectConnection(appCtx, endpoint);
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(7000);
                    conn.setReadTimeout(10000);
                    conn.setUseCaches(false);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setRequestProperty("Authorization", "Bearer " + secret);

                    JSONObject payload = new JSONObject();
                    payload.put("uid", cleanUid);
                    payload.put("badge_id", cleanBadgeId);
                    byte[] rawBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(rawBytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(rawBytes);
                        os.flush();
                    }

                    int code = conn.getResponseCode();
                    String body = readStream(code >= 200 && code < 400
                            ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300) {
                        String action = grant ? "granted" : "revoked";
                        if (body != null && body.trim().startsWith("{")) {
                            JSONObject root = new JSONObject(body);
                            action = root.optString("action", action);
                        }
                        // Сразу обновляем локальный снимок из БД без ожидания интервала кэша.
                        performSnapshotSyncBlocking(appCtx, baseUrl, false);
                        String msg = grant
                                ? ("Значок «" + cleanBadgeId + "» выдан UID " + cleanUid)
                                : ("Значок «" + cleanBadgeId + "» снят с UID " + cleanUid);
                        callback.onResult(true, code, action, msg);
                    } else {
                        callback.onResult(false, code, "", extractAdminError(code, body));
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка изменения значка администратором", t);
                    callback.onResult(false, 0, "", "Ошибка сети при изменении значка");
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
    }

    private static List<String> readStringArray(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<String> out = new ArrayList<String>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String item = arr.optString(i, "").trim();
            if (!item.isEmpty() && !out.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<BadgeHook.BadgeDef> parseCatalogArray(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<BadgeHook.BadgeDef> out = new ArrayList<BadgeHook.BadgeDef>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "").trim();
            if (id.isEmpty()) continue;
            String icon = obj.optString("icon", id).trim();
            String name = obj.optString("name", id).trim();
            String desc = obj.optString("description", "").trim();
            out.add(new BadgeHook.BadgeDef(
                    i,
                    id,
                    icon,
                    BadgeHook.defaultColorForIcon(icon),
                    name.isEmpty() ? id : name,
                    desc,
                    "Закрыть"
            ));
        }
        return out;
    }

    private static String extractAdminError(int code, String body) {
        if (body != null && body.trim().startsWith("{")) {
            try {
                String msg = new JSONObject(body).optString("error", "").trim();
                if (!msg.isEmpty()) return msg + " (HTTP " + code + ")";
            } catch (Throwable ignored) {
            }
        }
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
            return "Неверный ключ администратора или доступ запрещён (HTTP " + code + ")";
        }
        if (code == HttpURLConnection.HTTP_NOT_FOUND) {
            return "Эндпоинт или значок не найден (HTTP 404)";
        }
        return "Сервер ответил кодом HTTP " + code;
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
