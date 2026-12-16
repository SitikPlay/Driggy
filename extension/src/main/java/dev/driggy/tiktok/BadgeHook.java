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
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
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

import com.ss.android.ugc.aweme.profile.model.User;
import com.ss.android.ugc.profile.platform.base.data.UserProfileInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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

    private static final class SnapshotState {
        final List<BadgeDef> list;
        final Map<String, List<BadgeDef>> byUidHash;

        SnapshotState(List<BadgeDef> list, Map<String, List<BadgeDef>> byUidHash) {
            this.list = list;
            this.byUidHash = byUidHash;
        }
    }

    private static volatile SnapshotState state = new SnapshotState(
            Collections.<BadgeDef>emptyList(),
            Collections.<String, List<BadgeDef>>emptyMap()
    );
    private static volatile boolean loaded;
    private static volatile String cachedSelfUid = "";
    private static volatile long lastSelfProbeMs;
    private static final Map<String, Bitmap> iconCache = new HashMap<String, Bitmap>();
    private static final ConcurrentHashMap<String, Object> methodCache =
            new ConcurrentHashMap<String, Object>();
    private static final Map<String, SeenProfile> recentProfiles = Collections.synchronizedMap(
            new LinkedHashMap<String, SeenProfile>(24, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SeenProfile> eldest) {
                    return size() > 16;
                }
            }
    );

    private BadgeHook() {}

    public static void preload(Context context) {
        if (cachedSelfUid.isEmpty()) {
            String remembered = DriggyConfig.lastSelfUid();
            if (!remembered.isEmpty()) {
                cachedSelfUid = remembered;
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
            BadgeSyncClient.clearStaleCache(context);
            cacheTs = 0L;
        }

        SnapshotState cacheState = null;
        if (cacheTs == 0L || cacheTs > apkUpdatedAt) {
            try {
                String cachedJson = BadgeSyncClient.readCachedSnapshot(context);
                if (cachedJson != null && !cachedJson.trim().isEmpty()) {
                    cacheState = parseSnapshotJson(cachedJson);
                }
            } catch (Throwable ignored) {
            }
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
                    + " ownersKeys=" + next.byUidHash.size());
        }
        loaded = true;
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
                Collections.unmodifiableMap(mergedOwners)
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

            return new SnapshotState(
                    Collections.unmodifiableList(parsedList),
                    Collections.unmodifiableMap(uidHashMap)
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
        List<BadgeDef> matched = state.byUidHash.get(sha256Hex(uid.trim()));
        return matched != null ? Collections.unmodifiableList(matched) : Collections.<BadgeDef>emptyList();
    }

    public static List<BadgeDef> visibleBadgesForUid(Context context, String uid) {
        List<BadgeDef> assigned = badgesForUid(context, uid);
        if (assigned.isEmpty() || !DriggyConfig.badgesEnabled()) {
            return Collections.emptyList();
        }
        String cleanUid = uid.trim();
        String selfUid = resolveSelfUidFast();
        if (selfUid.isEmpty() || !cleanUid.equals(selfUid)) {
            return assigned;
        }
        Set<String> hidden = DriggyConfig.hiddenBadgeIds();
        String primaryId = DriggyConfig.primaryBadgeId();
        List<BadgeDef> visible = new ArrayList<BadgeDef>(assigned.size());
        BadgeDef primaryDef = null;
        for (BadgeDef def : assigned) {
            if (hidden.contains(def.id)) continue;
            if (!primaryId.isEmpty() && primaryId.equals(def.id)) {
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
            recordProfile(uid, null, raw);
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
        String handle = uniqueId != null ? uniqueId.trim() : "";
        SeenProfile prev = recentProfiles.get(cleanUid);
        if (handle.isEmpty() && prev != null && prev.handle != null) {
            handle = prev.handle;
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

    public static List<SeenProfile> recentViewedProfiles() {
        synchronized (recentProfiles) {
            List<SeenProfile> list = new ArrayList<SeenProfile>(recentProfiles.values());
            Collections.reverse(list);
            return list;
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
            if (recordSeen && uid != null) {
                recordProfile(uid, null, name);
            }
            return decorateName(name, uid);
        } catch (Throwable ignored) {
            return name;
        }
    }

    private static String decorateName(String rawName, String uid) {
        if (rawName == null || rawName.isEmpty()) return rawName;
        String clean = stripMarkers(rawName);
        if (!DriggyConfig.badgesEnabled() || uid == null || uid.trim().isEmpty()) {
            return clean;
        }
        Context ctx = AppContext.get();
        List<BadgeDef> assigned = visibleBadgesForUid(ctx, uid);
        if (assigned.isEmpty()) {
            return clean;
        }
        StringBuilder sb = new StringBuilder(clean.length() + assigned.size() * 5 + 1);
        sb.append(clean);
        for (BadgeDef def : assigned) {
            sb.append(encodeMarker(def.index));
        }
        return sb.toString();
    }

    // ------------------- Подстановка ImageSpan в TextView / TuxTextView

    public static void setText(TextView view, CharSequence text) {
        if (view == null) return;
        view.setText(processText(view, text));
    }

    public static void setText(TextView view, CharSequence text, TextView.BufferType type) {
        if (view == null) return;
        view.setText(processText(view, text), type);
    }

    private static CharSequence processText(TextView view, CharSequence text) {
        if (view instanceof EditText) {
            installInputSanitizer(view);
            if (text == null) return null;
            String raw = text.toString();
            String stripped = stripMarkers(raw);
            return stripped.equals(raw) ? text : stripped;
        }
        if (text == null || text.length() < 5) return text;
        String raw = text.toString();
        if (raw.indexOf(MARKER_HEAD) < 0) return text;

        Context ctx = view.getContext();
        if (ctx != null) preload(ctx);
        List<BadgeDef> catalog = state.list;

        try {
            SpannableStringBuilder builder = new SpannableStringBuilder(text);
            boolean modified = false;
            int i = 0;
            while (i <= builder.length() - 5) {
                if (builder.charAt(i) == MARKER_HEAD) {
                    int idx = decodeMarker(builder, i);
                    if (idx >= 0 && idx < catalog.size() && DriggyConfig.badgesEnabled()) {
                        final BadgeDef badge = catalog.get(idx);
                        // Используем непробельный Object Replacement Character (\uFFFC), чтобы StaticLayout
                        // не поглощал первый значок как замыкающий пробел при переносе строки.
                        builder.replace(i, i + 5, "\uFFFC");
                        int spanStart = i;
                        int spanEnd = i + 1;
                        Drawable drawable = createBadgeDrawable(ctx, view, badge);
                        int gapPx = Math.max(3, Math.round(drawable.getBounds().width() * 0.22f));
                        builder.setSpan(new CenteredBadgeSpan(drawable, gapPx), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        builder.setSpan(new ClickableSpan() {
                            @Override
                            public void onClick(View widget) {
                                DriggyMd3.showBadgeDetailsDialog(widget.getContext(), badge);
                            }
                        }, spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        attachBadgeTapHelper(view);
                        modified = true;
                        i += 1;
                        continue;
                    } else if (idx >= -1) {
                        builder.delete(i, Math.min(i + (idx == -2 ? 1 : 5), builder.length()));
                        modified = true;
                        continue;
                    }
                }
                i++;
            }
            return modified ? builder : text;
        } catch (Throwable ignored) {
            return stripMarkers(raw);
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

    private static Drawable createBadgeDrawable(Context context, TextView tv, BadgeDef badge) {
        int sizePx = Math.max(22, Math.round(tv.getTextSize() * 0.92f));
        Bitmap icon = loadBadgeBitmap(context, badge, sizePx);
        BitmapDrawable bd = new BitmapDrawable(context.getResources(), icon);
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
        DriggyMd3.GlyphKind kind = DriggyMd3.GlyphKind.SHIELD;
        if ("developer".equals(iconName)) kind = DriggyMd3.GlyphKind.CODE;
        else if ("early_user".equals(iconName)) kind = DriggyMd3.GlyphKind.STAR;
        else if ("tester".equals(iconName)) kind = DriggyMd3.GlyphKind.KEY;
        DriggyMd3.drawGlyph(c, kind, s / 2f, s / 2f, s * 0.28f, 0xFFFFFFFF, glyphPaint);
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
        private final int leadGapPx;

        CenteredBadgeSpan(Drawable drawable, int leadGapPx) {
            super(drawable, ALIGN_BASELINE);
            this.leadGapPx = leadGapPx;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            Drawable d = getDrawable();
            if (d == null) return 0;
            Rect bounds = d.getBounds();
            if (fm != null && paint != null) {
                Paint.FontMetricsInt pfm = paint.getFontMetricsInt();
                fm.ascent = pfm.ascent;
                fm.descent = pfm.descent;
                fm.top = pfm.top;
                fm.bottom = pfm.bottom;
            }
            return bounds.width() + leadGapPx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            Drawable d = getDrawable();
            if (d == null) return;
            Rect bounds = d.getBounds();
            float lineMid = (top + bottom) * 0.5f;
            float offsetY = lineMid - bounds.height() * 0.5f;
            canvas.save();
            canvas.translate(x + leadGapPx, offsetY);
            d.draw(canvas);
            canvas.restore();
        }
    }
}
