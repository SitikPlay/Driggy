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
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Локальная конфигурация всех функций Driggy внутри TikTok.
 *
 * Все настройки хранятся локально в {@code SharedPreferences("driggy_prefs", MODE_PRIVATE)},
 * с опциональной первичной загрузкой из {@code driggy.properties} в папке приложения.
 * Никаких сетевых запросов и сторонних серверов.
 */
public final class DriggyConfig {

    private static final String PREFS_NAME = "driggy_prefs";
    private static final String FILE_CONFIG = "driggy.properties";

    public static final int ACCENT_MODE_CUSTOM = 0;
    public static final int ACCENT_MODE_MATERIAL_YOU = 1;
    public static final int THEME_BASE = 0;
    public static final int THEME_MATERIAL_YOU = 1;
    public static final int DEFAULT_ACCENT = 0xFF1BBF7E;

    // Встроенный адрес Driggy API (строго через relay-proxy, без секретов и ключей в APK)
    public static final String GITHUB_REPO = "SitikPlay/Driggy";
    public static final String DRIGGY_RELEASE_VERSION = "48.3.3";
    public static final String FONT_STANDARD = "standard";
    public static final String FONT_SERIF = "serif";
    public static final String FONT_CONDENSED = "condensed";
    public static final String FONT_MONO = "mono";
    public static final String FONT_CUSTOM = "custom";
    public static final String DEFAULT_BADGE_API_URL = "https://driggy-api.vercel.app";
    private static final String BLOCKED_DIRECT_NEON_HOST = "aws.neon.tech";
    // 2027-01-01T00:00:00+03:00 (2026-12-31T21:00:00Z)
    public static final long EARLY_USER_PROMO_DEADLINE_MS = 1798750800000L;
    private static volatile String stickyWorkingApiUrl = "";
    public static final int DEFAULT_BADGE_SYNC_MINUTES = 30;

    // Ключи настроек
    public static final String KEY_INITIALIZED = "driggy_initialized_v1";
    public static final String KEY_ONBOARDING_COMPLETED = "onboarding_completed_v1";
    public static final String KEY_REGION_ENABLED = "region_enabled";
    public static final String KEY_REGION_COUNTRY = "region_country";
    public static final String KEY_GOOGLE_AUTH_FALLBACK = "google_auth_fallback";
    public static final String KEY_BADGE_API_URL = "badge_api_url";
    public static final String KEY_BADGE_SYNC_MINUTES = "badge_sync_minutes";
    public static final String KEY_BADGES_ENABLED = "badges_enabled";
    public static final String KEY_PRIMARY_BADGE = "primary_badge_id";
    public static final String KEY_HIDDEN_BADGES = "hidden_badge_ids";
    private static final String KEY_BADGE_PREFS_LOCAL_TS = "badge_prefs_local_ts";
    private static final String KEY_BADGE_PREFS_DIRTY = "badge_prefs_dirty";
    private static final String KEY_BADGE_PREFS_OWNER_UID = "badge_prefs_owner_uid";
    public static final String KEY_LAST_SELF_UID = "last_self_uid";
    private static final String KEY_EARLY_USER_UNLOCKED_UIDS = "early_user_unlocked_uids";
    private static final String KEY_EARLY_USER_SYNCED_UIDS = "early_user_synced_uids";
    public static final String KEY_ADMIN_SECRET = "admin_api_secret";
    public static final String KEY_UI_THEME_MODE = "ui_theme_mode";
    public static final String KEY_AMOLED_DARK = "amoled_dark";
    public static final String KEY_ACCENT_MODE = "accent_mode";
    public static final String KEY_ACCENT_COLOR = "accent_color";
    public static final String KEY_FONT_PRESET = "ui_font_preset";
    public static final String KEY_CUSTOM_FONT_PATH = "ui_custom_font_path";
    public static final String KEY_CUSTOM_FONT_NAME = "ui_custom_font_name";
    public static final String KEY_FAVORITE_SETTINGS = "favorite_setting_ids";
    public static final String KEY_LAST_SEEN_CHANGELOG_VERSION = "last_seen_changelog_version";
    public static final String KEY_LOADING_SHAPES = "loading_shapes";
    public static final String KEY_DISGUISE_TIKTOK = "disguise_as_tiktok";

    public static final String KEY_NO_WATERMARK = "no_watermark";
    public static final String KEY_ALWAYS_SAVE = "always_save";
    public static final String KEY_ALWAYS_SEEKBAR = "always_seekbar";
    public static final String KEY_SPEED_LOCK = "speed_lock";
    public static final String KEY_SPEED_CANCEL_LEVEL = "speed_cancel_level";
    public static final String KEY_ANTI_DOUBLE_LIKE = "anti_double_like";
    public static final String KEY_MUTE_ON_START = "mute_on_start";

    public static final String KEY_HIDE_ADS = "hide_ads";
    public static final String KEY_HIDE_SHORT_CLIPS = "hide_short_clips";
    public static final String KEY_HIDE_REPOSTS = "hide_reposts";
    public static final String KEY_HIDE_AUTO_DUB = "hide_auto_dub";
    public static final String KEY_HIDE_LIVE = "hide_live";
    public static final String KEY_HIDE_TOP_LIVE = "hide_top_live_button";
    public static final String KEY_HIDE_PHOTOS = "hide_photos";
    public static final String KEY_HIDE_SHOP = "hide_shop_commerce";
    public static final String KEY_HIDE_AI_CONTENT = "hide_ai_content";

    public static final String KEY_HIDE_PAUSE_SEARCH = "hide_pause_search";
    public static final String KEY_CLEAN_SHARE_LINKS = "clean_share_links";
    public static final String KEY_COPY_COMMENTS = "copy_comments";
    public static final String KEY_COMMENT_REPOST = "comment_repost";
    public static final String KEY_REPORT_AD_SHARE = "report_ad_share";
    public static final String KEY_AD_DATASET_CONTRIBUTE = "ad_dataset_contribute";
    public static final String KEY_VIDEO_CHAPTERS = "video_chapters";
    public static final String KEY_CHAPTERS_EDITOR_ENABLED = "chapters_editor_enabled";
    public static final String KEY_RUSSIAN_VOICE_SEARCH = "russian_voice_search";
    public static final String KEY_TIKTOK_NEW_EMOJIS = "tiktok_new_emojis";
    public static final String KEY_FOCUS_LIMIT_MIN = "focus_limit_min";

    public static final String KEY_CONSENT_VOICE_SEARCH = "consent_voice_search_v1";
    public static final String KEY_CONSENT_AD_REPORT = "consent_ad_report_v1";
    public static final String KEY_CONSENT_CHAPTERS_CREATE = "consent_chapters_create_v1";
    public static final String KEY_CONSENT_BADGE_SELF_SYNC = "consent_badge_self_sync_v1";

    private static final String KEY_UPDATE_LAST_CHECK_MS = "update_last_check_ms";
    private static final String KEY_UPDATE_DISMISSED_TAG = "update_dismissed_tag";

