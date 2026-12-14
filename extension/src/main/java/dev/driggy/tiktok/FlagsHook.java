/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Подход перехвата SettingsManager и обфусцированного читателя экспериментов основан на проекте
 * MargyT (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Реестр правил и порогов (включая порог 72 dp, Shop и Pause Search) реализованы для Driggy заново.
 */
package dev.driggy.tiktok;

import com.bytedance.ies.abmock.SettingsManager;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Локальный реестр переопределений A/B-флагов и параметров экспериментов TikTok.
 */
public final class FlagsHook {

    private static final int SPEED_LOCK_DISTANCE_DP = 72;

    private enum ToggleSource {
        HIDE_ADS,
        HIDE_SHOP,
        HIDE_PAUSE_SEARCH,
        SPEED_LOCK,
        COMMENT_REPOST
    }

    private static final class FlagPolicy {
        final ToggleSource source;
        final Object overrideValue;

        FlagPolicy(ToggleSource source, Object overrideValue) {
            this.source = source;
            this.overrideValue = overrideValue;
        }

        boolean isActive() {
            switch (source) {
                case HIDE_ADS:
                    return DriggyConfig.hideAds();
                case HIDE_SHOP:
                    return DriggyConfig.hideShop();
                case HIDE_PAUSE_SEARCH:
                    return DriggyConfig.hidePauseSearch();
                case SPEED_LOCK:
                    return DriggyConfig.speedLock();
                case COMMENT_REPOST:
                    return DriggyConfig.commentRepost();
                default:
                    return false;
            }
        }
    }

    private static final Map<String, FlagPolicy> POLICIES;

    static {
        Map<String, FlagPolicy> map = new HashMap<String, FlagPolicy>();
        FlagPolicy noSplashAd = new FlagPolicy(ToggleSource.HIDE_ADS, Boolean.FALSE);
        map.put("enable_normal_splash_ad", noSplashAd);
        map.put("enable_normal_splash_ad_ab", noSplashAd);
        map.put("splash_ad_enable", noSplashAd);
        map.put("enable_live_splash", noSplashAd);
        map.put("search_ad_refactor_enable", noSplashAd);
        map.put("search_enable_mix_adgap", noSplashAd);

        FlagPolicy noShop = new FlagPolicy(ToggleSource.HIDE_SHOP, Boolean.FALSE);
        map.put("commerce_enable", noShop);
        map.put("ec_shop_tab_enable", noShop);
        map.put("ttec_mall_tab_enable", noShop);

        map.put("show_visual_search_entrance",
                new FlagPolicy(ToggleSource.HIDE_PAUSE_SEARCH, Boolean.FALSE));
        map.put("long_press_speed_up_lock",
                new FlagPolicy(ToggleSource.SPEED_LOCK, Integer.valueOf(SPEED_LOCK_DISTANCE_DP)));

        FlagPolicy commentRepostInt = new FlagPolicy(ToggleSource.COMMENT_REPOST, Integer.valueOf(1));
        map.put("tt_comment_repost", commentRepostInt);
        map.put("tt_comment_repost_support_audio_and_live_photo", commentRepostInt);
        map.put("long_press_to_share_comment",
                new FlagPolicy(ToggleSource.COMMENT_REPOST, Integer.valueOf(2)));

        POLICIES = Collections.unmodifiableMap(map);
    }

    private FlagsHook() {}

    private static Object resolveOverride(String key) {
        if (key == null) return null;
        FlagPolicy policy = POLICIES.get(key);
        if (policy == null || !policy.isActive()) {
            return null;
        }
        return policy.overrideValue;
    }

    // ------------------- Перехват обфусцированного читателя экспериментов

    public static Boolean forcedBoolean(String key) {
        Object val = resolveOverride(key);
        return val instanceof Boolean ? (Boolean) val : null;
    }

    public static Integer forcedInt(String key) {
        Object val = resolveOverride(key);
        return val instanceof Integer ? (Integer) val : null;
    }

    public static Long forcedLong(String key) {
        Object val = resolveOverride(key);
        return val instanceof Long ? (Long) val : null;
    }

    public static Float forcedFloat(String key) {
        Object val = resolveOverride(key);
        return val instanceof Float ? (Float) val : null;
    }

    public static Double forcedDouble(String key) {
        Object val = resolveOverride(key);
        return val instanceof Double ? (Double) val : null;
    }

    public static String forcedString(String key) {
        Object val = resolveOverride(key);
        return val instanceof String ? (String) val : null;
    }

    public static Object forcedObject(Class<?> expectedType, String key) {
        if (expectedType == null) return null;
        Object val = resolveOverride(key);
        if (val == null) return null;
        if ((expectedType == Boolean.class || expectedType == boolean.class) && val instanceof Boolean) {
            return val;
        }
        if ((expectedType == Integer.class || expectedType == int.class) && val instanceof Integer) {
            return val;
        }
        return null;
    }

    // ------------------- Перехват статических вызовов SettingsManager

    public static boolean getBoolean(String key, boolean fallback) {
        Boolean forced = forcedBoolean(key);
        return forced != null ? forced.booleanValue() : SettingsManager.LIZ(key, fallback);
    }

    public static int getInt(String key, int fallback) {
        Integer forced = forcedInt(key);
        return forced != null ? forced.intValue() : SettingsManager.LJ(key, fallback);
    }

    public static long getLong(String key, long fallback) {
        Long forced = forcedLong(key);
        return forced != null ? forced.longValue() : SettingsManager.LJFF(key, fallback);
    }

    public static float getFloat(String key, float fallback) {
        Float forced = forcedFloat(key);
        return forced != null ? forced.floatValue() : SettingsManager.LIZJ(key, fallback);
    }

    public static double getDouble(String key, double fallback) {
        Double forced = forcedDouble(key);
        return forced != null ? forced.doubleValue() : SettingsManager.LIZIZ(key, fallback);
    }

    public static String getString(String key, String fallback) {
        String forced = forcedString(key);
        return forced != null ? forced : SettingsManager.LJI(key, fallback);
    }
}
