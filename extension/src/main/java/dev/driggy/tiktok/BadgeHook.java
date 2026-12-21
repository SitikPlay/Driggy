/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Точки перехвата User / UserProfileInfo / IM / TextView.setText и идея значков через
 * невидимые маркеры вдохновлены проектом MargyT (https://git.narez.xyz/narezany/MargyT),
 * Copyright (C) @narezany и авторы MargyT, GNU GPL-3.0-or-later с доп. условиями раздела 7.
 * SHA-256 сопоставление по кэшу API, base-4 кодер и UI диалога Material 3 написаны для Driggy отдельно.
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ClickableSpan;
import android.text.style.ImageSpan;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import com.ss.android.ugc.aweme.comment.model.Comment;
import com.ss.android.ugc.aweme.profile.model.User;
import com.ss.android.ugc.profile.platform.base.data.Describe;
import com.ss.android.ugc.profile.platform.base.data.UserProfileInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Значки рядом с никами пользователей (профили, лента, чаты, комментарии).
 *
 * Источник данных: локальный кэш read-only снимка из API значков
 * ({@link BadgeSyncClient}) + fallback-каталог {@code assets/driggy_badges.json}.
 * Проверка UID выполняется строго локально по SHA-256 без отправки просматриваемых UID в сеть.
 */
public final class BadgeHook {

    public static final String ASSET_CONFIG = "driggy_badges.json";
    public static final String ADMIN_UID_SHA256 =
            "be4d8cdb40babf4232199646f5a99216db7659691b9d927acd47ba3128114cae";

    private static final String TAG = "DriggyBadges";
    private static final char MARKER_HEAD = '\u200B';
    private static final char[] DIGITS = {'\u200C', '\u200D', '\u2060', '\uFEFF'};
    private static final int MARKER_XOR = 0xA5;
    private static final int WATCH_TAG = 0x44524247; // "DRBG"
    private static final Object NO_METHOD_SENTINEL = new Object();

    public static final class BadgeDef {
        public final int index;
        public final String id;
        public final String iconName;
        public final int color;
        public final String title;
        public final String text;
        public final String button;

        BadgeDef(int index, String id, String iconName, int color, String title, String text, String button) {
            this.index = index;
            this.id = id;
            this.iconName = iconName;
            this.color = color;
            this.title = title;
            this.text = text;
            this.button = button;
        }
    }

    public static final class SeenProfile {
        public final String uid;
        public final String handle;
        public final String nickname;

        SeenProfile(String uid, String handle, String nickname) {
            this.uid = uid;
            this.handle = handle;
            this.nickname = nickname;
        }
    }

    static final class UserBadgePref {
        final boolean badgesEnabled;
        final String primaryBadgeId;
        final Set<String> hiddenBadgeIds;
        final long updatedAtMs;

        UserBadgePref(boolean badgesEnabled, String primaryBadgeId, Set<String> hiddenBadgeIds, long updatedAtMs) {
            this.badgesEnabled = badgesEnabled;
            this.primaryBadgeId = primaryBadgeId == null ? "" : primaryBadgeId;
            this.hiddenBadgeIds = hiddenBadgeIds == null
                    ? Collections.<String>emptySet()
                    : Collections.unmodifiableSet(hiddenBadgeIds);
            this.updatedAtMs = updatedAtMs;
        }
    }

    private static final class SnapshotState {
        final List<BadgeDef> list;
        final Map<String, List<BadgeDef>> byUidHash;
        final Map<String, UserBadgePref> prefsByUidHash;

        SnapshotState(
                List<BadgeDef> list,
                Map<String, List<BadgeDef>> byUidHash,
                Map<String, UserBadgePref> prefsByUidHash
        ) {
            this.list = list;
            this.byUidHash = byUidHash;
            this.prefsByUidHash = prefsByUidHash;
        }
    }

    private static final class DecoratedHint {
        final String cleanText;
        final String fullText;
        final String uid;
        final long uptimeMs;

        DecoratedHint(String cleanText, String fullText, String uid, long uptimeMs) {
            this.cleanText = cleanText;
            this.fullText = fullText;
            this.uid = uid;
            this.uptimeMs = uptimeMs;
        }
    }

    private static final class BoundBadgeMeta {
        final String uid;
        final CharSequence cleanBase;
        final String cleanPlain;
        final int insertOffset;
        final TextView.BufferType bufferType;

        BoundBadgeMeta(
                String uid,
                CharSequence cleanBase,
                String cleanPlain,
                int insertOffset,
                TextView.BufferType bufferType
        ) {
            this.uid = uid;
            this.cleanBase = cleanBase;
            this.cleanPlain = cleanPlain;
            this.insertOffset = insertOffset;
            this.bufferType = bufferType;
        }
    }

    private static volatile SnapshotState state = new SnapshotState(
            Collections.<BadgeDef>emptyList(),
            Collections.<String, List<BadgeDef>>emptyMap(),
            Collections.<String, UserBadgePref>emptyMap()
    );
    private static volatile boolean loaded;
    private static volatile String cachedSelfUid = "";
    private static volatile long lastSelfProbeMs;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<DecoratedHint> LAST_DECORATED = new ThreadLocal<DecoratedHint>();
    private static final ThreadLocal<Boolean> REFRESHING_LIVE_VIEWS = new ThreadLocal<Boolean>();
    private static final Map<String, String> RECENT_DECORATED_BY_TEXT = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 512;
                }
            }
    );
    private static final Map<TextView, BoundBadgeMeta> TRACKED_VIEWS = new WeakHashMap<TextView, BoundBadgeMeta>();
    private static final Runnable REFRESH_TRACKED_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            refreshTrackedViewsOnUiThread();
        }
    };
    private static final Map<String, Bitmap> iconCache = new HashMap<String, Bitmap>();
    private static final ConcurrentHashMap<String, Object> methodCache =
            new ConcurrentHashMap<String, Object>();
    private static final ExecutorService PROFILE_LOOKUP_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Pattern TIKTOK_URL_HANDLE_PATTERN =
            Pattern.compile("tiktok\\.com/@([A-Za-z0-9._]{1,64})", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIKTOK_HANDLE_CANDIDATE_PATTERN =
            Pattern.compile("^@?([A-Za-z0-9_.]{2,32})$");
    private static final Map<String, SeenProfile> recentProfiles = Collections.synchronizedMap(
            new LinkedHashMap<String, SeenProfile>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SeenProfile> eldest) {
                    return size() > 64;
                }
            }
    );
    private static final Map<String, String> seenHandleToUid = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 1024;
                }
            }
    );
    private static final ConcurrentHashMap<Class<?>, Object> protocolInfoMethodCache =
            new ConcurrentHashMap<Class<?>, Object>();
    private static final ThreadLocal<String> activeProtocolUid = new ThreadLocal<String>();

    private BadgeHook() {}

    public static void preload(Context context) {
        if (cachedSelfUid.isEmpty()) {
            String remembered = DriggyConfig.lastSelfUid();
            if (!remembered.isEmpty()) {
                cachedSelfUid = remembered;
                DriggyConfig.ensureSelfEarlyUserEligible(remembered);
            }
        }
        if (loaded || context == null) return;
        reload(context);
    }

    public static synchronized void reload(Context context) {
        if (context == null) return;
        SnapshotState assetState = null;
        try {
            String fallbackJson = readAssetText(context, ASSET_CONFIG);
            if (fallbackJson != null && !fallbackJson.trim().isEmpty()) {
                assetState = parseSnapshotJson(fallbackJson);
            }
        } catch (Throwable ignored) {
        }

        long apkUpdatedAt = readApkLastUpdateTime(context);
        long cacheTs = BadgeSyncClient.cacheLastModifiedMs(context);
        if (cacheTs > 0L && apkUpdatedAt > 0L && cacheTs <= apkUpdatedAt) {
            // Сохраняем кэш владельцев и настроек при обновлении APK, но сразу планируем досинк с сервера.
            BadgeSyncClient.markPostUpdateResyncNeeded();
        }

        SnapshotState cacheState = null;
        try {
            String cachedJson = BadgeSyncClient.readCachedSnapshot(context);
            if (cachedJson != null && !cachedJson.trim().isEmpty()) {
                cacheState = parseSnapshotJson(cachedJson);
            }
        } catch (Throwable ignored) {
        }

        SnapshotState next = null;
        String source = "empty";
        if (cacheState != null && !cacheState.list.isEmpty()) {
            next = mergeWithFallback(cacheState, assetState);
            source = "cache+asset";
        } else if (assetState != null && !assetState.list.isEmpty()) {
            next = assetState;
            source = "asset";
        }

        if (next != null) {
            state = next;
            Log.i(TAG, "reload source=" + source + " catalog=" + next.list.size()
                    + " ownersKeys=" + next.byUidHash.size()
                    + " prefsKeys=" + next.prefsByUidHash.size());
        }
        loaded = true;
        applyServerPrefsFromState(state);
        refreshTrackedViews();
    }

    private static SnapshotState mergeWithFallback(SnapshotState primary, SnapshotState fallback) {
        if (fallback == null) return primary;
        List<BadgeDef> mergedList = new ArrayList<BadgeDef>(primary.list);
        Map<String, BadgeDef> byId = new LinkedHashMap<String, BadgeDef>();
        for (BadgeDef def : mergedList) {
            byId.put(def.id, def);
        }
        for (BadgeDef fbDef : fallback.list) {
            if (!byId.containsKey(fbDef.id)) {
                BadgeDef reindexed = new BadgeDef(
                        mergedList.size(), fbDef.id, fbDef.iconName, fbDef.color,
                        fbDef.title, fbDef.text, fbDef.button);
                mergedList.add(reindexed);
                byId.put(reindexed.id, reindexed);
            }
        }
        Map<String, List<BadgeDef>> mergedOwners = new LinkedHashMap<String, List<BadgeDef>>();
        for (Map.Entry<String, List<BadgeDef>> entry : primary.byUidHash.entrySet()) {
            mergedOwners.put(entry.getKey(), new ArrayList<BadgeDef>(entry.getValue()));
        }
        for (Map.Entry<String, List<BadgeDef>> fbEntry : fallback.byUidHash.entrySet()) {
            String key = fbEntry.getKey();
            for (BadgeDef fbDef : fbEntry.getValue()) {
                BadgeDef target = byId.get(fbDef.id);
                if (target != null) {
                    appendBadgeMapping(mergedOwners, key, target);
                }
            }
        }
        return new SnapshotState(
                Collections.unmodifiableList(mergedList),
                Collections.unmodifiableMap(mergedOwners),
                primary.prefsByUidHash
        );
    }

    private static long readApkLastUpdateTime(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi != null ? pi.lastUpdateTime : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static boolean isValidSnapshotJson(String rawJson) {
        SnapshotState parsed = parseSnapshotJson(rawJson);
        return parsed != null && !parsed.list.isEmpty();
    }

    private static SnapshotState parseSnapshotJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray arr = root.optJSONArray("badges");
            if (arr == null) return null;

            List<BadgeDef> parsedList = new ArrayList<BadgeDef>();
            Map<String, BadgeDef> byId = new HashMap<String, BadgeDef>();
            Map<String, List<BadgeDef>> uidHashMap = new HashMap<String, List<BadgeDef>>();

            for (int i = 0; i < arr.length() && parsedList.size() < 256; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "badge_" + i).trim();
                String icon = item.optString("icon", id).trim();
                int color = parseColor(item.optString("color", ""), defaultColorForIcon(icon));
                String title = firstNonEmpty(
                        localizedField(item, "name", ""),
                        localizedField(item, "title", ""),
                        id
                );
                String text = firstNonEmpty(
                        localizedField(item, "description", ""),
                        localizedField(item, "text", ""),
                        ""
                );
                String button = localizedField(item, "button", "Закрыть");

                BadgeDef def = new BadgeDef(parsedList.size(), id, icon, color, title, text, button);
                parsedList.add(def);
                byId.put(id, def);

                // Поддержка явного списка numeric users в fallback JSON (хэшируется локально)
                JSONArray users = item.optJSONArray("users");
                if (users != null) {
                    for (int u = 0; u < users.length(); u++) {
                        String uid = users.optString(u, "").trim();
                        if (!uid.isEmpty()) {
                            appendBadgeMapping(uidHashMap, sha256Hex(uid), def);
                        }
                    }
                }
            }

            // Формат публичного снимка API: owners = { "<sha256_uid_hex>": ["tester", ...] }
            JSONObject owners = root.optJSONObject("owners");
            if (owners != null) {
                Iterator<String> keys = owners.keys();
                while (keys.hasNext()) {
                    String uidHash = keys.next().trim().toLowerCase(Locale.ROOT);
                    JSONArray ownedIds = owners.optJSONArray(uidHash);
                    if (uidHash.isEmpty() || ownedIds == null) continue;
                    for (int k = 0; k < ownedIds.length(); k++) {
                        String bid = ownedIds.optString(k, "").trim();
                        BadgeDef def = byId.get(bid);
                        if (def != null) {
                            appendBadgeMapping(uidHashMap, uidHash, def);
                        }
                    }
                }
            }

            Map<String, UserBadgePref> prefsMap = new HashMap<String, UserBadgePref>();
            JSONObject prefsObj = root.optJSONObject("prefs");
            if (prefsObj != null) {
                Iterator<String> pKeys = prefsObj.keys();
                while (pKeys.hasNext()) {
                    String uidHash = pKeys.next().trim().toLowerCase(Locale.ROOT);
                    JSONObject pItem = prefsObj.optJSONObject(uidHash);
                    if (uidHash.isEmpty() || pItem == null) continue;
                    boolean enabled = pItem.optBoolean("badges_enabled", true);
                    String primary = pItem.optString("primary_badge_id", "").trim();
                    Set<String> hidden = new HashSet<String>();
                    JSONArray hiddenArr = pItem.optJSONArray("hidden_badge_ids");
                    if (hiddenArr != null) {
                        for (int h = 0; h < hiddenArr.length(); h++) {
                            String hid = hiddenArr.optString(h, "").trim();
                            if (!hid.isEmpty()) hidden.add(hid);
                        }
                    }
                    if (!primary.isEmpty()) hidden.remove(primary);
                    long updatedAtMs = pItem.optLong("updated_at_ms", 0L);
                    prefsMap.put(uidHash, new UserBadgePref(enabled, primary, hidden, updatedAtMs));
                }
            }

            return new SnapshotState(
                    Collections.unmodifiableList(parsedList),
                    Collections.unmodifiableMap(uidHashMap),
                    Collections.unmodifiableMap(prefsMap)
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void appendBadgeMapping(Map<String, List<BadgeDef>> map, String keyHash, BadgeDef def) {
        if (keyHash == null || keyHash.isEmpty() || def == null) return;
        List<BadgeDef> list = map.get(keyHash);
        if (list == null) {
            list = new ArrayList<BadgeDef>(1);
            map.put(keyHash, list);
        }
        for (BadgeDef existing : list) {
            if (existing.id.equals(def.id)) return;
        }
        list.add(def);
    }

    public static int configuredBadgeCount() {
        Context ctx = AppContext.get();
        if (ctx != null) preload(ctx);
        return state.list.size();
    }

    public static List<BadgeDef> catalogBadges(Context context) {
        if (context != null) preload(context);
        return state.list;
    }

    public static List<BadgeDef> badgesForUid(Context context, String uid) {
        if (context != null && (!loaded || state.list.isEmpty())) reload(context);
        if (uid == null || uid.trim().isEmpty()) return Collections.emptyList();
        String cleanUid = uid.trim();
        List<BadgeDef> matched = state.byUidHash.get(sha256Hex(cleanUid));

        String selfUid = resolveSelfUidFast();
        boolean hasSelfEarly = !selfUid.isEmpty()
                && cleanUid.equals(selfUid)
                && DriggyConfig.ensureSelfEarlyUserEligible(cleanUid);
        if (!hasSelfEarly) {
            return matched != null ? Collections.unmodifiableList(matched) : Collections.<BadgeDef>emptyList();
        }

        if (matched != null) {
            for (BadgeDef def : matched) {
                if ("early_user".equals(def.id)) {
                    return Collections.unmodifiableList(matched);
                }
            }
        }
        List<BadgeDef> combined = matched != null
                ? new ArrayList<BadgeDef>(matched)
                : new ArrayList<BadgeDef>(1);
        BadgeDef earlyDef = findCatalogBadgeById("early_user");
        if (earlyDef == null) {
            earlyDef = new BadgeDef(
                    3,
                    "early_user",
                    "early_user",
                    0xFF146C2E,
                    "Ранний пользователь",
                    "Один из первых участников сообщества Driggy (выдаётся всем до 1 января).",
                    "Закрыть"
            );
        }
        combined.add(earlyDef);
        return Collections.unmodifiableList(combined);
    }

    private static BadgeDef findCatalogBadgeById(String badgeId) {
        for (BadgeDef def : state.list) {
            if (badgeId.equals(def.id)) {
                return def;
            }
        }
        return null;
    }

    public static List<BadgeDef> visibleBadgesForUid(Context context, String uid) {
        List<BadgeDef> assigned = badgesForUid(context, uid);
        if (assigned.isEmpty() || !DriggyConfig.badgesEnabled()) {
            return Collections.emptyList();
        }
        String cleanUid = uid.trim();
        String selfUid = resolveSelfUidFast();
        if (!selfUid.isEmpty() && cleanUid.equals(selfUid)) {
            return orderVisibleBadges(assigned, DriggyConfig.primaryBadgeId(), DriggyConfig.hiddenBadgeIds());
        }
        UserBadgePref serverPref = state.prefsByUidHash.get(sha256Hex(cleanUid));
        if (serverPref != null) {
            return orderVisibleBadges(assigned, serverPref.primaryBadgeId, serverPref.hiddenBadgeIds);
        }
        return assigned;
    }

    private static List<BadgeDef> orderVisibleBadges(
            List<BadgeDef> assigned,
            String primaryId,
            Set<String> hidden
    ) {
        if (assigned == null || assigned.isEmpty()) return Collections.emptyList();
        Set<String> safeHidden = hidden != null ? hidden : Collections.<String>emptySet();
        String cleanPrimary = primaryId == null ? "" : primaryId.trim();
        List<BadgeDef> visible = new ArrayList<BadgeDef>(assigned.size());
        BadgeDef primaryDef = null;
        for (BadgeDef def : assigned) {
            if (safeHidden.contains(def.id)) continue;
            if (!cleanPrimary.isEmpty() && cleanPrimary.equals(def.id)) {
                primaryDef = def;
            } else {
                visible.add(def);
            }
        }
        if (primaryDef != null) {
            visible.add(0, primaryDef);
        }
        return Collections.unmodifiableList(visible);
    }

    public static void applyServerPrefsFromCurrentState() {
        applyServerPrefsFromState(state);
    }

    private static void applyServerPrefsFromState(SnapshotState snap) {
        if (snap == null || snap.prefsByUidHash.isEmpty()) return;
        String selfUid = cachedSelfUid;
        if (selfUid == null || selfUid.isEmpty()) {
            selfUid = DriggyConfig.lastSelfUid();
        }
        if (selfUid == null || selfUid.trim().isEmpty()) return;
        String cleanUid = selfUid.trim();
        UserBadgePref pref = snap.prefsByUidHash.get(sha256Hex(cleanUid));
        if (pref == null) return;
        DriggyConfig.applyServerBadgeDisplayPrefs(
                cleanUid,
                pref.badgesEnabled,
                pref.primaryBadgeId,
                pref.hiddenBadgeIds,
                pref.updatedAtMs
        );
    }

    public static boolean isAdminUid(String uid) {
        if (uid == null || uid.trim().isEmpty()) return false;
        return ADMIN_UID_SHA256.equals(sha256Hex(uid.trim()));
    }

    public static boolean isAdminAccount(SeenProfile profile) {
        return profile != null && isAdminUid(profile.uid);
    }

    public static boolean isCurrentUserAdmin() {
        SeenProfile current = readCurrentAccount();
        return isAdminAccount(current);
    }

    /** Возвращает {@code true}, если у текущего аккаунта есть значок {@code tester} или {@code developer}. */
    public static boolean isCurrentUserTesterOrDeveloper(Context context) {
        String uid = resolveSelfUidFast();
        if (uid == null || uid.trim().isEmpty()) return false;
        List<BadgeDef> badges = badgesForUid(context, uid);
        for (BadgeDef def : badges) {
            if ("tester".equals(def.id) || "developer".equals(def.id)) {
                return true;
            }
        }
        return false;
    }

    public static String currentUidForActions() {
        SeenProfile current = readCurrentAccount();
        if (current != null && current.uid != null && !current.uid.isEmpty()) {
            return current.uid;
        }
        return resolveSelfUidFast();
    }

    // ------------------- Перехват имён на уровне моделей

    public static String getNickname(User user) {
        if (user == null) return null;
        String raw = user.getNickname();
        try {
            String uid = user.getUid();
            recordProfile(uid, user.getUniqueId(), raw);
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String nicknameField(User user) {
        if (user == null) return null;
        String raw = user.nickname;
        try {
            String uid = user.getUid();
            recordProfile(uid, user.getUniqueId(), raw);
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getUserDisplayName(User user) {
        if (user == null) return null;
        String raw = user.getUserDisplayName();
        try {
            String uid = user.getUid();
            recordProfile(uid, user.getUniqueId(), raw);
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getRemarkName(User user) {
        if (user == null) return null;
        String raw = user.getRemarkName();
        try {
            String uid = user.getUid();
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getNickname(UserProfileInfo profile) {
        if (profile == null) return null;
        String raw = profile.getNickname();
        try {
            String uid = profile.getUid();
            recordProfile(uid, profile.getUsername(), raw);
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getSearchUserDesc(User user) {
        if (user == null) return null;
        String raw = user.getSearchUserDesc();
        try {
            if (raw == null || raw.trim().isEmpty()) return raw;
            String nick = stripMarkers(user.getNickname());
            String cleanRaw = stripMarkers(raw).trim();
            String cleanNick = nick != null ? nick.trim() : "";
            if (!cleanNick.isEmpty() && cleanRaw.equals(cleanNick)) {
                String uid = user.getUid();
                recordProfile(uid, user.getUniqueId(), cleanNick);
                return decorateName(raw, uid);
            }
            return raw;
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getReplyToNickName(Comment comment) {
        if (comment == null) return null;
        String raw = comment.getReplyToNickName();
        try {
            String uid = comment.getReplyToUserId();
            if (uid == null || uid.trim().isEmpty() || "0".equals(uid.trim())) {
                uid = lookupUidByHandle(comment.getReplyToUserName());
            } else {
                recordProfile(uid, comment.getReplyToUserName(), raw);
            }
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static void bindProfileProtocol(Object protocol) {
        if (protocol == null) return;
        try {
            Method infoMethod = resolveProtocolInfoMethod(protocol.getClass());
            if (infoMethod == null) {
                activeProtocolUid.set("");
                return;
            }
            Object commonInfo = infoMethod.invoke(protocol);
            if (commonInfo == null) {
                activeProtocolUid.set("");
                return;
            }
            Method upiMethod = findCachedMethod(commonInfo.getClass(), "getUserProfileInfo");
            Object upiObj = upiMethod != null ? upiMethod.invoke(commonInfo) : null;
            if (upiObj instanceof UserProfileInfo) {
                UserProfileInfo upi = (UserProfileInfo) upiObj;
                String uid = upi.getUid();
                String cleanUid = uid != null ? uid.trim() : "";
                if (!cleanUid.isEmpty() && !"0".equals(cleanUid)) {
                    recordProfile(cleanUid, upi.getUsername(), upi.getNickname());
                    activeProtocolUid.set(cleanUid);
                    return;
                }
            }
            activeProtocolUid.set("");
        } catch (Throwable ignored) {
            activeProtocolUid.set("");
        }
    }

    private static Method resolveProtocolInfoMethod(Class<?> protocolClass) {
        Object cached = protocolInfoMethodCache.get(protocolClass);
        if (cached == NO_METHOD_SENTINEL) return null;
        if (cached instanceof Method) return (Method) cached;
        for (Class<?> cur = protocolClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0
                        && "com.ss.android.ugc.profile.platform.base.data.ProfileCommonInfo".equals(
                                m.getReturnType().getName())) {
                    m.setAccessible(true);
                    protocolInfoMethodCache.put(protocolClass, m);
                    return m;
                }
            }
        }
        protocolInfoMethodCache.put(protocolClass, NO_METHOD_SENTINEL);
        return null;
    }

    public static String getProtocolDescribeText(Describe describe) {
        if (describe == null) return null;
        String raw = describe.getText();
        if (raw == null || raw.trim().isEmpty()) return raw;
        try {
            String uid = activeProtocolUid.get();
            if (uid == null || uid.trim().isEmpty()) {
                return raw;
            }
            return decorateName(raw, uid);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private static void recordProfile(String uid, String uniqueId, String nickname) {
        if (uid == null) return;
        String cleanUid = uid.trim();
        if (cleanUid.isEmpty() || "0".equals(cleanUid)) return;
        String cleanNick = stripMarkers(nickname);
        String handle = stripBidiAndAt(stripMarkers(uniqueId));
        SeenProfile prev = recentProfiles.get(cleanUid);
        if (handle.isEmpty() && prev != null && prev.handle != null) {
            handle = prev.handle;
        }
        if (!handle.isEmpty()) {
            seenHandleToUid.put(handle.toLowerCase(Locale.ROOT), cleanUid);
        }
        String finalNick = cleanNick == null ? "" : cleanNick.trim();
        if (finalNick.isEmpty() && prev != null && prev.nickname != null) {
            finalNick = prev.nickname;
        }
        if (handle.isEmpty() && finalNick.isEmpty()) return;
        recentProfiles.put(cleanUid, new SeenProfile(cleanUid, handle, finalNick));
    }

    private static Object resolveUserService() {
        try {
            Class<?> smClass = Class.forName("com.ss.android.ugc.aweme.framework.services.ServiceManager");
            Object sm = smClass.getMethod("get").invoke(null);
            Class<?> accIface = Class.forName("com.ss.android.ugc.aweme.IAccountService");
            Object accSvc = smClass.getMethod("getService", Class.class).invoke(sm, accIface);
            if (accSvc == null) return null;
            for (Method m : accIface.getMethods()) {
                if (m.getParameterTypes().length == 0 && !m.getReturnType().equals(void.class)
                        && !m.getReturnType().isPrimitive()) {
                    try {
                        Object cand = m.invoke(accSvc);
                        if (cand != null) {
                            try {
                                cand.getClass().getMethod("getCurUserId");
                                return cand;
                            } catch (NoSuchMethodException ignored2) {
                            }
                        }
                    } catch (Throwable ignored2) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // Проверка перед отложенной отправкой. Не запускает синхронизацию и не берёт UID из кэша.
    static boolean isActiveAccount(String uid) {
        if (uid == null || uid.isEmpty()) return false;
        try {
            Object service = resolveUserService();
            if (service == null) return false;
            Object current = service.getClass().getMethod("getCurUserId").invoke(service);
            return current != null && uid.equals(current.toString().trim());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static SeenProfile readCurrentAccount() {
        try {
            Object userSvc = resolveUserService();
            if (userSvc == null) return null;
            Object uidObj = userSvc.getClass().getMethod("getCurUserId").invoke(userSvc);
            String uid = uidObj != null ? uidObj.toString().trim() : "";
            String handle = "";
            String nick = "";
            try {
                Object curUser = userSvc.getClass().getMethod("getCurUser").invoke(userSvc);
                if (curUser instanceof User) {
                    User u = (User) curUser;
                    if (uid.isEmpty() && u.getUid() != null) uid = u.getUid().trim();
                    if (u.getUniqueId() != null) handle = u.getUniqueId().trim();
                    nick = stripMarkers(u.getNickname());
                }
            } catch (Throwable ignored2) {
            }
            if (uid.isEmpty() || "0".equals(uid)) {
                cachedSelfUid = "";
                return null;
            }
            cachedSelfUid = uid;
            DriggyConfig.rememberSelfUid(uid);
            applyServerPrefsFromState(state);
            Context appCtx = AppContext.get();
            if (appCtx != null && DriggyConfig.consentBadgeSelfSync()) {
                BadgeSyncClient.syncSelfBadgePrefsOnLoginAsync(appCtx, uid, null);
                if (DriggyConfig.isEarlyUserPromoActive() && !DriggyConfig.isEarlyUserSyncedForUid(uid)) {
                    BadgeSyncClient.claimEarlyUserIfDueAsync(appCtx, uid, null);
                }
            }
            recordProfile(uid, handle, nick);
            return new SeenProfile(uid, handle, nick == null ? "" : nick.trim());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveSelfUidFast() {
        long now = android.os.SystemClock.uptimeMillis();
        String cur = cachedSelfUid;
        if (cur.isEmpty() || (now - lastSelfProbeMs) > 30_000L) {
            lastSelfProbeMs = now;
            readCurrentAccount();
            cur = cachedSelfUid;
            if (cur.isEmpty()) {
                cur = DriggyConfig.lastSelfUid();
                if (!cur.isEmpty()) cachedSelfUid = cur;
            }
        }
        return cur;
    }

    public interface ProfileLookupCallback {
        void onResult(boolean ok, SeenProfile profile, String message);
    }

    public static List<SeenProfile> recentViewedProfiles() {
        synchronized (recentProfiles) {
            List<SeenProfile> list = new ArrayList<SeenProfile>(recentProfiles.values());
            Collections.reverse(list);
            return list;
        }
    }

    public static SeenProfile findCachedProfile(String uid) {
        if (uid == null) return null;
        String clean = uid.trim();
        if (clean.isEmpty()) return null;
        SeenProfile p = recentProfiles.get(clean);
        if (p != null) return p;
        SeenProfile self = readCurrentAccount();
        if (self != null && clean.equals(self.uid)) {
            return self;
        }
        return null;
    }

    public static List<SeenProfile> searchCachedProfiles(String rawQuery) {
        String clean = normalizeLookupToken(rawQuery).toLowerCase(Locale.ROOT);
        List<SeenProfile> all = new ArrayList<SeenProfile>();
        SeenProfile self = readCurrentAccount();
        if (self != null) all.add(self);
        for (SeenProfile sp : recentViewedProfiles()) {
            if (self == null || !self.uid.equals(sp.uid)) {
                all.add(sp);
            }
        }
        if (clean.isEmpty()) return all;

        List<SeenProfile> out = new ArrayList<SeenProfile>();
        for (SeenProfile sp : all) {
            if (sp.uid.toLowerCase(Locale.ROOT).contains(clean)
                    || sp.handle.toLowerCase(Locale.ROOT).contains(clean)
                    || sp.nickname.toLowerCase(Locale.ROOT).contains(clean)) {
                out.add(sp);
            }
        }
        return out;
    }

    public static void lookupProfileAsync(final String rawQuery, final ProfileLookupCallback callback) {
        if (callback == null) return;
        final String token = normalizeLookupToken(rawQuery);
        if (token.isEmpty()) {
            callback.onResult(false, null, "Введите номер аккаунта или @имя");
            return;
        }
        PROFILE_LOOKUP_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean isUid = token.matches("^\\d{4,32}$");
                SeenProfile resolved = lookupViaProfileService(token, isUid);
                if (resolved == null && !isUid) {
                    resolved = lookupViaSearchUserSug(token);
                }
                if (resolved == null) {
                    resolved = lookupExactInCache(token, isUid);
                }
                if (resolved == null && !isUid) {
                    resolved = lookupViaWebProfile(token);
                }
                if (resolved != null && !resolved.uid.isEmpty()) {
                    recordProfile(resolved.uid, resolved.handle, resolved.nickname);
                    String label = !resolved.handle.isEmpty()
                            ? ("@" + resolved.handle + (!resolved.nickname.isEmpty() ? (" · " + resolved.nickname) : ""))
                            : (!resolved.nickname.isEmpty() ? resolved.nickname : ("Номер " + resolved.uid));
                    callback.onResult(true, resolved, "Найден: " + label);
                } else {
                    callback.onResult(
                            false,
                            null,
                            isUid
                                    ? ("Профиль с номером " + token + " не найден в TikTok")
                                    : ("Пользователь @" + token + " не найден")
                    );
                }
            }
        });
    }

    private static String normalizeLookupToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        Matcher urlMatcher = TIKTOK_URL_HANDLE_PATTERN.matcher(s);
        if (urlMatcher.find()) {
            s = urlMatcher.group(1);
        }
        while (s.startsWith("@")) {
            s = s.substring(1).trim();
        }
        int qIdx = s.indexOf('?');
        if (qIdx >= 0) s = s.substring(0, qIdx);
        int slashIdx = s.indexOf('/');
        if (slashIdx >= 0) s = s.substring(0, slashIdx);
        return s.trim();
    }

    private static SeenProfile lookupExactInCache(String token, boolean isUid) {
        SeenProfile self = readCurrentAccount();
        if (self != null) {
            if (isUid ? token.equals(self.uid) : token.equalsIgnoreCase(self.handle)) {
                return self;
            }
        }
        for (SeenProfile sp : recentViewedProfiles()) {
            if (isUid ? token.equals(sp.uid) : token.equalsIgnoreCase(sp.handle)) {
                return sp;
            }
        }
        return null;
    }

    private static SeenProfile lookupViaProfileService(String token, boolean isUid) {
        try {
            Class<?> smClass = Class.forName("com.ss.android.ugc.aweme.framework.services.ServiceManager");
            Object sm = smClass.getMethod("get").invoke(null);
            Class<?> profileIface = Class.forName("com.ss.android.ugc.aweme.profile.IProfileService");
            Object profileSvc = smClass.getMethod("getService", Class.class).invoke(sm, profileIface);
            if (profileSvc == null) return null;

            Method userUrlMethod = null;
            for (Method m : profileSvc.getClass().getMethods()) {
                if ("userUrl".equals(m.getName()) && m.getParameterTypes().length == 5) {
                    userUrlMethod = m;
                    break;
                }
            }
            if (userUrlMethod == null) return null;

            String uidArg = isUid ? token : null;
            String handleArg = isUid ? null : token;
            String urlStr = invokeUserUrlPreferred(userUrlMethod, profileSvc, uidArg, handleArg, isUid);
            if (urlStr == null || urlStr.isEmpty()) {
                return null;
            }

            Method queryUserMethod = profileSvc.getClass().getMethod(
                    "queryUser", String.class, boolean.class, String.class);
            Object userObj = invokeQueryUserSafe(queryUserMethod, profileSvc, urlStr, isUid ? token : "");
            if (!(userObj instanceof User)) {
                return null;
            }
            User u = (User) userObj;
            String uid = u.getUid() != null ? u.getUid().trim() : "";
            if (uid.isEmpty() || "0".equals(uid)) return null;
            String handle = u.getUniqueId() != null ? u.getUniqueId().trim() : (!isUid ? token : "");
            String nick = stripMarkers(u.getNickname());
            return new SeenProfile(uid, handle, nick == null ? "" : nick.trim());
        } catch (Throwable t) {
            Throwable cause = unwrapCause(t);
            Log.w(TAG, "Ошибка поиска профиля через IProfileService: "
                    + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            return null;
        }
    }

    private static Throwable unwrapCause(Throwable t) {
        if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getTargetException() != null) {
            return ((InvocationTargetException) t).getTargetException();
        }
        return t != null ? t : new RuntimeException("unknown");
    }

    private static String invokeUserUrlPreferred(
            Method userUrlMethod,
            Object profileSvc,
            String uidArg,
            String handleArg,
            boolean isUid
    ) {
        try {
            Class<?> sceneClass = userUrlMethod.getParameterTypes()[4];
            if (!sceneClass.isEnum()) {
                Object res = userUrlMethod.invoke(profileSvc, null, uidArg, handleArg, 0, null);
                return res instanceof String ? (String) res : null;
            }
            Object[] constants = sceneClass.getEnumConstants();
            if (constants == null || constants.length == 0) return null;
            String[] preferred = isUid
                    ? new String[]{"OTHER_OLD", "PROFILE_JSB", "UNKNOWN"}
                    : new String[]{"PROFILE_JSB", "OTHER_OLD", "OTHER_PLATFORM", "UNKNOWN"};
            for (String name : preferred) {
                for (Object c : constants) {
                    if (name.equals(String.valueOf(c))) {
                        try {
                            Object res = userUrlMethod.invoke(profileSvc, null, uidArg, handleArg, 0, c);
                            if (res instanceof String && !((String) res).isEmpty()) {
                                return (String) res;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            Object res = userUrlMethod.invoke(profileSvc, null, uidArg, handleArg, 0, constants[0]);
            return res instanceof String ? (String) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeQueryUserSafe(
            Method queryUserMethod,
            Object profileSvc,
            String urlStr,
            String secUidArg
    ) throws Throwable {
        String[] candidates = secUidArg.isEmpty()
                ? new String[]{"", "0"}
                : new String[]{secUidArg, ""};
        Throwable lastErr = null;
        for (String third : candidates) {
            try {
                Object res = queryUserMethod.invoke(profileSvc, urlStr, false, third);
                if (res instanceof User) return res;
            } catch (Throwable t) {
                lastErr = unwrapCause(t);
            }
        }
        if (lastErr != null) throw lastErr;
        return null;
    }

    private static SeenProfile lookupViaSearchUserSug(String handle) {
        if (handle == null || handle.isEmpty()) return null;
        try {
            Class<?> sugApiHolder = Class.forName(
                    "com.ss.android.ugc.aweme.search.pages.sug.core.repo.SearchSugApi");
            Method createMethod = null;
            for (Method m : sugApiHolder.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0
                        && m.getReturnType().getName().endsWith("SearchSugApi$SugApi")) {
                    createMethod = m;
                    break;
                }
            }
            if (createMethod == null) return null;
            createMethod.setAccessible(true);
            Object api = createMethod.invoke(null);
            if (api == null) return null;

            Method fetchMethod = null;
            for (Method m : api.getClass().getMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 8
                        && pt[0] == long.class
                        && pt[1] == Long.class
                        && pt[2] == String.class
                        && pt[3] == String.class
                        && pt[4] == long.class
                        && pt[5] == String.class
                        && pt[6] == Integer.class
                        && pt[7] == String.class) {
                    fetchMethod = m;
                    break;
                }
            }
            if (fetchMethod == null) return null;

            Object call = fetchMethod.invoke(api, 10L, null, handle, "at_user", 10L, "[]", Integer.valueOf(1), null);
            if (call == null) return null;
            Method execMethod = call.getClass().getMethod("execute");
            Object ssResp = execMethod.invoke(call);
            if (ssResp == null) return null;

            Object sugResp = null;
            for (Field f : ssResp.getClass().getFields()) {
                Object v = f.get(ssResp);
                if (v != null && v.getClass().getName().endsWith("SearchUserSugResponse")) {
                    sugResp = v;
                    break;
                }
            }
            if (sugResp == null) return null;

            Field sugListField = sugResp.getClass().getField("sugList");
            Object listObj = sugListField.get(sugResp);
            if (!(listObj instanceof List)) return null;

            SeenProfile exactMatch = null;
            SeenProfile singleCandidate = null;
            int candidateCount = 0;
            for (Object entity : (List<?>) listObj) {
                if (entity == null) continue;
                Object extra = entity.getClass().getField("sugExtraInfo").get(entity);
                if (extra == null) continue;
                String uid = readStringMethod(extra, "getUserId");
                String uname = readStringMethod(extra, "getUsername");
                String nick = stripMarkers(readStringMethod(extra, "getUserNickname"));
                if (uid == null || uid.isEmpty() || "0".equals(uid)) continue;
                recordProfile(uid, uname, nick);
                SeenProfile sp = new SeenProfile(
                        uid,
                        uname != null ? uname : "",
                        nick != null ? nick : ""
                );
                if (uname != null && uname.equalsIgnoreCase(handle)) {
                    exactMatch = sp;
                    break;
                }
                if (uname != null && uname.toLowerCase(Locale.ROOT).startsWith(handle.toLowerCase(Locale.ROOT))) {
                    singleCandidate = sp;
                    candidateCount++;
                }
            }
            return exactMatch != null ? exactMatch : (candidateCount == 1 ? singleCandidate : null);
        } catch (Throwable t) {
            Throwable cause = unwrapCause(t);
            Log.w(TAG, "Ошибка поиска профиля через SearchSugApi: "
                    + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            return null;
        }
    }

    private static String readStringMethod(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method m = findCachedMethod(target.getClass(), methodName);
            Object v = m != null ? m.invoke(target) : null;
            return v instanceof String ? ((String) v).trim() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SeenProfile lookupViaWebProfile(String handle) {
        if (handle == null || handle.isEmpty()) return null;
        try {
            String html = BadgeSyncClient.fetchTikTokWebHtml(handle);
            if (html == null || html.isEmpty()) return null;
            int userInfoIdx = html.indexOf("\"userInfo\"");
            if (userInfoIdx < 0) return null;
            String slice = html.substring(userInfoIdx, Math.min(html.length(), userInfoIdx + 6000));
            Matcher idM = Pattern.compile("\"user\"\\s*:\\s*\\{[^}]*?\"id\"\\s*:\\s*\"(\\d{4,32})\"").matcher(slice);
            if (!idM.find()) return null;
            String uid = idM.group(1);
            String uniqueId = extractJsonGroup(slice, "\"uniqueId\"\\s*:\\s*\"([^\"]+)\"", handle);
            String nickname = extractJsonGroup(slice, "\"nickname\"\\s*:\\s*\"([^\"]*)\"", "");
            return new SeenProfile(uid, uniqueId, unescapeJson(nickname));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractJsonGroup(String text, String regex, String fallback) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : fallback;
    }

    private static String unescapeJson(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        try {
            return new JSONObject("{\"v\":\"" + raw + "\"}").optString("v", raw);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    public static String getDisplayName(Object contact) {
        return readNamedObject(contact, "getDisplayName", false);
    }

    public static String getNickName(Object contact) {
        return readNamedObject(contact, "getNickName", true);
    }

    public static String getContactName(Object contact) {
        return readNamedObject(contact, "getContactName", false);
    }

    public static String getContactNickName(Object contact) {
        return readNamedObject(contact, "getContactNickName", true);
    }

    public static String getRawNickNameForDisplay(Object contact) {
        return readNamedObject(contact, "getRawNickNameForDisplay", false);
    }

    public static String getGenericNickname(Object model) {
        return readNamedObject(model, "getNickname", true);
    }

    public static String getObjectRemarkName(Object model) {
        return readNamedObject(model, "getRemarkName", false);
    }

    private static String resolveObjectUniqueHandle(Object model) {
        String h = readStringMethod(model, "getUniqueId");
        if (h != null && !h.isEmpty()) return h;
        return readStringMethod(model, "getUsername");
    }

    private static String stripBidiAndAt(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u200E' || c == '\u200F'
                    || (c >= '\u202A' && c <= '\u202E')
                    || (c >= '\u2066' && c <= '\u2069')) {
                continue;
            }
            sb.append(c);
        }
        String trimmed = sb.toString().trim();
        while (trimmed.startsWith("@")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed;
    }

    private static String lookupUidByHandle(String raw) {
        String clean = stripBidiAndAt(stripMarkers(raw));
        if (clean.isEmpty()) return null;
        Matcher m = TIKTOK_HANDLE_CANDIDATE_PATTERN.matcher(clean);
        if (!m.matches()) return null;
        String key = m.group(1).toLowerCase(Locale.ROOT);
        String uid = seenHandleToUid.get(key);
        if (uid != null && !uid.isEmpty()) return uid;
        SeenProfile self = readCurrentAccount();
        if (self != null && !self.handle.isEmpty() && self.handle.equalsIgnoreCase(key)) {
            return self.uid;
        }
        return null;
    }

    private static Method findCachedMethod(Class<?> cls, String name) {
        String key = cls.getName() + "#" + name;
        Object cached = methodCache.get(key);
        if (cached == NO_METHOD_SENTINEL) return null;
        if (cached instanceof Method) return (Method) cached;
        try {
            Method m = cls.getMethod(name);
            methodCache.put(key, m);
            return m;
        } catch (Throwable ignored) {
            methodCache.put(key, NO_METHOD_SENTINEL);
            return null;
        }
    }

    private static String resolveUidFromObject(Object model) {
        if (model == null) return null;
        Class<?> cls = model.getClass();
        String[] candidates = {"getUid", "getUserId", "getCurUserId", "getId"};
        for (String methodName : candidates) {
            Method m = findCachedMethod(cls, methodName);
            if (m == null) continue;
            try {
                Object val = m.invoke(model);
                if (val instanceof String) {
                    String s = ((String) val).trim();
                    if (!s.isEmpty() && !"0".equals(s)) return s;
                } else if (val instanceof Number) {
                    long num = ((Number) val).longValue();
                    if (num > 0L) return Long.toString(num);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String readNamedObject(Object model, String methodName, boolean recordSeen) {
        if (model == null) return null;
        String name = null;
        try {
            Method m = findCachedMethod(model.getClass(), methodName);
            if (m == null) return null;
            Object val = m.invoke(model);
            name = val instanceof String ? (String) val : null;
            if (name == null || name.isEmpty()) return name;
            String uid = resolveUidFromObject(model);
            String objHandle = ("getUsername".equals(methodName) || "getUniqueId".equals(methodName))
                    ? name
                    : resolveObjectUniqueHandle(model);
            if (uid == null && objHandle != null) {
                uid = lookupUidByHandle(objHandle);
            }
            if (uid != null && (recordSeen || "getUsername".equals(methodName) || "getUniqueId".equals(methodName))) {
                recordProfile(uid, objHandle, recordSeen ? name : null);
            }
            return decorateName(name, uid);
        } catch (Throwable ignored) {
            return name;
        }
    }

    private static String decorateName(String rawName, String uid) {
        if (rawName == null || rawName.isEmpty()) return rawName;
        String clean = stripMarkers(rawName);
        String cleanUid = uid != null ? uid.trim() : "";
        boolean validUid = !cleanUid.isEmpty() && !"0".equals(cleanUid);
        String result = clean;
        if (validUid && DriggyConfig.badgesEnabled()) {
            Context ctx = AppContext.get();
            List<BadgeDef> assigned = visibleBadgesForUid(ctx, cleanUid);
            if (!assigned.isEmpty()) {
                StringBuilder sb = new StringBuilder(clean.length() + assigned.size() * 5 + 1);
                sb.append(clean);
                for (BadgeDef def : assigned) {
                    sb.append(encodeMarker(def.index));
                }
                result = sb.toString();
                RECENT_DECORATED_BY_TEXT.put(result, cleanUid);
            }
        }
        if (validUid && !clean.isEmpty()) {
            LAST_DECORATED.set(new DecoratedHint(clean, result, cleanUid, SystemClock.uptimeMillis()));
        }
        return result;
    }

    // ------------------- Подстановка ImageSpan в TextView / TuxTextView и живое обновление

    public static void refreshTrackedViews() {
        if (Boolean.TRUE.equals(REFRESHING_LIVE_VIEWS.get())) return;
        try {
            MAIN_HANDLER.removeCallbacks(REFRESH_TRACKED_RUNNABLE);
            if (Looper.myLooper() == Looper.getMainLooper()) {
                refreshTrackedViewsOnUiThread();
            } else {
                MAIN_HANDLER.post(REFRESH_TRACKED_RUNNABLE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshTrackedViewsOnUiThread() {
        if (Boolean.TRUE.equals(REFRESHING_LIVE_VIEWS.get())) return;
        List<Map.Entry<TextView, BoundBadgeMeta>> snapshot;
        synchronized (TRACKED_VIEWS) {
            if (TRACKED_VIEWS.isEmpty()) return;
            snapshot = new ArrayList<Map.Entry<TextView, BoundBadgeMeta>>(TRACKED_VIEWS.entrySet());
        }
        for (Map.Entry<TextView, BoundBadgeMeta> entry : snapshot) {
            TextView tv = entry.getKey();
            BoundBadgeMeta meta = entry.getValue();
            if (tv == null || meta == null) continue;
            if (!tv.isAttachedToWindow()) continue;
            CharSequence currentText = tv.getText();
            if (!matchesBoundPlain(currentText, meta.cleanPlain)) {
                untrackView(tv);
                continue;
            }
            Context viewCtx = tv.getContext() != null ? tv.getContext() : AppContext.get();
            if (viewCtx != null) preload(viewCtx);
            List<BadgeDef> nextBadges = visibleBadgesForUid(viewCtx, meta.uid);
            if (currentMatchesRenderedBadges(currentText, nextBadges)) {
                continue;
            }
            CharSequence rendered = renderForBadges(viewCtx, tv, meta, nextBadges);
            REFRESHING_LIVE_VIEWS.set(Boolean.TRUE);
            try {
                if (meta.bufferType != null) {
                    tv.setText(rendered, meta.bufferType);
                } else {
                    tv.setText(rendered);
                }
                tv.invalidate();
                tv.requestLayout();
            } catch (Throwable ignored) {
            } finally {
                REFRESHING_LIVE_VIEWS.remove();
            }
        }
    }

    public static void setText(TextView view, CharSequence text) {
        if (view == null) return;
        view.setText(processText(view, text, true, TextView.BufferType.NORMAL));
    }

    public static void setText(TextView view, CharSequence text, TextView.BufferType type) {
        if (view == null) return;
        view.setText(processText(view, text, true, type), type);
    }

    public static void append(TextView view, CharSequence text) {
        if (view == null) return;
        view.append(processText(view, text, false, null));
    }

    public static void append(TextView view, CharSequence text, int start, int end) {
        if (view == null) return;
        if (text == null) {
            view.append(null, start, end);
            return;
        }
        int safeStart = Math.max(0, start);
        int safeEnd = Math.min(text.length(), end);
        if (safeStart >= safeEnd) return;
        view.append(processText(view, text.subSequence(safeStart, safeEnd), false, null));
    }

    private static BoundBadgeMeta getTrackedMeta(TextView view) {
        if (view == null) return null;
        synchronized (TRACKED_VIEWS) {
            return TRACKED_VIEWS.get(view);
        }
    }

    private static void trackView(TextView view, BoundBadgeMeta meta) {
        if (view == null || meta == null) return;
        synchronized (TRACKED_VIEWS) {
            TRACKED_VIEWS.put(view, meta);
        }
    }

    private static void untrackView(TextView view) {
        if (view == null) return;
        synchronized (TRACKED_VIEWS) {
            TRACKED_VIEWS.remove(view);
        }
    }

    private static String resolveUidForMarkedText(String rawMarked, String cleanPlain, TextView view) {
        String exact = RECENT_DECORATED_BY_TEXT.get(rawMarked);
        if (exact != null && !exact.isEmpty()) return exact;

        DecoratedHint hint = LAST_DECORATED.get();
        if (hint != null && (SystemClock.uptimeMillis() - hint.uptimeMs) <= 600L
                && !hint.cleanText.isEmpty() && cleanPlain.contains(hint.cleanText)) {
            return hint.uid;
        }

        String matchedKey = null;
        String matchedUid = null;
        synchronized (RECENT_DECORATED_BY_TEXT) {
            for (Map.Entry<String, String> entry : RECENT_DECORATED_BY_TEXT.entrySet()) {
                String key = entry.getKey();
                if (key != null && rawMarked.contains(key)) {
                    if (matchedKey == null || key.length() > matchedKey.length()) {
                        matchedKey = key;
                        matchedUid = entry.getValue();
                    }
                }
            }
        }
        if (matchedUid != null) return matchedUid;

        BoundBadgeMeta prev = getTrackedMeta(view);
        if (prev != null && !prev.uid.isEmpty() && cleanPlain.equals(prev.cleanPlain)) {
            return prev.uid;
        }
        return null;
    }

    private static CharSequence stripDriggySpans(SpannableStringBuilder ssb) {
        CenteredBadgeSpan[] badgeSpans = ssb.getSpans(0, ssb.length(), CenteredBadgeSpan.class);
        for (CenteredBadgeSpan span : badgeSpans) {
            ssb.removeSpan(span);
        }
        BadgeClickableSpan[] clickSpans = ssb.getSpans(0, ssb.length(), BadgeClickableSpan.class);
        for (BadgeClickableSpan span : clickSpans) {
            ssb.removeSpan(span);
        }
        return ssb;
    }

    private static CharSequence copyCleanBase(CharSequence text) {
        if (text instanceof Spanned) {
            return stripDriggySpans(new SpannableStringBuilder(text));
        }
        return text != null ? text.toString() : "";
    }

    private static CharSequence processText(
            TextView view,
            CharSequence text,
            boolean allowBind,
            TextView.BufferType bufferType
    ) {
        if (Boolean.TRUE.equals(REFRESHING_LIVE_VIEWS.get())) {
            return text;
        }
        if (view instanceof EditText) {
            installInputSanitizer(view);
            if (text == null) return null;
            String raw = text.toString();
            String stripped = stripMarkers(raw);
            return stripped.equals(raw) ? text : stripped;
        }
        if (text == null) {
            if (allowBind && view != null) untrackView(view);
            return null;
        }
        String raw = text.toString();
        boolean hasMarker = raw.indexOf(MARKER_HEAD) >= 0;
        if (!hasMarker && !allowBind) {
            return text;
        }

        Context ctx = view != null ? view.getContext() : AppContext.get();
        if (!hasMarker) {
            BoundBadgeMeta existing = getTrackedMeta(view);
            DecoratedHint hint = LAST_DECORATED.get();
            String matchedUid = null;
            if (hint != null && (SystemClock.uptimeMillis() - hint.uptimeMs) <= 350L
                    && raw.equals(hint.cleanText)) {
                matchedUid = hint.uid;
                LAST_DECORATED.remove();
            } else if (existing != null && raw.equals(existing.cleanPlain)) {
                matchedUid = existing.uid;
            }
            if (matchedUid == null || matchedUid.isEmpty()) {
                untrackView(view);
                return text;
            }
            if (ctx != null) preload(ctx);
            int offset = existing != null && raw.equals(existing.cleanPlain)
                    ? existing.insertOffset
                    : raw.length();
            BoundBadgeMeta meta = new BoundBadgeMeta(
                    matchedUid,
                    copyCleanBase(text),
                    raw,
                    offset,
                    bufferType
            );
            trackView(view, meta);
            List<BadgeDef> live = visibleBadgesForUid(ctx, matchedUid);
            return live.isEmpty() ? text : renderForBadges(ctx, view, meta, live);
        }

        if (ctx != null) preload(ctx);
        List<BadgeDef> catalog = state.list;
        try {
            SpannableStringBuilder cleanBuilder = new SpannableStringBuilder(text);
            List<Integer> decodedIndices = new ArrayList<Integer>(4);
            int firstInsertOffset = -1;
            int i = 0;
            while (i < cleanBuilder.length()) {
                if (cleanBuilder.charAt(i) == MARKER_HEAD) {
                    int idx = decodeMarker(cleanBuilder, i);
                    if (idx >= 0) {
                        if (firstInsertOffset < 0) firstInsertOffset = i;
                        decodedIndices.add(Integer.valueOf(idx));
                        cleanBuilder.delete(i, i + 5);
                        continue;
                    } else if (idx == -1) {
                        cleanBuilder.delete(i, Math.min(i + 5, cleanBuilder.length()));
                        continue;
                    } else {
                        cleanBuilder.delete(i, i + 1);
                        continue;
                    }
                }
                i++;
            }

            String cleanPlain = cleanBuilder.toString();
            CharSequence cleanBase = (text instanceof Spanned) ? stripDriggySpans(cleanBuilder) : cleanPlain;
            int insertOffset = firstInsertOffset >= 0
                    ? Math.min(firstInsertOffset, cleanPlain.length())
                    : cleanPlain.length();

            if (allowBind) {
                String boundUid = resolveUidForMarkedText(raw, cleanPlain, view);
                if (boundUid != null && !boundUid.isEmpty()) {
                    DecoratedHint hint = LAST_DECORATED.get();
                    if (hint != null && !hint.cleanText.isEmpty() && cleanPlain.contains(hint.cleanText)) {
                        LAST_DECORATED.remove();
                    }
                    BoundBadgeMeta meta = new BoundBadgeMeta(
                            boundUid,
                            cleanBase,
                            cleanPlain,
                            insertOffset,
                            bufferType
                    );
                    trackView(view, meta);
                    return renderForBadges(ctx, view, meta, visibleBadgesForUid(ctx, boundUid));
                }
                untrackView(view);
            }

            List<BadgeDef> decodedBadges = Collections.emptyList();
            if (DriggyConfig.badgesEnabled() && !decodedIndices.isEmpty()) {
                decodedBadges = new ArrayList<BadgeDef>(decodedIndices.size());
                for (Integer idxObj : decodedIndices) {
                    int idx = idxObj.intValue();
                    if (idx >= 0 && idx < catalog.size()) {
                        decodedBadges.add(catalog.get(idx));
                    }
                }
            }
            BoundBadgeMeta fallbackMeta = new BoundBadgeMeta("", cleanBase, cleanPlain, insertOffset, bufferType);
            return renderForBadges(ctx, view, fallbackMeta, decodedBadges);
        } catch (Throwable ignored) {
            return stripMarkers(raw);
        }
    }

    private static CharSequence renderForBadges(
            Context ctx,
            TextView view,
            BoundBadgeMeta meta,
            List<BadgeDef> badges
    ) {
        if (badges == null || badges.isEmpty()) {
            return meta.cleanBase instanceof Spanned
                    ? new SpannableStringBuilder(meta.cleanBase)
                    : meta.cleanPlain;
        }
        SpannableStringBuilder builder = new SpannableStringBuilder(meta.cleanBase);
        int insertAt = Math.max(0, Math.min(meta.insertOffset, builder.length()));
        for (int idx = 0; idx < badges.size(); idx++) {
            BadgeDef badge = badges.get(idx);
            int pos = insertAt + idx;
            // Используем непробельный Object Replacement Character (\uFFFC), чтобы StaticLayout
            // не поглощал первый значок как замыкающий пробел при переносе строки.
            builder.insert(pos, "\uFFFC");
            appendBadgeSpan(ctx, view, builder, pos, badge, idx > 0);
        }
        attachBadgeTapHelper(view);
        return builder;
    }

    private static boolean matchesBoundPlain(CharSequence currentText, String cleanPlain) {
        if (currentText == null || cleanPlain == null) return false;
        String raw = currentText.toString();
        if (!(currentText instanceof Spanned)) {
            return stripMarkers(raw).equals(cleanPlain);
        }
        Spanned spanned = (Spanned) currentText;
        CenteredBadgeSpan[] badgeSpans = spanned.getSpans(0, spanned.length(), CenteredBadgeSpan.class);
        if (badgeSpans == null || badgeSpans.length == 0) {
            return stripMarkers(raw).equals(cleanPlain);
        }
        StringBuilder withoutBadges = new StringBuilder(raw.length());
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            boolean coveredByBadge = false;
            for (CenteredBadgeSpan span : badgeSpans) {
                int s = spanned.getSpanStart(span);
                int e = spanned.getSpanEnd(span);
                if (i >= s && i < e) {
                    coveredByBadge = true;
                    break;
                }
            }
            if (!coveredByBadge) {
                withoutBadges.append(raw.charAt(i));
            }
        }
        return stripMarkers(withoutBadges.toString()).equals(cleanPlain);
    }

    private static boolean currentMatchesRenderedBadges(CharSequence currentText, List<BadgeDef> nextBadges) {
        int targetCount = nextBadges != null ? nextBadges.size() : 0;
        if (!(currentText instanceof Spanned)) {
            return targetCount == 0 && (currentText == null || currentText.toString().indexOf(MARKER_HEAD) < 0);
        }
        final Spanned spanned = (Spanned) currentText;
        CenteredBadgeSpan[] spans = spanned.getSpans(0, spanned.length(), CenteredBadgeSpan.class);
        int currentCount = spans != null ? spans.length : 0;
        if (currentCount != targetCount) return false;
        if (currentCount == 0) {
            return currentText.toString().indexOf(MARKER_HEAD) < 0;
        }
        // Сортируем по позиции в тексте на случай произвольного порядка getSpans на старых версиях ART.
        if (currentCount > 1) {
            java.util.Arrays.sort(spans, new java.util.Comparator<CenteredBadgeSpan>() {
                @Override
                public int compare(CenteredBadgeSpan a, CenteredBadgeSpan b) {
                    return Integer.compare(spanned.getSpanStart(a), spanned.getSpanStart(b));
                }
            });
        }
        for (int i = 0; i < currentCount; i++) {
            if (spans[i].badge == null || !spans[i].badge.id.equals(nextBadges.get(i).id)) {
                return false;
            }
        }
        return true;
    }

    private static void appendBadgeSpan(
            Context ctx,
            TextView view,
            SpannableStringBuilder builder,
            int spanStart,
            final BadgeDef badge,
            boolean adjacentToPrevBadge
    ) {
        Context safeCtx = ctx != null ? ctx : AppContext.get();
        Bitmap bitmap = loadBadgeBitmap(safeCtx, badge, 128);
        Drawable drawable = createBadgeDrawable(safeCtx, view, badge, bitmap);
        int spanEnd = spanStart + 1;
        builder.setSpan(
                new CenteredBadgeSpan(badge, drawable, bitmap, adjacentToPrevBadge),
                spanStart,
                spanEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        );
        builder.setSpan(new BadgeClickableSpan(badge), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static final class BadgeClickableSpan extends ClickableSpan {
        private final BadgeDef badge;

        BadgeClickableSpan(BadgeDef badge) {
            this.badge = badge;
        }

        @Override
        public void onClick(View widget) {
            DriggyUiTheme.showBadgeDetailsDialog(widget.getContext(), badge);
        }
    }

    private static void installInputSanitizer(final TextView editText) {
        if (Boolean.TRUE.equals(editText.getTag(WATCH_TAG))) return;
        editText.setTag(WATCH_TAG, Boolean.TRUE);
        editText.addTextChangedListener(new TextWatcher() {
            private boolean busy;
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (busy || s == null) return;
                String raw = s.toString();
                if (raw.indexOf(MARKER_HEAD) < 0) return;
                String cleaned = stripMarkers(raw);
                if (!cleaned.equals(raw)) {
                    busy = true;
                    s.replace(0, s.length(), cleaned);
                    busy = false;
                }
            }
        });
    }

    private static void attachBadgeTapHelper(final TextView view) {
        if (Boolean.TRUE.equals(view.getTag(WATCH_TAG))) return;
        view.setTag(WATCH_TAG, Boolean.TRUE);
        view.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private boolean armed;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (!(v instanceof TextView)) return false;
                TextView tv = (TextView) v;
                CharSequence cs = tv.getText();
                if (!(cs instanceof Spanned)) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = ev.getX();
                        startY = ev.getY();
                        armed = hitTestSpan(tv, (Spanned) cs, ev) != null;
                        return armed;
                    case MotionEvent.ACTION_UP:
                        if (!armed) return false;
                        armed = false;
                        if (Math.hypot(ev.getX() - startX, ev.getY() - startY) < 24.0) {
                            ClickableSpan target = hitTestSpan(tv, (Spanned) cs, ev);
                            if (target != null) {
                                target.onClick(tv);
                                return true;
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        armed = false;
                        return false;
                    default:
                        return armed;
                }
            }
        });
    }

    private static ClickableSpan hitTestSpan(TextView tv, Spanned spanned, MotionEvent event) {
        Layout layout = tv.getLayout();
        if (layout == null) return null;
        int lineY = Math.round(event.getY()) - tv.getTotalPaddingTop() + tv.getScrollY();
        if (lineY < 0 || lineY > layout.getHeight()) return null;
        int line = layout.getLineForVertical(lineY);
        float textX = event.getX() - tv.getTotalPaddingLeft() + tv.getScrollX();
        int charOffset = layout.getOffsetForHorizontal(line, textX);
        ClickableSpan[] exact = spanned.getSpans(charOffset, Math.min(spanned.length(), charOffset + 1), ClickableSpan.class);
        if (exact.length > 0) return exact[0];
        int rangeStart = Math.max(0, charOffset - 1);
        int rangeEnd = Math.min(spanned.length(), charOffset + 1);
        ClickableSpan[] hits = spanned.getSpans(rangeStart, rangeEnd, ClickableSpan.class);
        return hits.length > 0 ? hits[0] : null;
    }

    private static Drawable createBadgeDrawable(Context context, TextView tv, BadgeDef badge, Bitmap preloaded) {
        int sizePx = tv != null ? Math.max(20, Math.round(tv.getTextSize() * 0.98f)) : 36;
        Bitmap icon = preloaded != null ? preloaded : loadBadgeBitmap(context, badge, 128);
        android.content.res.Resources res = context != null ? context.getResources() : null;
        BitmapDrawable bd = new BitmapDrawable(res, icon);
        bd.setBounds(0, 0, sizePx, sizePx);
        return bd;
    }

    static Bitmap loadBadgeBitmap(Context context, BadgeDef badge, int sizePx) {
        String iconKey = normalizeAssetIconPath(badge.iconName);
        if (!iconKey.isEmpty() && context != null) {
            synchronized (iconCache) {
                Bitmap cached = iconCache.get(iconKey);
                if (cached != null) return cached;
            }
            Bitmap decoded = decodeAssetIcon(context, iconKey);
            if (decoded != null) {
                synchronized (iconCache) {
                    iconCache.put(iconKey, decoded);
                }
                return decoded;
            }
        }
        return renderVectorEmblem(sizePx, badge.iconName, badge.color);
    }

    private static String normalizeAssetIconPath(String rawIcon) {
        if (rawIcon == null) return "";
        String clean = rawIcon.trim();
        if (clean.isEmpty()) return "";
        if (clean.startsWith("assets/")) clean = clean.substring("assets/".length());
        if (!clean.contains("/") && !clean.endsWith(".png")) {
            return "driggy_badges/" + clean + ".png";
        }
        if (!clean.contains("/") && clean.endsWith(".png")) {
            return "driggy_badges/" + clean;
        }
        return clean;
    }

    private static Bitmap decodeAssetIcon(Context context, String normalizedPath) {
        try (InputStream is = context.getAssets().open(normalizedPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeStream(is, null, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap renderVectorEmblem(int size, String iconName, int color) {
        int s = Math.max(64, size);
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(color);
        float pad = s * 0.06f;
        float corner = s * 0.25f;
        c.drawRoundRect(pad, pad, s - pad, s - pad, corner, corner, bg);

        Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        DriggyUiTheme.IconKind kind = DriggyUiTheme.IconKind.SHIELD;
        if ("developer".equals(iconName)) kind = DriggyUiTheme.IconKind.CODE;
        else if ("early_user".equals(iconName)) kind = DriggyUiTheme.IconKind.STAR;
        else if ("tester".equals(iconName)) kind = DriggyUiTheme.IconKind.KEY;
        DriggyUiTheme.drawIconGlyph(c, kind, s / 2f, s / 2f, s * 0.28f, 0xFFFFFFFF, glyphPaint);
        return bmp;
    }

    // ------------------- Base-4 zero-width кодирование и SHA-256

    static String sha256Hex(String input) {
        if (input == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String encodeMarker(int index) {
        int v = (index ^ MARKER_XOR) & 0xFF;
        char[] buf = new char[5];
        buf[0] = MARKER_HEAD;
        buf[1] = DIGITS[(v >>> 6) & 3];
        buf[2] = DIGITS[(v >>> 4) & 3];
        buf[3] = DIGITS[(v >>> 2) & 3];
        buf[4] = DIGITS[v & 3];
        return new String(buf);
    }

    private static int decodeMarker(CharSequence cs, int pos) {
        if (pos + 4 >= cs.length()) return -2;
        int d0 = digitOf(cs.charAt(pos + 1));
        int d1 = digitOf(cs.charAt(pos + 2));
        int d2 = digitOf(cs.charAt(pos + 3));
        int d3 = digitOf(cs.charAt(pos + 4));
        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) return -1;
        return (((d0 << 6) | (d1 << 4) | (d2 << 2) | d3) ^ MARKER_XOR) & 0xFF;
    }

    private static int digitOf(char c) {
        for (int i = 0; i < DIGITS.length; i++) {
            if (DIGITS[i] == c) return i;
        }
        return -1;
    }

    public static String stripMarkers(String input) {
        if (input == null || input.indexOf(MARKER_HEAD) < 0) return input;
        StringBuilder sb = new StringBuilder(input.length());
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == MARKER_HEAD) {
                if (i + 4 < input.length() && digitOf(input.charAt(i + 1)) >= 0) {
                    i += 5;
                } else {
                    i++;
                }
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String localizedField(JSONObject obj, String field, String fallback) {
        String lang = Locale.getDefault().getLanguage();
        String localized = obj.optString(field + "_" + lang, "");
        if (!localized.isEmpty()) return localized;
        String base = obj.optString(field, "");
        return base.isEmpty() ? fallback : base;
    }

    private static String firstNonEmpty(String a, String b, String fallback) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        return fallback;
    }

    static int defaultColorForIcon(String icon) {
        if ("tester".equals(icon)) return 0xFF6750A4;
        if ("developer".equals(icon)) return 0xFF0B57D0;
        if ("supporter".equals(icon)) return 0xFFB3261E;
        if ("early_user".equals(icon)) return 0xFF146C2E;
        return DriggyConfig.DEFAULT_ACCENT;
    }

    private static int parseColor(String hex, int fallback) {
        if (hex == null || hex.trim().isEmpty()) return fallback;
        try {
            return 0xFF000000 | Integer.parseInt(hex.replace("#", "").trim(), 16);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String readAssetText(Context context, String name) {
        try (InputStream is = context.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class CenteredBadgeSpan extends ImageSpan {
        final BadgeDef badge;
        private final Bitmap bitmap;
        private final boolean adjacentToPrevBadge;
        private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF dstRect = new RectF();
        private int lastComputedBoxPx;

        CenteredBadgeSpan(BadgeDef badge, Drawable drawable, Bitmap bitmap, boolean adjacentToPrevBadge) {
            super(drawable, ALIGN_BASELINE);
            this.badge = badge;
            this.bitmap = bitmap;
            this.adjacentToPrevBadge = adjacentToPrevBadge;
        }

        private float resolveTextSize(Paint paint) {
            if (paint != null && paint.getTextSize() > 1f) {
                return paint.getTextSize();
            }
            Drawable d = getDrawable();
            return (d != null && d.getBounds().height() > 0) ? d.getBounds().height() : 36f;
        }

        private int computeBoxPx(float textSize) {
            return Math.max(18, Math.round(textSize * 0.98f));
        }

        private int computeLeadGapPx(float textSize) {
            float ratio = adjacentToPrevBadge ? 0.08f : 0.18f;
            return Math.max(adjacentToPrevBadge ? 2 : 3, Math.round(textSize * ratio));
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            float textSize = resolveTextSize(paint);
            int boxPx = computeBoxPx(textSize);
            lastComputedBoxPx = boxPx;
            int leadGapPx = computeLeadGapPx(textSize);
            if (fm != null && paint != null) {
                Paint.FontMetricsInt pfm = paint.getFontMetricsInt();
                fm.ascent = pfm.ascent;
                fm.descent = pfm.descent;
                fm.top = pfm.top;
                fm.bottom = pfm.bottom;
            }
            return boxPx + leadGapPx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            float textSize = resolveTextSize(paint);
            int boxPx = lastComputedBoxPx > 0 ? lastComputedBoxPx : computeBoxPx(textSize);
            int leadGapPx = computeLeadGapPx(textSize);
            float centerY;
            if (paint != null) {
                Paint.FontMetrics pfm = paint.getFontMetrics();
                centerY = y + (pfm.ascent + pfm.descent) * 0.50f;
                bitmapPaint.setAlpha(paint.getAlpha());
            } else {
                centerY = (top + bottom) * 0.5f;
                bitmapPaint.setAlpha(255);
            }
            float left = x + leadGapPx;
            float topPx = centerY - boxPx * 0.5f;
            if (bitmap != null && !bitmap.isRecycled()) {
                dstRect.set(left, topPx, left + boxPx, topPx + boxPx);
                canvas.drawBitmap(bitmap, null, dstRect, bitmapPaint);
            } else {
                Drawable d = getDrawable();
                if (d == null) return;
                d.setBounds(0, 0, boxPx, boxPx);
                canvas.save();
                canvas.translate(left, topPx);
                d.draw(canvas);
                canvas.restore();
            }
        }
    }
}
