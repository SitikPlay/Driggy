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
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
    private static final String KEY_NEXT_DUE_MS = "badge_snapshot_next_due_ms";
    private static final String KEY_FAILURE_COUNT = "badge_snapshot_fail_count";
    private static final String KEY_LAST_ERROR = "badge_snapshot_last_error";

    public static final long RETRY_ON_ERROR_MS = 5L * 60_000L;
    public static final int ERROR_BANNER_THRESHOLD = 3;
    private static final long NETWORK_RECOVERY_DEBOUNCE_MS = 10_000L;

    static final class HttpResult {
        final int code;
        final String body;
        final String etag;
        final String baseUrl;

        HttpResult(int code, String body, String etag, String baseUrl) {
            this.code = code;
            this.body = body != null ? body : "";
            this.etag = etag != null ? etag : "";
            this.baseUrl = baseUrl != null ? baseUrl : "";
        }

        boolean is2xx() {
            return code >= 200 && code < 300;
        }
    }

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

    interface Transport {
        HttpResult execute(
                Context context,
                String method,
                String pathAndQuery,
                byte[] payloadBytes,
                String ifNoneMatch,
                String bearerAuth,
                int connectTimeoutMs,
                int readTimeoutMs,
                String badgeAccount
        ) throws Exception;
    }

    interface Clock {
        long nowMs();
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService ADMIN_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static final Set<String> EARLY_CLAIM_IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final Set<String> SELF_PREFS_IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final Set<String> SELF_PREFS_FETCHED_UIDS = Collections.synchronizedSet(new HashSet<String>());
    private static volatile boolean postUpdateResyncNeeded;
    private static volatile boolean appInForeground;
    private static volatile boolean networkLostSinceLastCheck;
    private static volatile boolean networkMonitorRegistered;
    private static final AtomicBoolean RECOVERY_IN_PROGRESS = new AtomicBoolean(false);
    private static volatile Transport customTransport;
    private static volatile Clock customClock;
    private static Handler retryHandler;
    private static final Runnable FOREGROUND_RETRY_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            Context appCtx = AppContext.get();
            if (appInForeground && appCtx != null) {
                syncIfDueAsync(appCtx, false, null);
            }
        }
    };

    private BadgeSyncClient() {}

    /**
     * До 1 января автоматически регистрирует значок «Ранний пользователь» на сервере для текущего UID
     * (идемпотентно; просматриваемые чужие профили сюда никогда не передаются).
     */
    public static void claimEarlyUserIfDueAsync(final Context context, final String uid, final SyncListener listener) {
        if (context == null || uid == null) return;
        if (!DriggyConfig.consentBadgeSelfSync()) {
            if (listener != null) listener.onCompleted(false, false, "Синхронизация вашего аккаунта выключена");
            return;
        }
        final String cleanUid = uid.trim();
        if (!cleanUid.matches("^\\d{4,32}$")) return;
        boolean eligible = DriggyConfig.ensureSelfEarlyUserEligible(cleanUid);
        if (!eligible || !DriggyConfig.isEarlyUserPromoActive()) {
            if (listener != null) listener.onCompleted(true, false, "Акция «Ранний пользователь» уже завершена");
            return;
        }
        if (DriggyConfig.isEarlyUserSyncedForUid(cleanUid)) {
            if (listener != null) listener.onCompleted(true, false, "Значок «Ранний пользователь» активен");
            return;
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            if (listener != null) listener.onCompleted(false, false, "Значок «Ранний пользователь» активирован локально");
            return;
        }
        if (!EARLY_CLAIM_IN_FLIGHT.add(cleanUid)) {
            return;
        }

        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                SyncOutcome res = null;
                try {
                    JSONObject body = new JSONObject();
                    body.put("uid", cleanUid);
                    HttpResult postRes = executeWithFailover(appCtx, "POST", "/v1/badges/early-user",
                            body.toString().getBytes(StandardCharsets.UTF_8), null, null, 7000, 10000, cleanUid);
                    if (postRes.is2xx() && !postRes.body.isEmpty() && DriggyConfig.canSyncBadgeAccount(cleanUid)) {
                        JSONObject json = new JSONObject(postRes.body);
                        boolean active = json.optBoolean("active", true);
                        boolean granted = json.optBoolean("granted", false);
                        if (granted || !active) {
                            DriggyConfig.markEarlyUserSyncedUid(cleanUid);
                        }
                        if (granted) {
                            SharedPreferences prefs = DriggyConfig.prefs();
                            if (prefs != null) prefs.edit().remove(KEY_ETAG).apply();
                            SyncOutcome synced = performSnapshotSyncBlocking(appCtx, false);
                            res = new SyncOutcome(true, synced.updated, "Выдан значок «Ранний пользователь»");
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Не удалось закрепить значок «Ранний пользователь» на сервере", t);
                } finally {
                    EARLY_CLAIM_IN_FLIGHT.remove(cleanUid);
                }
                BadgeHook.refreshTrackedViews();
                if (listener != null && res != null) {
                    listener.onCompleted(res.ok, res.updated, res.message);
                }
            }
        });
    }

    public static void pushBadgePrefsAsync(final Context context, final String uid) {
        if (context == null || !DriggyConfig.consentBadgeSelfSync()) return;
        final String candidate = (uid != null && !uid.trim().isEmpty())
                ? uid.trim()
                : DriggyConfig.lastSelfUid();
        if (!DriggyConfig.canSyncBadgeAccount(candidate)) return;
        if (DriggyConfig.apiBaseUrls().isEmpty()) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                if (saveBadgePrefsBlocking(appCtx, candidate)) {
                    SharedPreferences prefs = DriggyConfig.prefs();
                    if (prefs != null) prefs.edit().remove(KEY_ETAG).apply();
                    performSnapshotSyncBlocking(appCtx, false);
                }
            }
        });
    }

    public static void syncSelfBadgePrefsOnLoginAsync(
            final Context context,
            final String uid,
            final SyncListener listener
    ) {
        if (context == null || uid == null) return;
        if (!DriggyConfig.consentBadgeSelfSync()) {
            if (listener != null) listener.onCompleted(false, false, "Синхронизация вашего аккаунта выключена");
            return;
        }
        final String cleanUid = uid.trim();
        if (!cleanUid.matches("^\\d{4,32}$")) return;
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            if (listener != null) listener.onCompleted(false, false, "Сервер недоступен");
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (!DriggyConfig.canSyncBadgeAccount(cleanUid)) return;
        if (DriggyConfig.badgePrefsDirty()) {
            pushBadgePrefsAsync(appCtx, cleanUid);
            if (listener != null) listener.onCompleted(true, false, "Локальные настройки отправляются");
            return;
        }
        if (SELF_PREFS_FETCHED_UIDS.contains(cleanUid) && DriggyConfig.badgePrefsLocalTimestampMs() > 0L) {
            if (listener != null) listener.onCompleted(true, false, "Настройки актуальны");
            return;
        }
        if (!SELF_PREFS_IN_FLIGHT.add(cleanUid)) {
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                boolean updated = false;
                String msg = "Не удалось загрузить настройки значков";
                try {
                    String path = "/v1/badges/prefs?uid=" + URLEncoder.encode(cleanUid, "UTF-8");
                    HttpResult res = executeWithFailover(appCtx, "GET", path, null, null, null, 7000, 10000, cleanUid);
                    if (res.is2xx() && !res.body.isEmpty() && res.body.trim().startsWith("{")) {
                        JSONObject root = new JSONObject(res.body);
                        ok = root.optBoolean("ok", true);
                        boolean found = root.optBoolean("found", false);
                        SELF_PREFS_FETCHED_UIDS.add(cleanUid);
                        JSONObject prefsObj = root.optJSONObject("prefs");
                        if (found && prefsObj != null) {
                            boolean enabled = prefsObj.optBoolean("badges_enabled", true);
                            String primaryId = prefsObj.optString("primary_badge_id", "").trim();
                            Set<String> hidden = new HashSet<String>(readStringArray(prefsObj.optJSONArray("hidden_badge_ids")));
                            long updatedAtMs = prefsObj.optLong("updated_at_ms", 0L);
                            updated = DriggyConfig.applyServerBadgeDisplayPrefs(
                                    cleanUid, enabled, primaryId, hidden, updatedAtMs);
                        }
                        msg = updated ? "Настройки значков восстановлены с сервера" : "Настройки значков актуальны";
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Не удалось загрузить настройки значков с сервера", t);
                } finally {
                    SELF_PREFS_IN_FLIGHT.remove(cleanUid);
                }
                if (listener != null) {
                    listener.onCompleted(ok, updated, msg);
                }
            }
        });
    }

    public static void deleteMyServerDataAsync(
            final Context context,
            final String uid,
            final SyncListener listener
    ) {
        final String cleanUid = uid == null ? "" : uid.trim();
        final Context appCtx = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext()
                : AppContext.get();
        DriggyConfig.revokeAllPrivacyConsentsAndClearSelfData();
        SELF_PREFS_FETCHED_UIDS.clear();
        if (appCtx == null || !cleanUid.matches("^\\d{4,32}$") || DriggyConfig.apiBaseUrls().isEmpty()) {
            if (listener != null) {
                listener.onCompleted(true, true, "Локальные согласия и данные очищены");
            }
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "Локальные согласия отозваны, но сервер временно недоступен";
                try {
                    JSONObject body = new JSONObject();
                    body.put("uid", cleanUid);
                    HttpResult res = executePostWithFailover(
                            appCtx,
                            "/v1/badges/data/delete",
                            body.toString().getBytes(StandardCharsets.UTF_8),
                            null,
                            7000,
                            10000
                    );
                    if (res.is2xx()) {
                        ok = true;
                        SharedPreferences sp = DriggyConfig.prefs();
                        if (sp != null) sp.edit().remove(KEY_ETAG).apply();
                        performSnapshotSyncBlocking(appCtx, false);
                        msg = "Записи о вашем аккаунте удалены, все согласия отозваны";
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка удаления пользовательских данных на сервере", t);
                }
                BadgeHook.refreshTrackedViews();
                if (listener != null) {
                    listener.onCompleted(ok, true, msg);
                }
            }
        });
    }

    private static boolean saveBadgePrefsBlocking(Context appCtx, String uid) {
        if (appCtx == null || uid == null || !uid.trim().matches("^\\d{4,32}$")) return false;
        final String cleanUid = uid.trim();
        try {
            JSONObject payload = new JSONObject();
            final long revision;
            synchronized (DriggyConfig.class) {
                if (!DriggyConfig.canSyncBadgeAccount(cleanUid) || !DriggyConfig.badgePrefsDirty()) return false;
                revision = DriggyConfig.badgePrefsLocalTimestampMs();
                payload.put("uid", cleanUid);
                payload.put("badges_enabled", DriggyConfig.badgesEnabled());
                payload.put("primary_badge_id", DriggyConfig.primaryBadgeId());
                JSONArray hiddenArr = new JSONArray();
                for (String id : DriggyConfig.hiddenBadgeIds()) {
                    if (id != null && !id.trim().isEmpty()) hiddenArr.put(id.trim());
                }
                payload.put("hidden_badge_ids", hiddenArr);
            }
            HttpResult res = executeWithFailover(appCtx, "POST", "/v1/badges/prefs",
                    payload.toString().getBytes(StandardCharsets.UTF_8), null, null, 7000, 10000, cleanUid);
            if (res.is2xx() && !res.body.isEmpty() && res.body.trim().startsWith("{")) {
                JSONObject root = new JSONObject(res.body);
                JSONObject prefsObj = root.optJSONObject("prefs");
                long updatedAtMs = prefsObj != null ? prefsObj.optLong("updated_at_ms", 0L) : 0L;
                DriggyConfig.markBadgePrefsSynced(cleanUid, revision, updatedAtMs);
                SELF_PREFS_FETCHED_UIDS.add(cleanUid);
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось сохранить настройки значков на сервере", t);
        }
        return false;
    }

    public static void syncIfDueAsync(final Context context, final boolean force, final SyncListener listener) {
        if (context == null) {
            if (listener != null) listener.onCompleted(false, false, "Контекст недоступен");
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        ensureNetworkMonitor(appCtx);
        final List<String> endpoints = DriggyConfig.apiBaseUrls();
        if (endpoints.isEmpty()) {
            if (listener != null) {
                listener.onCompleted(false, false, "Нет связи с серверами Driggy. Значки временно недоступны");
            }
            return;
        }

        SharedPreferences sp = DriggyConfig.prefs();
        long now = currentTimeMs();
        long nextDueMs = readNextDueMs(sp);
        if (!force && sp != null && !shouldAttemptSync(false, IN_FLIGHT.get(), now, nextDueMs)) {
            if (listener != null) {
                listener.onCompleted(consecutiveFailureCount() == 0, false,
                        consecutiveFailureCount() >= ERROR_BANNER_THRESHOLD
                                ? buildProfileErrorMessage(appCtx)
                                : "Кэш актуален");
            }
            return;
        }

        if (!IN_FLIGHT.compareAndSet(false, true)) {
            if (listener != null) listener.onCompleted(false, false, "Синхронизация уже выполняется");
            return;
        }

        cancelScheduledForegroundRetry();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                SyncOutcome res = null;
                try {
                    res = performSnapshotSyncBlocking(appCtx, !force);
                } finally {
                    IN_FLIGHT.set(false);
                }
                if (res != null && appInForeground) {
                    scheduleForegroundRetry(Math.max(5_000L,
                            nextDueTimestampMs() - currentTimeMs()));
                }
                if (listener != null && res != null) {
                    listener.onCompleted(res.ok, res.updated, res.message);
                }
            }
        });
    }

    static SyncOutcome runSyncBlockingForTest(Context context, boolean force) {
        if (context == null) return new SyncOutcome(false, false, "Контекст недоступен");
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return new SyncOutcome(false, false, "Нет связи с серверами Driggy. Значки временно недоступны");
        }
        SharedPreferences sp = DriggyConfig.prefs();
        long now = currentTimeMs();
        if (!force && sp != null && !shouldAttemptSync(false, IN_FLIGHT.get(), now, readNextDueMs(sp))) {
            return new SyncOutcome(consecutiveFailureCount() == 0, false, "Ожидание повтора");
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            return new SyncOutcome(false, false, "Синхронизация уже выполняется");
        }
        try {
            return performSnapshotSyncBlocking(context, !force);
        } finally {
            IN_FLIGHT.set(false);
        }
    }

    static long currentTimeMs() {
        Clock c = customClock;
        return c != null ? c.nowMs() : System.currentTimeMillis();
    }

    static void setTestHooks(Transport transport, Clock clock) {
        customTransport = transport;
        customClock = clock;
    }

    static boolean isSyncInFlightForTest() {
        return IN_FLIGHT.get();
    }

    static void setAppInForeground(Context context, boolean foreground) {
        appInForeground = foreground;
        if (!foreground) {
            cancelScheduledForegroundRetry();
            return;
        }
        if (context != null) {
            Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            ensureNetworkMonitor(appCtx);
        }
        long nextDue = nextDueTimestampMs();
        if (nextDue > currentTimeMs()) {
            scheduleForegroundRetry(nextDue - currentTimeMs());
        }
    }

    static boolean isAppInForeground() {
        return appInForeground;
    }

    static boolean shouldAttemptSync(boolean force, boolean inFlight, long nowMs, long nextDueMs) {
        if (inFlight) return false;
        if (force) return true;
        if (nextDueMs <= 0L) return true;
        return nowMs >= nextDueMs;
    }

    static long readNextDueMs(SharedPreferences sp) {
        if (sp == null) return 0L;
        long explicit = sp.getLong(KEY_NEXT_DUE_MS, 0L);
        if (explicit > 0L) return explicit;
        long lastAttempt = sp.getLong(KEY_LAST_ATTEMPT_MS, 0L);
        if (lastAttempt <= 0L) return 0L;
        int fails = sp.getInt(KEY_FAILURE_COUNT, 0);
        return lastAttempt + (fails > 0 ? RETRY_ON_ERROR_MS : (DriggyConfig.badgeSyncMinutes() * 60_000L));
    }

    public static int consecutiveFailureCount() {
        SharedPreferences sp = DriggyConfig.prefs();
        return sp == null ? 0 : Math.max(0, sp.getInt(KEY_FAILURE_COUNT, 0));
    }

    public static long nextDueTimestampMs() {
        return readNextDueMs(DriggyConfig.prefs());
    }

    public static boolean shouldShowErrorWarning(Context context) {
        return !DriggyConfig.apiBaseUrls().isEmpty()
                && consecutiveFailureCount() >= ERROR_BANNER_THRESHOLD;
    }

    public static boolean hasSavedSnapshot(Context context) {
        String raw = readCachedSnapshot(context);
        return raw != null && !raw.trim().isEmpty() && BadgeHook.isValidSnapshotJson(raw);
    }

    public static String buildProfileErrorMessage(Context context) {
        if (hasSavedSnapshot(context)) {
            return "Новые данные значков временно не загружаются. Сейчас отображаются значки из сохранённого снимка.";
        }
        return "Нет связи с серверами Driggy. Значки временно недоступны";
    }

    static void onNetworkAvailableEvent(Context context) {
        if (context == null || !appInForeground) return;
        int fails = consecutiveFailureCount();
        boolean hadDisconnect = networkLostSinceLastCheck;
        networkLostSinceLastCheck = false;
        if (fails <= 0 && !hadDisconnect) {
            return;
        }
        long now = currentTimeMs();
        SharedPreferences sp = DriggyConfig.prefs();
        long lastAttempt = sp != null ? sp.getLong(KEY_LAST_ATTEMPT_MS, 0L) : 0L;
        if ((now - lastAttempt) < NETWORK_RECOVERY_DEBOUNCE_MS) {
            return;
        }
        if (IN_FLIGHT.get() || !RECOVERY_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        try {
            if (hadDisconnect && sp != null) {
                // Сеть восстановилась после потери: разрешаем немедленную единичную проверку.
                sp.edit().putLong(KEY_NEXT_DUE_MS, now).apply();
            }
            syncIfDueAsync(context, hadDisconnect, null);
        } finally {
            RECOVERY_IN_PROGRESS.set(false);
        }
    }

    static void onNetworkLostEvent() {
        networkLostSinceLastCheck = true;
    }

    private static void ensureNetworkMonitor(final Context appCtx) {
        if (networkMonitorRegistered || appCtx == null || Build.VERSION.SDK_INT < 24 || customTransport != null) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            networkMonitorRegistered = true;
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    onNetworkAvailableEvent(appCtx);
                }

                @Override
                public void onLost(Network network) {
                    onNetworkLostEvent();
                }
            });
        } catch (Throwable ignored) {
            networkMonitorRegistered = false;
        }
    }

    private static synchronized Handler mainRetryHandler() {
        if (retryHandler == null) {
            retryHandler = new Handler(Looper.getMainLooper());
        }
        return retryHandler;
    }

    private static void scheduleForegroundRetry(long delayMs) {
        try {
            Handler h = mainRetryHandler();
            h.removeCallbacks(FOREGROUND_RETRY_RUNNABLE);
            h.postDelayed(FOREGROUND_RETRY_RUNNABLE, Math.max(5_000L, delayMs));
        } catch (Throwable ignored) {
        }
    }

    private static void cancelScheduledForegroundRetry() {
        try {
            if (retryHandler != null) {
                retryHandler.removeCallbacks(FOREGROUND_RETRY_RUNNABLE);
            }
        } catch (Throwable ignored) {
        }
    }

    static final class SyncOutcome {
        final boolean ok;
        final boolean updated;
        final String message;

        SyncOutcome(boolean ok, boolean updated, String message) {
            this.ok = ok;
            this.updated = updated;
            this.message = message;
        }
    }

    private static void recordSyncSuccess(SharedPreferences prefs, long attemptAt, String newEtag) {
        if (prefs == null) return;
        long nextDue = attemptAt + (DriggyConfig.badgeSyncMinutes() * 60_000L);
        SharedPreferences.Editor ed = prefs.edit()
                .putLong(KEY_LAST_ATTEMPT_MS, attemptAt)
                .putLong(KEY_LAST_SUCCESS_MS, attemptAt)
                .putLong(KEY_NEXT_DUE_MS, nextDue)
                .putInt(KEY_FAILURE_COUNT, 0)
                .remove(KEY_LAST_ERROR);
        if (newEtag != null) {
            String cleanTag = newEtag.trim();
            if (cleanTag.isEmpty()) ed.remove(KEY_ETAG);
            else ed.putString(KEY_ETAG, cleanTag);
        }
        ed.apply();
        networkLostSinceLastCheck = false;
    }

    private static int recordSyncFailure(SharedPreferences prefs, long attemptAt, String errMsg) {
        if (prefs == null) return 1;
        int nextCount = Math.max(0, prefs.getInt(KEY_FAILURE_COUNT, 0)) + 1;
        long nextDue = attemptAt + RETRY_ON_ERROR_MS;
        prefs.edit()
                .putLong(KEY_LAST_ATTEMPT_MS, attemptAt)
                .putLong(KEY_NEXT_DUE_MS, nextDue)
                .putInt(KEY_FAILURE_COUNT, nextCount)
                .putString(KEY_LAST_ERROR, errMsg != null ? errMsg : "")
                .apply();
        return nextCount;
    }

    private static SyncOutcome performSnapshotSyncBlocking(Context appCtx, boolean useEtag) {
        boolean ok = false;
        boolean updated = false;
        String msg = "Не удалось обновить — используются локальные значки";
        SharedPreferences prefs = DriggyConfig.prefs();
        long attemptAt = currentTimeMs();
        if (prefs != null) {
            prefs.edit().putLong(KEY_LAST_ATTEMPT_MS, attemptAt).apply();
        }
        try {
            if (DriggyConfig.consentBadgeSelfSync() && DriggyConfig.badgePrefsDirty()) {
                String dirtyUid = DriggyConfig.badgePrefsOwnerUid();
                if (!dirtyUid.isEmpty() && saveBadgePrefsBlocking(appCtx, dirtyUid)) {
                    useEtag = false;
                }
            }

            String etag = (useEtag && prefs != null && hasSavedSnapshot(appCtx))
                    ? prefs.getString(KEY_ETAG, "")
                    : null;
            HttpResult res = executeGetWithFailover(
                    appCtx,
                    "/v1/badges/snapshot",
                    etag,
                    null,
                    7000,
                    10000
            );
            int code = res.code;
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                ok = true;
                msg = "Список значков актуален";
                recordSyncSuccess(prefs, attemptAt, null);
                try {
                    BadgeHook.applyServerPrefsFromCurrentState();
                    BadgeHook.refreshTrackedViews();
                } catch (Throwable ignored) {
                }
            } else if (res.is2xx()) {
                String body = res.body;
                String newEtag = res.etag;
                if (body != null && body.trim().startsWith("{") && BadgeHook.isValidSnapshotJson(body)) {
                    writeCachedSnapshot(appCtx, body);
                    recordSyncSuccess(prefs, attemptAt, newEtag != null ? newEtag : "");
                    try {
                        BadgeHook.reload(appCtx);
                    } catch (Throwable ignored) {
                    }
                    ok = true;
                    updated = true;
                    msg = "Значки обновлены";
                } else {
                    recordSyncFailure(prefs, attemptAt, "Некорректный ответ сервера");
                    msg = hasSavedSnapshot(appCtx)
                            ? "Новые данные значков временно не загружаются. Используется сохранённый снимок."
                            : "Нет связи с серверами Driggy. Значки временно недоступны";
                }
            } else if (code == HttpURLConnection.HTTP_FORBIDDEN) {
                recordSyncFailure(prefs, attemptAt, "HTTP 403");
                msg = hasSavedSnapshot(appCtx)
                        ? "Сервер значков временно недоступен (403) — используются значки из сохранённого снимка"
                        : "Нет связи с серверами Driggy. Значки временно недоступны";
            } else {
                recordSyncFailure(prefs, attemptAt, "HTTP " + code);
                msg = hasSavedSnapshot(appCtx)
                        ? "Сервер значков ответил кодом " + code + " — используются сохранённые значки"
                        : "Нет связи с серверами Driggy. Значки временно недоступны";
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось синхронизировать кэш значков", t);
            recordSyncFailure(prefs, attemptAt, t.getMessage());
            msg = hasSavedSnapshot(appCtx)
                    ? "Нет связи с сервером — показаны значки из сохранённого снимка"
                    : "Нет связи с серверами Driggy. Значки временно недоступны";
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
        final String cleanUid = uid == null ? "" : uid.trim();
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "Сначала укажите ключ администратора");
            return;
        }
        if (!cleanUid.matches("^\\d{4,32}$")) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "Номер аккаунта должен содержать от 4 до 32 цифр");
            return;
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            callback.onResult(false, 0, Collections.<String>emptyList(), Collections.<BadgeHook.BadgeDef>emptyList(),
                    "Не задан HTTPS-адрес API значков");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String path = "/v1/admin/badges/user?uid=" + URLEncoder.encode(cleanUid, "UTF-8");
                    HttpResult res = executeGetWithFailover(appCtx, path, null, secret, 8000, 12000);
                    int code = res.code;
                    String body = res.body;
                    if (res.is2xx() && !body.isEmpty()) {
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
                            "Нет связи с сервером — проверьте интернет и повторите");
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
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, Collections.<AdminOwnerEntry>emptyList(), "Сначала укажите ключ администратора");
            return;
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            callback.onResult(false, 0, Collections.<AdminOwnerEntry>emptyList(), "Не задан HTTPS-адрес API значков");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    HttpResult res = executeGetWithFailover(
                            appCtx, "/v1/admin/badges/owners", null, secret, 8000, 12000);
                    int code = res.code;
                    String body = res.body;
                    if (res.is2xx() && !body.isEmpty()) {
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
                            "Нет связи с сервером — проверьте интернет и повторите");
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
        final String cleanUid = uid == null ? "" : uid.trim();
        final String cleanBadgeId = badgeId == null ? "" : badgeId.trim();
        final String secret = adminSecret == null ? "" : adminSecret.trim();
        if (secret.isEmpty()) {
            callback.onResult(false, 0, "", "Сначала укажите ключ администратора");
            return;
        }
        if (!cleanUid.matches("^\\d{4,32}$")) {
            callback.onResult(false, 0, "", "Номер аккаунта должен содержать от 4 до 32 цифр");
            return;
        }
        if (cleanBadgeId.isEmpty()) {
            callback.onResult(false, 0, "", "Не выбран идентификатор значка");
            return;
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            callback.onResult(false, 0, "", "Сервер значков сейчас недоступен");
            return;
        }

        ADMIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String path = grant ? "/v1/admin/badges/grant" : "/v1/admin/badges/revoke";
                    JSONObject payload = new JSONObject();
                    payload.put("uid", cleanUid);
                    payload.put("badge_id", cleanBadgeId);
                    byte[] rawBytes = payload.toString().getBytes(StandardCharsets.UTF_8);

                    HttpResult res = executePostWithFailover(
                            appCtx, path, rawBytes, secret, 8000, 14000);
                    int code = res.code;
                    String body = res.body;
                    if (res.is2xx()) {
                        String action = grant ? "granted" : "revoked";
                        if (!body.isEmpty() && body.trim().startsWith("{")) {
                            JSONObject root = new JSONObject(body);
                            action = root.optString("action", action);
                        }
                        // Сразу обновляем локальный снимок без блокировки успешного результата при сбое досинка.
                        try {
                            performSnapshotSyncBlocking(appCtx, false);
                        } catch (Throwable ignored) {
                        }
                        String msg = grant
                                ? ("Значок «" + cleanBadgeId + "» выдан аккаунту " + cleanUid)
                                : ("Значок «" + cleanBadgeId + "» снят с аккаунта " + cleanUid);
                        callback.onResult(true, code, action, msg);
                    } else {
                        callback.onResult(false, code, "", extractAdminError(code, body));
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка изменения значка администратором", t);
                    callback.onResult(false, 0, "", "Нет связи с сервером — проверьте интернет и повторите");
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
                if (!msg.isEmpty()) return msg;
            } catch (Throwable ignored) {
            }
        }
        if (code == 429) {
            return "Слишком много неверных попыток входа. Попробуйте через 15 минут";
        }
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
            return "Неверный пароль администратора или доступ запрещён";
        }
        if (code == HttpURLConnection.HTTP_NOT_FOUND) {
            return "Пользователь или значок не найден";
        }
        return "Сервер временно недоступен, попробуйте позже";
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

    static void markPostUpdateResyncNeeded() {
        postUpdateResyncNeeded = true;
        resetSyncState();
    }

    static boolean consumePostUpdateResyncNeeded() {
        boolean needed = postUpdateResyncNeeded;
        postUpdateResyncNeeded = false;
        return needed;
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
        cancelScheduledForegroundRetry();
        networkLostSinceLastCheck = false;
        SharedPreferences sp = DriggyConfig.prefs();
        if (sp != null) {
            sp.edit()
                    .remove(KEY_ETAG)
                    .remove(KEY_LAST_ATTEMPT_MS)
                    .remove(KEY_LAST_SUCCESS_MS)
                    .remove(KEY_NEXT_DUE_MS)
                    .remove(KEY_FAILURE_COUNT)
                    .remove(KEY_LAST_ERROR)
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
     * Выполняет GET-запрос с автоматическим failover по всем резервным доменам и транспортным режимам
     * (сначала стандартный системный сокет без EPERM на VPN/привязке сети, затем прямой/NO_PROXY).
     */
    static HttpResult executeGetWithFailover(
            Context context,
            String pathAndQuery,
            String ifNoneMatch,
            String bearerAuth,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        return executeWithFailover(context, "GET", pathAndQuery, null, ifNoneMatch, bearerAuth, connectTimeoutMs, readTimeoutMs, null);
    }

    /**
     * Выполняет JSON POST-запрос с автоматическим failover по всем доступным точкам API и сокетам.
     */
    static HttpResult executePostWithFailover(
            Context context,
            String pathAndQuery,
            byte[] payloadBytes,
            String bearerAuth,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        return executeWithFailover(context, "POST", pathAndQuery, payloadBytes, null, bearerAuth, connectTimeoutMs, readTimeoutMs, null);
    }

    private static HttpResult executeWithFailover(
            Context context,
            String method,
            String pathAndQuery,
            byte[] payloadBytes,
            String ifNoneMatch,
            String bearerAuth,
            int connectTimeoutMs,
            int readTimeoutMs,
            String badgeAccount
    ) throws Exception {
        Transport t = customTransport;
        if (t != null) {
            return t.execute(context, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth,
                    connectTimeoutMs, readTimeoutMs, badgeAccount);
        }
        List<String> candidates = DriggyConfig.apiBaseUrls();
        if (candidates.isEmpty()) {
            throw new IllegalStateException("Список адресов API пуст");
        }
        String normalizedPath = pathAndQuery.startsWith("/") ? pathAndQuery : ("/" + pathAndQuery);
        Exception lastException = null;
        HttpResult lastServerError = null;

        for (String baseUrl : candidates) {
            String fullUrl = baseUrl + normalizedPath;
            for (int transportMode = 0; transportMode < 3; transportMode++) {
                if (badgeAccount != null && (!DriggyConfig.canSyncBadgeAccount(badgeAccount)
                        || !BadgeHook.isActiveAccount(badgeAccount))) {
                    return new HttpResult(0, "", "", baseUrl);
                }
                HttpURLConnection conn = null;
                try {
                    conn = openConnectionWithMode(context, fullUrl, transportMode);
                    conn.setRequestMethod(method);
                    conn.setConnectTimeout(connectTimeoutMs);
                    conn.setReadTimeout(readTimeoutMs);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept", "application/json");
                    if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                        conn.setRequestProperty("If-None-Match", ifNoneMatch);
                    }
                    if (bearerAuth != null && !bearerAuth.isEmpty()) {
                        conn.setRequestProperty("Authorization", "Bearer " + bearerAuth);
                    }
                    if ("POST".equals(method)) {
                        byte[] bytes = payloadBytes != null ? payloadBytes : new byte[0];
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        conn.setFixedLengthStreamingMode(bytes.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(bytes);
                            os.flush();
                        }
                    }

                    int code = conn.getResponseCode();
                    String etag = conn.getHeaderField("ETag");
                    String body = (code == HttpURLConnection.HTTP_NOT_MODIFIED)
                            ? ""
                            : readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
                    HttpResult result = new HttpResult(code, body, etag, baseUrl);
                    // При транзитной ошибке шлюза/блокировке прокси (403/5xx) пробуем резервный адрес.
                    if (code == HttpURLConnection.HTTP_FORBIDDEN || code >= 500) {
                        lastServerError = result;
                        break;
                    }
                    DriggyConfig.rememberWorkingApiBaseUrl(baseUrl);
                    return result;
                } catch (Exception ex) {
                    lastException = ex;
                    Log.w(TAG, "Сбой соединения mode=" + transportMode + " host=" + baseUrl + ": " + ex.getMessage());
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        if (lastServerError != null) {
            return lastServerError;
        }
        throw lastException != null ? lastException : new IllegalStateException("Сервер сейчас недоступен");
    }

    static byte[] downloadBytesDirect(Context context, String rawUrl, int maxBytes) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            conn = openDirectConnection(context, rawUrl.trim());
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) break;
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String fetchTikTokWebHtml(String handle) {
        if (handle == null) return null;
        String clean = handle.trim();
        if (!clean.matches("^[A-Za-z0-9._]{1,64}$")) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            String targetUrl = "https://www.tiktok.com/@" + URLEncoder.encode(clean, "UTF-8");
            conn = openDirectConnection(AppContext.get(), targetUrl);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                return null;
            }
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) >= 0 && total < 512 * 1024) {
                    out.write(buf, 0, n);
                    total += n;
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Открывает HTTPS-соединение без принудительной привязки к ActiveNetwork на основном пути,
     * чтобы не провоцировать {@code SocketException: EPERM} при переключении VPN.
     */
    static HttpURLConnection openDirectConnection(Context context, String rawUrl) throws Exception {
        return openConnectionWithMode(context, rawUrl, 0);
    }

    private static HttpURLConnection openConnectionWithMode(Context context, String rawUrl, int mode) throws Exception {
        URL url = new URL(rawUrl);
        HttpURLConnection conn = null;
        if (mode == 1) {
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        } else if (mode == 2 && context != null) {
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