    private static final String KEY_SKIN_PAGE = "skin_page";
    private static final String KEY_SKIN_CARD = "skin_card";
    private static final String KEY_SKIN_TEXT = "skin_text";
    private static final String KEY_SKIN_MARGIN = "skin_margin";
    private static final String KEY_SKIN_RADIUS = "skin_radius";

    public static final class RegionSettings {
        public final boolean enabled;
        public final String iso;
        public final String mccmnc;
        public final String carrier;

        RegionSettings(boolean enabled, String iso, String mccmnc, String carrier) {
            this.enabled = enabled;
            this.iso = iso;
            this.mccmnc = mccmnc;
            this.carrier = carrier;
        }
    }

    private static final RegionSettings DISABLED = new RegionSettings(false, "", "", "");

        private static volatile RegionSettings cachedRegion;
    private static volatile Boolean cachedGoogleAuthFallback;
    private static volatile Integer cachedUiThemeMode;
    private static volatile Boolean cachedAmoledDark;
    private static volatile String cachedFontPreset;
    private static volatile String cachedCustomFontPath;
    private static volatile String cachedCustomFontName;
    private static volatile List<String> cachedFavoriteIds;
    private static volatile Boolean cachedLoadingShapes;
    private static volatile Boolean cachedDisguiseTiktok;
    private static volatile Boolean cachedNoWatermark;
    private static volatile Boolean cachedAlwaysSave;
    private static volatile Boolean cachedHideAds;
    private static volatile Boolean cachedHideShortClips;
    private static volatile Boolean cachedHideReposts;
    private static volatile Boolean cachedHideAutoDub;
    private static volatile Boolean cachedHideLive;
    private static volatile Boolean cachedHideTopLive;
    private static volatile Boolean cachedHidePhotos;
    private static volatile Boolean cachedHideShop;
    private static volatile Boolean cachedHideAiContent;
    private static volatile Boolean cachedAlwaysSeekbar;
    private static volatile Boolean cachedSpeedLock;
    private static volatile Integer cachedSpeedCancelLevel;
    private static volatile Boolean cachedAntiDoubleLike;
    private static volatile Boolean cachedMuteOnStart;
    private static volatile Boolean cachedHidePauseSearch;
    private static volatile Boolean cachedCleanShareLinks;
    private static volatile Boolean cachedCopyComments;
    private static volatile Boolean cachedCommentRepost;
    private static volatile Boolean cachedReportAdShare;
    private static volatile Boolean cachedAdDatasetContribute;
    private static volatile Boolean cachedVideoChapters;
    private static volatile Boolean cachedChaptersEditorEnabled;
    private static volatile Boolean cachedRussianVoiceSearch;
    private static volatile Boolean cachedTiktokNewEmojis;
    private static volatile Integer cachedFocusLimitMin;
    private static volatile Boolean cachedBadgesEnabled;
    private static volatile String cachedPrimaryBadgeId;
    private static volatile Set<String> cachedHiddenBadges;
    private static volatile Set<String> cachedEarlyUnlockedUids;

    private DriggyConfig() {}

    static void warmUp() {
        prefs();
        region();
        AccentHook.colour();
    }

