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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Локальный реестр переопределений A/B-флагов и параметров экспериментов TikTok.
 */
public final class FlagsHook {

    private static final int SPEED_LOCK_DISTANCE_DP = 72;
    private static final Object ALL_BOOLEANS_TRUE_MARKER = new Object();
    private static final ConcurrentHashMap<String, Object> OBJECT_CACHE =
            new ConcurrentHashMap<String, Object>();

    private enum ToggleSource {
        HIDE_ADS,
        HIDE_SHOP,
        HIDE_PAUSE_SEARCH,
        SPEED_LOCK,
        COMMENT_REPOST,
        TIKTOK_NEW_EMOJIS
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
                case TIKTOK_NEW_EMOJIS:
                    return DriggyConfig.tiktokNewEmojis();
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

        FlagPolicy newEmojiMode = new FlagPolicy(ToggleSource.TIKTOK_NEW_EMOJIS, Integer.valueOf(2));
        map.put("tt_im_new_emoji", newEmojiMode);
        map.put("tt_cmt_new_emoji", newEmojiMode);
        map.put("tt_repost_new_emoji", newEmojiMode);
        map.put("im_story_use_new_emoji",
                new FlagPolicy(ToggleSource.TIKTOK_NEW_EMOJIS, Boolean.TRUE));
        FlagPolicy allSurfacesOn = new FlagPolicy(ToggleSource.TIKTOK_NEW_EMOJIS, ALL_BOOLEANS_TRUE_MARKER);
        map.put("tt_im_new_emoji_surfaces", allSurfacesOn);
        map.put("tt_cmt_new_emoji_surfaces", allSurfacesOn);

        POLICIES = Collections.unmodifiableMap(map);
    }

    private FlagsHook() {}

    private static Object resolveOverride(String key) {
        if (key == null) return null;
        if ("long_press_speed_up_lock".equals(key)) {
            return DriggyConfig.speedLock() ? Integer.valueOf(DriggyConfig.speedCancelDistanceDp()) : null;
        }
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
        if (expectedType == null || key == null) return null;
        Object val = resolveOverride(key);
        if (val == null) return null;
        if (val == ALL_BOOLEANS_TRUE_MARKER) {
            return createAllBooleansTrueObject(expectedType, key);
        }
        if ((expectedType == Boolean.class || expectedType == boolean.class) && val instanceof Boolean) {
            return val;
        }
        if ((expectedType == Integer.class || expectedType == int.class) && val instanceof Integer) {
            return val;
        }
        if (expectedType.isInstance(val)) {
            return val;
        }
        return null;
    }

    private static Object createAllBooleansTrueObject(Class<?> expectedType, String key) {
        if (expectedType.isPrimitive()
                || expectedType == Boolean.class
                || expectedType == Integer.class
                || expectedType == Long.class
                || expectedType == Float.class
                || expectedType == Double.class
                || expectedType == String.class) {
            return null;
        }
        String cacheKey = expectedType.getName() + "|" + key;
        Object cached = OBJECT_CACHE.get(cacheKey);
        if (cached != null && expectedType.isInstance(cached)) {
            return cached;
        }
        Object created = null;
        try {
            Constructor<?> zeroArg = expectedType.getDeclaredConstructor();
            zeroArg.setAccessible(true);
            created = zeroArg.newInstance();
        } catch (Throwable ignored) {
            try {
                for (Constructor<?> ctor : expectedType.getDeclaredConstructors()) {
                    Class<?>[] params = ctor.getParameterTypes();
                    if (params.length == 0) continue;
                    boolean allBooleans = true;
                    for (Class<?> param : params) {
                        if (param != boolean.class) {
                            allBooleans = false;
                            break;
                        }
                    }
                    if (!allBooleans) continue;
                    Object[] args = new Object[params.length];
                    for (int i = 0; i < args.length; i++) {
                        args[i] = Boolean.TRUE;
                    }
                    ctor.setAccessible(true);
                    created = ctor.newInstance(args);
                    break;
                }
            } catch (Throwable ignored2) {
                return null;
            }
        }
        if (created == null || !expectedType.isInstance(created)) {
            return null;
        }
        try {
            for (Field field : expectedType.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == boolean.class) {
                    field.setAccessible(true);
                    field.setBoolean(created, true);
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
        OBJECT_CACHE.putIfAbsent(cacheKey, created);
        return OBJECT_CACHE.get(cacheKey);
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