    public static SharedPreferences prefs() {
        Context context = AppContext.get();
        if (context == null) return null;
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_INITIALIZED, false)) {
            seedDefaultsOnce(context, sp);
        }
        return sp;
    }

    private static void seedDefaultsOnce(Context context, SharedPreferences sp) {
        synchronized (DriggyConfig.class) {
            if (sp.getBoolean(KEY_INITIALIZED, false)) return;
            SharedPreferences.Editor ed = sp.edit();
            Properties fileProps = loadPropertiesFile(context);

            boolean regOn = fileProps != null
                    ? parseBool(fileProps.getProperty("region_enabled"), true)
                    : true;
            String iso = fileProps != null
                    ? fileProps.getProperty("region_country", RegionCatalog.DEFAULT_ISO)
                    : RegionCatalog.DEFAULT_ISO;
            if (iso == null || iso.trim().isEmpty()) iso = RegionCatalog.DEFAULT_ISO;

            ed.putBoolean(KEY_REGION_ENABLED, regOn);
            ed.putString(KEY_REGION_COUNTRY, iso.trim().toLowerCase(Locale.ROOT));
            ed.putBoolean(KEY_GOOGLE_AUTH_FALLBACK, true);
            ed.putString(KEY_BADGE_API_URL, DEFAULT_BADGE_API_URL);
            ed.putInt(KEY_BADGE_SYNC_MINUTES, DEFAULT_BADGE_SYNC_MINUTES);
            ed.putBoolean(KEY_BADGES_ENABLED, true);
            ed.putInt(KEY_UI_THEME_MODE, THEME_BASE);
            ed.putBoolean(KEY_AMOLED_DARK, false);
            ed.putInt(KEY_ACCENT_MODE, defaultAccentMode());
            ed.putInt(KEY_ACCENT_COLOR, DEFAULT_ACCENT);
            ed.putString(KEY_FONT_PRESET, FONT_STANDARD);
            ed.putString(KEY_FAVORITE_SETTINGS, "");
            ed.putString(KEY_LAST_SEEN_CHANGELOG_VERSION, DRIGGY_RELEASE_VERSION);
            ed.putBoolean(KEY_LOADING_SHAPES, false);
            ed.putBoolean(KEY_DISGUISE_TIKTOK, false);
            ed.putBoolean(KEY_NO_WATERMARK, true);
            ed.putBoolean(KEY_ALWAYS_SAVE, true);
            ed.putBoolean(KEY_HIDE_ADS, true);
            ed.putBoolean(KEY_HIDE_SHORT_CLIPS, false);
            ed.putBoolean(KEY_HIDE_REPOSTS, false);
            ed.putBoolean(KEY_HIDE_AUTO_DUB, false);
            ed.putBoolean(KEY_HIDE_LIVE, false);
            ed.putBoolean(KEY_HIDE_TOP_LIVE, false);
            ed.putBoolean(KEY_HIDE_PHOTOS, false);
            ed.putBoolean(KEY_HIDE_SHOP, false);
            ed.putBoolean(KEY_HIDE_AI_CONTENT, false);
            ed.putBoolean(KEY_ALWAYS_SEEKBAR, true);
            ed.putBoolean(KEY_SPEED_LOCK, true);
            ed.putInt(KEY_SPEED_CANCEL_LEVEL, 1);
            ed.putBoolean(KEY_ANTI_DOUBLE_LIKE, false);
            ed.putBoolean(KEY_MUTE_ON_START, false);
            ed.putBoolean(KEY_HIDE_PAUSE_SEARCH, false);
            ed.putBoolean(KEY_CLEAN_SHARE_LINKS, true);
            ed.putBoolean(KEY_COPY_COMMENTS, true);
            ed.putBoolean(KEY_COMMENT_REPOST, true);
            ed.putBoolean(KEY_REPORT_AD_SHARE, false);
            ed.putBoolean(KEY_AD_DATASET_CONTRIBUTE, false);
            ed.putBoolean(KEY_VIDEO_CHAPTERS, true);
            ed.putBoolean(KEY_CHAPTERS_EDITOR_ENABLED, false);
            ed.putBoolean(KEY_RUSSIAN_VOICE_SEARCH, false);
            ed.putBoolean(KEY_TIKTOK_NEW_EMOJIS, true);
            ed.putInt(KEY_FOCUS_LIMIT_MIN, 0);
            ed.putBoolean(KEY_CONSENT_VOICE_SEARCH, false);
            ed.putBoolean(KEY_CONSENT_AD_REPORT, false);
            ed.putBoolean(KEY_CONSENT_CHAPTERS_CREATE, false);
            ed.putBoolean(KEY_CONSENT_BADGE_SELF_SYNC, true);
            ed.putBoolean(KEY_INITIALIZED, true);
            ed.apply();
        }
    }

    public static RegionSettings region() {
        RegionSettings known = cachedRegion;
        if (known != null) return known;

        SharedPreferences sp = prefs();
        if (sp == null) return DISABLED;

        boolean enabled = sp.getBoolean(KEY_REGION_ENABLED, true);
        if (!enabled) {
            cachedRegion = DISABLED;
            return DISABLED;
        }
        String iso = sp.getString(KEY_REGION_COUNTRY, RegionCatalog.DEFAULT_ISO);
        RegionCatalog.RegionEntry entry = RegionCatalog.findByIso(iso);
        RegionSettings resolved = new RegionSettings(true, entry.iso, entry.mccmnc, entry.carrier);
        cachedRegion = resolved;
        return resolved;
    }

    public static boolean isRegionEnabled() {
        return region().enabled;
    }

    public static String regionIso() {
        RegionSettings reg = region();
        if (reg.enabled && !reg.iso.isEmpty()) return reg.iso;
        SharedPreferences sp = prefs();
        if (sp == null) return RegionCatalog.DEFAULT_ISO;
        return RegionCatalog.findByIso(sp.getString(KEY_REGION_COUNTRY, RegionCatalog.DEFAULT_ISO)).iso;
    }

    public static void setRegionEnabled(boolean enabled) {
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_REGION_ENABLED, enabled).apply();
        cachedRegion = null;
    }

    public static void setRegionCountry(String iso) {
        RegionCatalog.RegionEntry entry = RegionCatalog.findByIso(iso);
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit()
                    .putBoolean(KEY_REGION_ENABLED, true)
                    .putString(KEY_REGION_COUNTRY, entry.iso)
                    .apply();
        }
        cachedRegion = null;
    }

    public static int uiThemeMode() {
        Integer known = cachedUiThemeMode;
        if (known != null) return known.intValue();
        SharedPreferences sp = prefs();
        int val = sp == null ? THEME_BASE : sp.getInt(KEY_UI_THEME_MODE, THEME_BASE);
        if (val != THEME_BASE && val != THEME_MATERIAL_YOU) val = THEME_BASE;
        cachedUiThemeMode = Integer.valueOf(val);
        return val;
    }

    public static void setUiThemeMode(int mode) {
        int normalized = (mode == THEME_MATERIAL_YOU) ? THEME_MATERIAL_YOU : THEME_BASE;
        cachedUiThemeMode = Integer.valueOf(normalized);
        cachedLoadingShapes = Boolean.FALSE;
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit()
                    .putInt(KEY_UI_THEME_MODE, normalized)
                    .putBoolean(KEY_LOADING_SHAPES, false)
                    .apply();
        }
        AccentHook.invalidateCache();
        DriggyUiTheme.notifyThemeChanged();
    }

    public static boolean amoledDark() {
        return readCachedBool(cachedAmoledDark, KEY_AMOLED_DARK, false, v -> cachedAmoledDark = v);
    }

    public static void setAmoledDark(boolean enabled) {
        cachedAmoledDark = Boolean.valueOf(enabled);
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_AMOLED_DARK, enabled).apply();
        DriggyUiTheme.notifyThemeChanged();
    }

    public static boolean onboardingCompleted() {
        SharedPreferences sp = prefs();
        return sp != null && sp.getBoolean(KEY_ONBOARDING_COMPLETED, false);
    }

    public static void setOnboardingCompleted(boolean completed) {
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply();
    }

    private static int defaultAccentMode() {
        return Build.VERSION.SDK_INT >= 31 ? ACCENT_MODE_MATERIAL_YOU : ACCENT_MODE_CUSTOM;
    }

    public static int accentMode() {
        SharedPreferences sp = prefs();
        int fallback = defaultAccentMode();
        return sp == null ? fallback : sp.getInt(KEY_ACCENT_MODE, fallback);
    }

    public static int storedAccentColor() {
        SharedPreferences sp = prefs();
        return sp == null ? AccentHook.TIKTOK_PINK : sp.getInt(KEY_ACCENT_COLOR, AccentHook.TIKTOK_PINK);
    }

    public static void setAccentCustom(int color) {
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit()
                    .putInt(KEY_ACCENT_MODE, ACCENT_MODE_CUSTOM)
                    .putInt(KEY_ACCENT_COLOR, color)
                    .apply();
        }
        AccentHook.invalidateCache();
        DriggyUiTheme.notifyThemeChanged();
    }

    public static void setAccentMaterialYou() {
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putInt(KEY_ACCENT_MODE, ACCENT_MODE_MATERIAL_YOU).apply();
        }
        AccentHook.invalidateCache();
        DriggyUiTheme.notifyThemeChanged();
    }

    public static int defaultAccentModeForDevice() {
        return defaultAccentMode();
    }

    public static boolean isValidFontPreset(String preset) {
        if (preset == null) return false;
        return FONT_STANDARD.equals(preset)
                || FONT_SERIF.equals(preset)
                || FONT_CONDENSED.equals(preset)
                || FONT_MONO.equals(preset)
                || FONT_CUSTOM.equals(preset);
    }

    public static String fontPreset() {
        String known = cachedFontPreset;
        if (known != null) return known;
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_FONT_PRESET, FONT_STANDARD) : FONT_STANDARD;
        String clean = raw == null ? FONT_STANDARD : raw.trim().toLowerCase(Locale.ROOT);
        if (!isValidFontPreset(clean)) clean = FONT_STANDARD;
        cachedFontPreset = clean;
        return clean;
    }

    public static void setFontPreset(String preset) {
        String clean = preset == null ? FONT_STANDARD : preset.trim().toLowerCase(Locale.ROOT);
        if (!isValidFontPreset(clean)) clean = FONT_STANDARD;
        cachedFontPreset = clean;
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putString(KEY_FONT_PRESET, clean).apply();
        }
        try {
            DriggyFontManager.invalidateCache();
            DriggyUiTheme.notifyThemeChanged();
        } catch (Throwable ignored) {
        }
    }

    public static String customFontPath() {
        String known = cachedCustomFontPath;
        if (known != null) return known;
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_CUSTOM_FONT_PATH, "") : "";
        String clean = raw == null ? "" : raw.trim();
        cachedCustomFontPath = clean;
        return clean;
    }

    public static String customFontName() {
        String known = cachedCustomFontName;
        if (known != null) return known;
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_CUSTOM_FONT_NAME, "") : "";
        String clean = raw == null ? "" : raw.trim();
        cachedCustomFontName = clean;
        return clean;
    }

    public static void setCustomFont(String path, String name) {
        String cleanPath = path == null ? "" : path.trim();
        String cleanName = name == null ? "" : name.trim();
        cachedCustomFontPath = cleanPath;
        cachedCustomFontName = cleanName;
        cachedFontPreset = cleanPath.isEmpty() ? FONT_STANDARD : FONT_CUSTOM;
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit();
            if (cleanPath.isEmpty()) {
                ed.remove(KEY_CUSTOM_FONT_PATH);
                ed.remove(KEY_CUSTOM_FONT_NAME);
                ed.putString(KEY_FONT_PRESET, FONT_STANDARD);
            } else {
                ed.putString(KEY_CUSTOM_FONT_PATH, cleanPath);
                ed.putString(KEY_CUSTOM_FONT_NAME, cleanName.isEmpty() ? "Мой шрифт" : cleanName);
                ed.putString(KEY_FONT_PRESET, FONT_CUSTOM);
            }
            ed.apply();
        }
        try {
            DriggyFontManager.invalidateCache();
            DriggyUiTheme.notifyThemeChanged();
        } catch (Throwable ignored) {
        }
    }

    public static void clearCustomFont() {
        cachedCustomFontPath = "";
        cachedCustomFontName = "";
        if (FONT_CUSTOM.equals(cachedFontPreset)) {
            cachedFontPreset = FONT_STANDARD;
        }
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit();
            ed.remove(KEY_CUSTOM_FONT_PATH);
            ed.remove(KEY_CUSTOM_FONT_NAME);
            if (FONT_CUSTOM.equals(sp.getString(KEY_FONT_PRESET, FONT_STANDARD))) {
                ed.putString(KEY_FONT_PRESET, FONT_STANDARD);
            }
            ed.apply();
        }
        try {
            DriggyFontManager.invalidateCache();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized List<String> favoriteSettingIds() {
        List<String> known = cachedFavoriteIds;
        if (known != null) return new ArrayList<String>(known);
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_FAVORITE_SETTINGS, "") : "";
        List<String> parsed = parseFavoriteIdsString(raw);
        cachedFavoriteIds = Collections.unmodifiableList(new ArrayList<String>(parsed));
        return parsed;
    }

    public static List<String> parseFavoriteIdsString(String raw) {
        LinkedHashSet<String> set = new LinkedHashSet<String>();
        if (raw != null && !raw.trim().isEmpty()) {
            for (String part : raw.split(",")) {
                String clean = part == null ? "" : part.trim();
                if (!clean.isEmpty()) set.add(clean);
            }
        }
        return new ArrayList<String>(set);
    }

    public static synchronized void setFavoriteSettingIds(List<String> ids) {
        LinkedHashSet<String> cleanSet = new LinkedHashSet<String>();
        if (ids != null) {
            for (String id : ids) {
                String c = id == null ? "" : id.trim();
                if (!c.isEmpty()) cleanSet.add(c);
            }
        }
        List<String> list = new ArrayList<String>(cleanSet);
        cachedFavoriteIds = Collections.unmodifiableList(list);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i));
        }
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putString(KEY_FAVORITE_SETTINGS, sb.toString()).apply();
        }
    }

    public static boolean isFavoriteSetting(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        return favoriteSettingIds().contains(id.trim());
    }

    public static synchronized boolean toggleFavoriteSetting(String id) {
        String clean = id == null ? "" : id.trim();
        if (clean.isEmpty()) return false;
        List<String> ids = favoriteSettingIds();
        boolean added;
        if (ids.contains(clean)) {
            ids.remove(clean);
            added = false;
        } else {
            ids.add(clean);
            added = true;
        }
        setFavoriteSettingIds(ids);
        return added;
    }

    public static String lastSeenChangelogVersion() {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_LAST_SEEN_CHANGELOG_VERSION, "") : "";
        return raw == null ? "" : raw.trim();
    }

    public static void markChangelogSeen(String version) {
        String clean = version == null ? "" : version.trim();
        SharedPreferences sp = prefs();
        if (sp != null && !clean.isEmpty()) {
            sp.edit().putString(KEY_LAST_SEEN_CHANGELOG_VERSION, clean).apply();
        }
    }

    public static boolean loadingShapes() {
        return false;
    }

    public static boolean disguiseAsTikTok() {
        return readCachedBool(cachedDisguiseTiktok, KEY_DISGUISE_TIKTOK, false, v -> cachedDisguiseTiktok = v);
    }

    public static boolean noWatermark() {
        return readCachedBool(cachedNoWatermark, KEY_NO_WATERMARK, true, v -> cachedNoWatermark = v);
    }

    public static boolean alwaysAllowSave() {
        return readCachedBool(cachedAlwaysSave, KEY_ALWAYS_SAVE, true, v -> cachedAlwaysSave = v);
    }

    public static boolean hideAds() {
        return readCachedBool(cachedHideAds, KEY_HIDE_ADS, true, v -> cachedHideAds = v);
    }

    public static boolean hideLive() {
        return readCachedBool(cachedHideLive, KEY_HIDE_LIVE, false, v -> cachedHideLive = v);
    }

    public static boolean hideTopLiveButton() {
        return readCachedBool(cachedHideTopLive, KEY_HIDE_TOP_LIVE, false, v -> cachedHideTopLive = v);
    }

    public static boolean hidePhotos() {
        return readCachedBool(cachedHidePhotos, KEY_HIDE_PHOTOS, false, v -> cachedHidePhotos = v);
    }

    public static boolean hideShop() {
        return readCachedBool(cachedHideShop, KEY_HIDE_SHOP, false, v -> cachedHideShop = v);
    }

    public static boolean hideAiContent() {
        return readCachedBool(cachedHideAiContent, KEY_HIDE_AI_CONTENT, false, v -> cachedHideAiContent = v);
    }

    public static boolean alwaysSeekbar() {
        return readCachedBool(cachedAlwaysSeekbar, KEY_ALWAYS_SEEKBAR, true, v -> cachedAlwaysSeekbar = v);
    }

    public static boolean speedLock() {
        return readCachedBool(cachedSpeedLock, KEY_SPEED_LOCK, true, v -> cachedSpeedLock = v);
    }

    public static int speedCancelLevel() {
        Integer known = cachedSpeedCancelLevel;
        if (known != null) return known.intValue();
        SharedPreferences sp = prefs();
        int raw = sp == null ? 1 : sp.getInt(KEY_SPEED_CANCEL_LEVEL, 1);
        int clamped = Math.max(0, Math.min(2, raw));
        cachedSpeedCancelLevel = Integer.valueOf(clamped);
        return clamped;
    }

    public static void setSpeedCancelLevel(int level) {
        int clamped = Math.max(0, Math.min(2, level));
        cachedSpeedCancelLevel = Integer.valueOf(clamped);
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putInt(KEY_SPEED_CANCEL_LEVEL, clamped).apply();
    }

    public static int speedCancelDistanceDp() {
        switch (speedCancelLevel()) {
            case 0:
                return 48;
            case 2:
                return 108;
            case 1:
            default:
                return 72;
        }
    }

    public static boolean antiAccidentalLike() {
        return readCachedBool(cachedAntiDoubleLike, KEY_ANTI_DOUBLE_LIKE, false, v -> cachedAntiDoubleLike = v);
    }

    public static boolean muteOnLaunch() {
        return readCachedBool(cachedMuteOnStart, KEY_MUTE_ON_START, false, v -> cachedMuteOnStart = v);
    }

    public static boolean hidePauseSearch() {
        return readCachedBool(cachedHidePauseSearch, KEY_HIDE_PAUSE_SEARCH, false, v -> cachedHidePauseSearch = v);
    }

    public static boolean hideShortClips() {
        return readCachedBool(cachedHideShortClips, KEY_HIDE_SHORT_CLIPS, false, v -> cachedHideShortClips = v);
    }

    public static boolean hideReposts() {
        return readCachedBool(cachedHideReposts, KEY_HIDE_REPOSTS, false, v -> cachedHideReposts = v);
    }

    public static boolean hideAutoDub() {
        return readCachedBool(cachedHideAutoDub, KEY_HIDE_AUTO_DUB, false, v -> cachedHideAutoDub = v);
    }

    public static int focusLimitMinutes() {
        Integer known = cachedFocusLimitMin;
        if (known != null) return known.intValue();
        SharedPreferences sp = prefs();
        int val = sp == null ? 0 : Math.max(0, sp.getInt(KEY_FOCUS_LIMIT_MIN, 0));
        cachedFocusLimitMin = Integer.valueOf(val);
        return val;
    }

    public static void setFocusLimitMinutes(int minutes) {
        int val = Math.max(0, minutes);
        cachedFocusLimitMin = Integer.valueOf(val);
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putInt(KEY_FOCUS_LIMIT_MIN, val).apply();
    }

    public static boolean cleanShareLinks() {
        return readCachedBool(cachedCleanShareLinks, KEY_CLEAN_SHARE_LINKS, true, v -> cachedCleanShareLinks = v);
    }

    public static boolean copyComments() {
        return readCachedBool(cachedCopyComments, KEY_COPY_COMMENTS, true, v -> cachedCopyComments = v);
    }

    public static boolean commentRepost() {
        return readCachedBool(cachedCommentRepost, KEY_COMMENT_REPOST, true, v -> cachedCommentRepost = v);
    }

    public static boolean reportAdShare() {
        return readCachedBool(cachedReportAdShare, KEY_REPORT_AD_SHARE, false, v -> cachedReportAdShare = v);
    }

    public static boolean adDatasetContribute() {
        return readCachedBool(cachedAdDatasetContribute, KEY_AD_DATASET_CONTRIBUTE, false, v -> cachedAdDatasetContribute = v);
    }

    public static boolean videoChaptersEnabled() {
        return readCachedBool(cachedVideoChapters, KEY_VIDEO_CHAPTERS, true, v -> cachedVideoChapters = v);
    }

    public static boolean chaptersEditorEnabled() {
        return readCachedBool(cachedChaptersEditorEnabled, KEY_CHAPTERS_EDITOR_ENABLED, false, v -> cachedChaptersEditorEnabled = v);
    }

    public static boolean russianVoiceSearch() {
        return readCachedBool(cachedRussianVoiceSearch, KEY_RUSSIAN_VOICE_SEARCH, false, v -> cachedRussianVoiceSearch = v);
    }

    public static boolean consentVoiceSearch() {
        return getBool(KEY_CONSENT_VOICE_SEARCH, false);
    }

    public static boolean consentAdReport() {
        return getBool(KEY_CONSENT_AD_REPORT, false);
    }

    public static boolean consentChaptersCreate() {
        return getBool(KEY_CONSENT_CHAPTERS_CREATE, false);
    }

    public static boolean consentBadgeSelfSync() {
        return getBool(KEY_CONSENT_BADGE_SELF_SYNC, false);
    }

    public static void setConsent(String key, boolean granted) {
        setBool(key, granted);
    }

    public static long updateLastCheckMs() {
        SharedPreferences sp = prefs();
        return sp == null ? 0L : sp.getLong(KEY_UPDATE_LAST_CHECK_MS, 0L);
    }

    public static void setUpdateLastCheckMs(long tsMs) {
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putLong(KEY_UPDATE_LAST_CHECK_MS, Math.max(0L, tsMs)).apply();
    }

    public static String updateDismissedTag() {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_UPDATE_DISMISSED_TAG, "") : "";
        return raw == null ? "" : raw.trim();
    }

    public static void setUpdateDismissedTag(String tag) {
        SharedPreferences sp = prefs();
        if (sp == null) return;
        String clean = tag == null ? "" : tag.trim();
        SharedPreferences.Editor ed = sp.edit();
        if (clean.isEmpty()) ed.remove(KEY_UPDATE_DISMISSED_TAG);
        else ed.putString(KEY_UPDATE_DISMISSED_TAG, clean);
        ed.apply();
    }

    public static boolean tiktokNewEmojis() {
        return readCachedBool(cachedTiktokNewEmojis, KEY_TIKTOK_NEW_EMOJIS, true, v -> cachedTiktokNewEmojis = v);
    }

    public static boolean googleAuthFallback() {
        return true;
    }

    public static void setGoogleAuthFallback(boolean enabled) {
        // Вход через Google (AppAuth fallback) всегда активен без отключения.
        setBool(KEY_GOOGLE_AUTH_FALLBACK, true);
    }

    public static String backendBaseUrl() {
        List<String> urls = apiBaseUrls();
        return urls.isEmpty() ? "" : urls.get(0);
    }

    public static List<String> apiBaseUrls() {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        String sticky = normalizeBaseUrl(stickyWorkingApiUrl);
        if (!sticky.isEmpty() && sticky.startsWith("https://") && !isBlockedDirectHost(sticky)) {
            out.add(sticky);
        }
        String primary = badgeApiUrl();
        if (!primary.isEmpty() && primary.startsWith("https://") && !isBlockedDirectHost(primary)) {
            out.add(primary);
        }
        String def = normalizeBaseUrl(DEFAULT_BADGE_API_URL);
        if (!def.isEmpty() && def.startsWith("https://")) {
            out.add(def);
        }
        return new ArrayList<String>(out);
    }

    public static void rememberWorkingApiBaseUrl(String baseUrl) {
        String clean = normalizeBaseUrl(baseUrl);
        if (!clean.isEmpty() && clean.startsWith("https://") && !isBlockedDirectHost(clean)) {
            stickyWorkingApiUrl = clean;
        }
    }

    private static boolean isBlockedDirectHost(String url) {
        return url != null && url.toLowerCase(Locale.ROOT).contains(BLOCKED_DIRECT_NEON_HOST);
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) return "";
        String clean = raw.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    public static String badgeApiUrl() {
        SharedPreferences sp = prefs();
        String saved = sp != null ? sp.getString(KEY_BADGE_API_URL, "") : "";
        String candidate = normalizeBaseUrl((saved != null && !saved.trim().isEmpty()) ? saved : DEFAULT_BADGE_API_URL);
        if (isBlockedDirectHost(candidate)) {
            candidate = DEFAULT_BADGE_API_URL;
            if (sp != null) {
                sp.edit().putString(KEY_BADGE_API_URL, candidate).apply();
            }
        }
        return candidate;
    }

    public static void setBadgeApiUrl(String url) {
        String clean = url == null ? "" : url.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putString(KEY_BADGE_API_URL, clean).apply();
        }
    }

    public static int badgeSyncMinutes() {
        SharedPreferences sp = prefs();
        int raw = sp != null ? sp.getInt(KEY_BADGE_SYNC_MINUTES, DEFAULT_BADGE_SYNC_MINUTES) : DEFAULT_BADGE_SYNC_MINUTES;
        return Math.max(5, Math.min(1440, raw));
    }

    public static boolean badgesEnabled() {
        return readCachedBool(cachedBadgesEnabled, KEY_BADGES_ENABLED, true, new BoolConsumer() {
            @Override
            public void accept(Boolean val) {
                cachedBadgesEnabled = val;
            }
        });
    }

    public static synchronized void setBadgesEnabled(boolean enabled) {
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putBoolean(KEY_BADGES_ENABLED, enabled).apply();
        }
        cachedBadgesEnabled = Boolean.valueOf(enabled);
        markBadgePrefsModifiedLocally();
    }

    public static String primaryBadgeId() {
        String known = cachedPrimaryBadgeId;
        if (known != null) return known;
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_PRIMARY_BADGE, "") : "";
        String clean = raw == null ? "" : raw.trim();
        cachedPrimaryBadgeId = clean;
        return clean;
    }

    public static synchronized void setPrimaryBadgeId(String badgeId) {
        String clean = badgeId == null ? "" : badgeId.trim();
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit();
            if (clean.isEmpty()) {
                ed.remove(KEY_PRIMARY_BADGE);
            } else {
                ed.putString(KEY_PRIMARY_BADGE, clean);
            }
            ed.apply();
        }
        cachedPrimaryBadgeId = clean;
        markBadgePrefsModifiedLocally();
    }

    public static Set<String> hiddenBadgeIds() {
        Set<String> known = cachedHiddenBadges;
        if (known != null) return known;
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_HIDDEN_BADGES, "") : "";
        Set<String> parsed = new HashSet<String>();
        if (raw != null && !raw.trim().isEmpty()) {
            for (String part : raw.split(",")) {
                String clean = part.trim();
                if (!clean.isEmpty()) parsed.add(clean);
            }
        }
        Set<String> unmod = Collections.unmodifiableSet(parsed);
        cachedHiddenBadges = unmod;
        return unmod;
    }

    public static boolean isBadgeVisible(String badgeId) {
        if (badgeId == null || badgeId.trim().isEmpty()) return true;
        return !hiddenBadgeIds().contains(badgeId.trim());
    }

    public static synchronized void setBadgeVisible(String badgeId, boolean visible) {
        if (badgeId == null) return;
        String clean = badgeId.trim();
        if (clean.isEmpty()) return;
        Set<String> updated = new HashSet<String>(hiddenBadgeIds());
        boolean clearPrimary = false;
        if (visible) {
            updated.remove(clean);
        } else {
            updated.add(clean);
            if (clean.equals(primaryBadgeId())) {
                clearPrimary = true;
            }
        }
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit().putString(KEY_HIDDEN_BADGES, joinCsv(updated));
            if (clearPrimary) {
                ed.remove(KEY_PRIMARY_BADGE);
            }
            ed.apply();
        }
        if (clearPrimary) {
            cachedPrimaryBadgeId = "";
        }
        cachedHiddenBadges = Collections.unmodifiableSet(updated);
        markBadgePrefsModifiedLocally();
    }

    public static long badgePrefsLocalTimestampMs() {
        SharedPreferences sp = prefs();
        return sp != null ? sp.getLong(KEY_BADGE_PREFS_LOCAL_TS, 0L) : 0L;
    }

    public static boolean badgePrefsDirty() {
        SharedPreferences sp = prefs();
        return sp != null && sp.getBoolean(KEY_BADGE_PREFS_DIRTY, false);
    }

    public static String badgePrefsOwnerUid() {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_BADGE_PREFS_OWNER_UID, "") : "";
        return raw == null ? "" : raw.trim();
    }

    private static void markBadgePrefsModifiedLocally() {
        SharedPreferences sp = prefs();
        // Не вызываем readCurrentAccount() посреди записи: он сам запускает синхронизацию.
        String cleanUid = lastSelfUid();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit()
                    .putBoolean(KEY_BADGE_PREFS_DIRTY, true)
                    .putLong(KEY_BADGE_PREFS_LOCAL_TS, Math.max(System.currentTimeMillis(), badgePrefsLocalTimestampMs() + 1));
            if (cleanUid.matches("^\\d{4,32}$")) {
                ed.putString(KEY_BADGE_PREFS_OWNER_UID, cleanUid);
            }
            ed.apply();
        }
        BadgeHook.refreshTrackedViews();
        Context ctx = AppContext.get();
        if (ctx != null && cleanUid.matches("^\\d{4,32}$")) {
            BadgeSyncClient.pushBadgePrefsAsync(ctx, cleanUid);
        }
    }

    static boolean canSyncBadgeAccount(String uid) {
        return uid != null && uid.matches("^\\d{4,32}$") && consentBadgeSelfSync()
                && uid.equals(lastSelfUid()) && uid.equals(badgePrefsOwnerUid());
    }

    static synchronized void markBadgePrefsSynced(String uid, long sentRevision, long serverUpdatedAtMs) {
        if (!canSyncBadgeAccount(uid) || !badgePrefsDirty() || badgePrefsLocalTimestampMs() != sentRevision) return;
        SharedPreferences sp = prefs();
        if (sp == null) return;
        String cleanUid = uid == null ? "" : uid.trim();
        long prev = sp.getLong(KEY_BADGE_PREFS_LOCAL_TS, 0L);
        long nextTs = serverUpdatedAtMs > 0L ? serverUpdatedAtMs : prev;
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean(KEY_BADGE_PREFS_DIRTY, false)
                .putLong(KEY_BADGE_PREFS_LOCAL_TS, nextTs);
        if (cleanUid.matches("^\\d{4,32}$")) {
            ed.putString(KEY_BADGE_PREFS_OWNER_UID, cleanUid);
        }
        ed.apply();
    }

    public static synchronized boolean applyServerBadgeDisplayPrefs(
            String uid,
            boolean enabled,
            String primaryId,
            Set<String> hiddenIds,
            long serverUpdatedAtMs
    ) {
        if (uid == null) return false;
        String cleanUid = uid.trim();
        if (!canSyncBadgeAccount(cleanUid)) return false;
        String cleanPrimary = primaryId == null ? "" : primaryId.trim();
        Set<String> cleanHidden = hiddenIds == null
                ? Collections.<String>emptySet()
                : new HashSet<String>(hiddenIds);
        if (!cleanPrimary.isEmpty()) {
            cleanHidden.remove(cleanPrimary);
        }
        Set<String> unmodHidden = Collections.unmodifiableSet(new HashSet<String>(cleanHidden));

        if (badgePrefsDirty()) return false;
        long localTs = badgePrefsLocalTimestampMs();
        if (localTs > 0L && (serverUpdatedAtMs <= 0L || serverUpdatedAtMs <= localTs)) {
            return false;
        }

        boolean changed = badgesEnabled() != enabled
                || !primaryBadgeId().equals(cleanPrimary)
                || !hiddenBadgeIds().equals(unmodHidden);

        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit()
                    .putBoolean(KEY_BADGES_ENABLED, enabled)
                    .putString(KEY_HIDDEN_BADGES, joinCsv(unmodHidden))
                    .putBoolean(KEY_BADGE_PREFS_DIRTY, false)
                    .putLong(KEY_BADGE_PREFS_LOCAL_TS, serverUpdatedAtMs > 0L ? serverUpdatedAtMs : System.currentTimeMillis())
                    .putString(KEY_BADGE_PREFS_OWNER_UID, cleanUid);
            if (cleanPrimary.isEmpty()) {
                ed.remove(KEY_PRIMARY_BADGE);
            } else {
                ed.putString(KEY_PRIMARY_BADGE, cleanPrimary);
            }
            ed.apply();
        }
        cachedBadgesEnabled = Boolean.valueOf(enabled);
        cachedPrimaryBadgeId = cleanPrimary;
        cachedHiddenBadges = unmodHidden;
        if (changed) {
            BadgeHook.refreshTrackedViews();
        }
        return changed;
    }

    public static String lastSelfUid() {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_LAST_SELF_UID, "") : "";
        return raw == null ? "" : raw.trim();
    }

    // Буфер хранит только несохранённые правки неактивных аккаунтов.
    private static final String PENDING_BADGES = "pending_badges_";

    static void switchBadgeOwner(SharedPreferences sp, SharedPreferences.Editor ed, String oldUid, String uid) {
        if (sp.getBoolean(KEY_BADGE_PREFS_DIRTY, false) && oldUid.matches("^\\d{4,32}$")) {
            String key = PENDING_BADGES + oldUid + "_";
            ed.putLong(key + "ts", sp.getLong(KEY_BADGE_PREFS_LOCAL_TS, 0L))
                    .putBoolean(key + "enabled", sp.getBoolean(KEY_BADGES_ENABLED, true))
                    .putString(key + "primary", sp.getString(KEY_PRIMARY_BADGE, ""))
                    .putString(key + "hidden", sp.getString(KEY_HIDDEN_BADGES, ""));
        }
        String key = PENDING_BADGES + uid + "_";
        ed.putString(KEY_BADGE_PREFS_OWNER_UID, uid)
                .putBoolean(KEY_BADGE_PREFS_DIRTY, sp.contains(key + "ts"))
                .putLong(KEY_BADGE_PREFS_LOCAL_TS, sp.getLong(key + "ts", 0L))
                .putBoolean(KEY_BADGES_ENABLED, sp.getBoolean(key + "enabled", true))
                .putString(KEY_PRIMARY_BADGE, sp.getString(key + "primary", ""))
                .putString(KEY_HIDDEN_BADGES, sp.getString(key + "hidden", ""))
                .remove(key + "ts").remove(key + "enabled").remove(key + "primary").remove(key + "hidden");
    }

    public static synchronized void rememberSelfUid(String uid) {
        if (uid == null) return;
        String clean = uid.trim();
        if (clean.isEmpty()) return;
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit();
            boolean changed = false;
            if (!clean.equals(sp.getString(KEY_LAST_SELF_UID, ""))) {
                ed.putString(KEY_LAST_SELF_UID, clean);
                changed = true;
            }
            String prevOwner = badgePrefsOwnerUid();
            if (prevOwner.isEmpty()) {
                ed.putString(KEY_BADGE_PREFS_OWNER_UID, clean);
                changed = true;
            } else if (!prevOwner.equals(clean)) {
                switchBadgeOwner(sp, ed, prevOwner, clean);
                changed = true;
            }
            if (changed) ed.apply();
            if (!prevOwner.equals(clean)) {
                cachedBadgesEnabled = null;
                cachedPrimaryBadgeId = null;
                cachedHiddenBadges = null;
            }
        }
        if (consentBadgeSelfSync()) {
            ensureSelfEarlyUserEligible(clean);
        }
    }

    public static synchronized void revokeAllPrivacyConsentsAndClearSelfData() {
        SharedPreferences sp = prefs();
        if (sp != null) {
            SharedPreferences.Editor ed = sp.edit();
            for (String key : sp.getAll().keySet()) {
                if (key.startsWith(PENDING_BADGES)) ed.remove(key);
            }
            ed
                    .putBoolean(KEY_CONSENT_VOICE_SEARCH, false)
                    .putBoolean(KEY_CONSENT_AD_REPORT, false)
                    .putBoolean(KEY_CONSENT_CHAPTERS_CREATE, false)
                    .putBoolean(KEY_CONSENT_BADGE_SELF_SYNC, false)
                    .putBoolean(KEY_REPORT_AD_SHARE, false)
                    .putBoolean(KEY_AD_DATASET_CONTRIBUTE, false)
                    .putBoolean(KEY_CHAPTERS_EDITOR_ENABLED, false)
                    .putBoolean(KEY_RUSSIAN_VOICE_SEARCH, false)
                    .remove(KEY_EARLY_USER_UNLOCKED_UIDS)
                    .remove(KEY_EARLY_USER_SYNCED_UIDS)
                    .remove(KEY_PRIMARY_BADGE)
                    .remove(KEY_HIDDEN_BADGES)
                    .putBoolean(KEY_BADGES_ENABLED, true)
                    .putBoolean(KEY_BADGE_PREFS_DIRTY, false)
                    .putLong(KEY_BADGE_PREFS_LOCAL_TS, 0L)
                    .apply();
        }
        invalidateFeatureCaches();
        BadgeHook.refreshTrackedViews();
    }

    public static boolean isEarlyUserPromoActive() {
        return System.currentTimeMillis() < EARLY_USER_PROMO_DEADLINE_MS;
    }

    public static boolean isEarlyUserUnlockedForUid(String uid) {
        if (uid == null) return false;
        String clean = uid.trim();
        if (clean.isEmpty()) return false;
        return earlyUserUnlockedUids().contains(clean);
    }

    /**
     * До 1 января разблокирует значок «Ранний пользователь» для текущего UID и сохраняет его навсегда.
     */
    public static boolean ensureSelfEarlyUserEligible(String uid) {
        if (uid == null) return false;
        String clean = uid.trim();
        if (!clean.matches("^\\d{4,32}$")) return false;
        Set<String> current = earlyUserUnlockedUids();
        if (current.contains(clean)) return true;
        if (!isEarlyUserPromoActive()) return false;
        Set<String> updated = new HashSet<String>(current);
        updated.add(clean);
        SharedPreferences sp = prefs();
        if (sp != null) {
            sp.edit().putString(KEY_EARLY_USER_UNLOCKED_UIDS, joinCsv(updated)).apply();
        }
        cachedEarlyUnlockedUids = Collections.unmodifiableSet(updated);
        return true;
    }

    public static boolean isEarlyUserSyncedForUid(String uid) {
        if (uid == null) return false;
        String clean = uid.trim();
        if (clean.isEmpty()) return false;
        return readCsvPrefSet(KEY_EARLY_USER_SYNCED_UIDS).contains(clean);
    }

    public static void markEarlyUserSyncedUid(String uid) {
        if (uid == null) return;
        String clean = uid.trim();
        if (!clean.matches("^\\d{4,32}$")) return;
        SharedPreferences sp = prefs();
        if (sp == null) return;
        Set<String> set = new HashSet<String>(readCsvPrefSet(KEY_EARLY_USER_SYNCED_UIDS));
        if (set.add(clean)) {
            sp.edit().putString(KEY_EARLY_USER_SYNCED_UIDS, joinCsv(set)).apply();
        }
    }

    private static Set<String> earlyUserUnlockedUids() {
        Set<String> known = cachedEarlyUnlockedUids;
        if (known != null) return known;
        Set<String> parsed = readCsvPrefSet(KEY_EARLY_USER_UNLOCKED_UIDS);
        cachedEarlyUnlockedUids = parsed;
        return parsed;
    }

    private static Set<String> readCsvPrefSet(String key) {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(key, "") : "";
        Set<String> parsed = new HashSet<String>();
        if (raw != null && !raw.trim().isEmpty()) {
            for (String part : raw.split(",")) {
                String clean = part.trim();
                if (!clean.isEmpty()) parsed.add(clean);
            }
        }
        return Collections.unmodifiableSet(parsed);
    }

    private static String joinCsv(Set<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (sb.length() > 0) sb.append(',');
            sb.append(item);
        }
        return sb.toString();
    }

    public static String adminSecret() {
        SharedPreferences sp = prefs();
        String raw = sp != null ? sp.getString(KEY_ADMIN_SECRET, "") : "";
        return raw == null ? "" : raw.trim();
    }

    public static void setAdminSecret(String secret) {
        String clean = secret == null ? "" : secret.trim();
        SharedPreferences sp = prefs();
        if (sp != null) {
            if (clean.isEmpty()) {
                sp.edit().remove(KEY_ADMIN_SECRET).apply();
            } else {
                sp.edit().putString(KEY_ADMIN_SECRET, clean).apply();
            }
        }
    }

    public static void setBool(String key, boolean value) {
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(key, value).apply();
        invalidateFeatureCaches();
    }

    public static boolean getBool(String key, boolean fallback) {
        SharedPreferences sp = prefs();
        return sp == null ? fallback : sp.getBoolean(key, fallback);
    }

    static void saveSkin(int page, int card, int text, int margin, int radius) {
        SharedPreferences sp = prefs();
        if (sp == null) return;
        sp.edit()
                .putInt(KEY_SKIN_PAGE, page)
                .putInt(KEY_SKIN_CARD, card)
                .putInt(KEY_SKIN_TEXT, text)
                .putInt(KEY_SKIN_MARGIN, margin)
                .putInt(KEY_SKIN_RADIUS, radius)
                .apply();
    }

    private interface BoolConsumer {
        void accept(Boolean val);
    }

    private static boolean readCachedBool(Boolean cached, String key, boolean def, BoolConsumer setter) {
        if (cached != null) return cached;
        SharedPreferences sp = prefs();
        if (sp == null) return def;
        boolean val = sp.getBoolean(key, def);
        setter.accept(val);
        return val;
    }

    public static void invalidateFeatureCaches() {
        cachedRegion = null;
        cachedGoogleAuthFallback = null;
        cachedUiThemeMode = null;
        cachedAmoledDark = null;
        cachedFontPreset = null;
        cachedCustomFontPath = null;
        cachedCustomFontName = null;
        cachedFavoriteIds = null;
        cachedLoadingShapes = null;
        cachedDisguiseTiktok = null;
        cachedNoWatermark = null;
        cachedAlwaysSave = null;
        cachedHideAds = null;
        cachedHideShortClips = null;
        cachedHideReposts = null;
        cachedHideAutoDub = null;
        cachedHideLive = null;
        cachedHideTopLive = null;
        cachedHidePhotos = null;
        cachedHideShop = null;
        cachedHideAiContent = null;
        cachedAlwaysSeekbar = null;
        cachedSpeedLock = null;
        cachedSpeedCancelLevel = null;
        cachedAntiDoubleLike = null;
        cachedMuteOnStart = null;
        cachedHidePauseSearch = null;
        cachedCleanShareLinks = null;
        cachedCopyComments = null;
        cachedCommentRepost = null;
        cachedReportAdShare = null;
        cachedAdDatasetContribute = null;
        cachedVideoChapters = null;
        cachedChaptersEditorEnabled = null;
        cachedRussianVoiceSearch = null;
        cachedTiktokNewEmojis = null;
        cachedFocusLimitMin = null;
        cachedBadgesEnabled = null;
        cachedPrimaryBadgeId = null;
        cachedHiddenBadges = null;
        cachedEarlyUnlockedUids = null;
    }

    private static Properties loadPropertiesFile(Context context) {
        File dir = resolveDir(context);
        if (dir == null) return null;
        File target = new File(dir, FILE_CONFIG);
        if (!target.isFile()) return null;
        Properties props = new Properties();
        try (InputStreamReader reader = new InputStreamReader(
                new FileInputStream(target), StandardCharsets.UTF_8)) {
            props.load(reader);
            return props;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File resolveDir(Context context) {
        try {
            File ext = context.getExternalFilesDir(null);
            if (ext != null) return ext;
        } catch (Throwable ignored) {
        }
        try {
            return context.getFilesDir();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean parseBool(String raw, boolean fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String val = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(val) || "1".equals(val) || "yes".equals(val) || "on".equals(val)) return true;
        if ("false".equals(val) || "0".equals(val) || "no".equals(val) || "off".equals(val)) return false;
        return fallback;
    }
}
