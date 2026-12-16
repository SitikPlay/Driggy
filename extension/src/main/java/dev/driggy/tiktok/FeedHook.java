/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея фильтрации моделей FeedItemList / SearchMixFeedList / Aweme в байткоде основана на
 * проекте MargyT (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы
 * MargyT, GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Правила отбора и перехваты Top LIVE (LiveIconGenerator) написаны для Driggy отдельно.
 */
package dev.driggy.tiktok;

import com.ss.android.ugc.aweme.feed.model.Audio;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.aweme.feed.model.FeedItemList;
import com.ss.android.ugc.aweme.feed.model.Video;
import com.ss.android.ugc.aweme.search.pages.result.topsearch.core.model.SearchMixFeedList;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Локальная фильтрация публикаций в ленте и поиске, а также скрытие верхней кнопки LIVE.
 */
public final class FeedHook {

    private static final int AWEME_LIVE_ROOM = 101;
    private static final int SHORT_THRESHOLD_MS = 7000;

    private static volatile Method cachedUpvoteGetter;
    private static volatile boolean upvoteChecked;
    private static volatile Method cachedAnchorsGetter;
    private static volatile boolean anchorsChecked;
    private static volatile Method cachedAnchorInfoGetter;
    private static volatile boolean anchorInfoChecked;
    private static volatile Method cachedSoftAdGetter;
    private static volatile boolean softAdChecked;
    private static volatile Method cachedRawAdGetter;
    private static volatile boolean rawAdChecked;
    private static volatile Method cachedLinkAdGetter;
    private static volatile boolean linkAdChecked;
    private static volatile Method cachedAdScheduleGetter;
    private static volatile boolean adScheduleChecked;
    private static volatile Method cachedAdSourceGetter;
    private static volatile boolean adSourceChecked;
    private static volatile Method cachedBrandAccountsGetter;
    private static volatile boolean brandAccountsChecked;
    private static volatile Method cachedCommerceListGetter;
    private static volatile boolean commerceListChecked;
    private static volatile Method cachedCommerceAuthGetter;
    private static volatile boolean commerceAuthChecked;
    private static volatile Method cachedAigcInfoGetter;
    private static volatile boolean aigcInfoChecked;
    private static volatile Method cachedModAigcInfoGetter;
    private static volatile boolean modAigcInfoChecked;

    private FeedHook() {}

    /** Возвращает {@code true}, если верхнюю кнопку LIVE нужно скрыть. */
    public static boolean shouldHideTopLiveButton() {
        return DriggyConfig.hideTopLiveButton();
    }

    /** Переопределяет видимость верхнего значка LIVE в LiveIconGenerator.LJJII(Z). */
    public static boolean resolveTopLiveVisible(boolean requested) {
        return !DriggyConfig.hideTopLiveButton() && requested;
    }

    public static List getItems(FeedItemList listModel) {
        return listModel == null ? null : applyActiveFilters(listModel.getItems());
    }

    public static List rawItems(FeedItemList listModel) {
        return listModel == null ? null : applyActiveFilters(listModel.items);
    }

    public static List searchItems(SearchMixFeedList searchModel) {
        return searchModel == null ? null : applyActiveFilters(searchModel.mItems);
    }

    private static final class FilterSnapshot {
        final boolean ads = DriggyConfig.hideAds();
        final boolean live = DriggyConfig.hideLive();
        final boolean photos = DriggyConfig.hidePhotos();
        final boolean shop = DriggyConfig.hideShop();
        final boolean shortClips = DriggyConfig.hideShortClips();
        final boolean reposts = DriggyConfig.hideReposts();
        final boolean autoDub = DriggyConfig.hideAutoDub();
        final boolean aiContent = DriggyConfig.hideAiContent();

        boolean anyEnabled() {
            return ads || live || photos || shop || shortClips || reposts || autoDub || aiContent;
        }
    }

    private static List applyActiveFilters(List source) {
        if (source == null || source.isEmpty()) {
            return source;
        }
        FilterSnapshot cfg = new FilterSnapshot();
        if (!cfg.anyEnabled()) {
            return source;
        }
        try {
            ArrayList<Object> filtered = null;
            int total = source.size();
            for (int i = 0; i < total; i++) {
                Object element = source.get(i);
                if (matchesDropCriteria(element, cfg)) {
                    if (filtered == null) {
                        filtered = new ArrayList<Object>(total);
                        for (int prev = 0; prev < i; prev++) {
                            filtered.add(source.get(prev));
                        }
                    }
                } else if (filtered != null) {
                    filtered.add(element);
                }
            }
            return filtered != null ? filtered : source;
        } catch (Throwable ignored) {
            return source;
        }
    }

    private static boolean matchesDropCriteria(Object entry, FilterSnapshot cfg) {
        if (!(entry instanceof Aweme)) {
            return false;
        }
        Aweme aweme = (Aweme) entry;
        if (cfg.ads && isAdOrSponsored(aweme)) return true;
        if (cfg.live && isLiveEntry(aweme)) return true;
        if (cfg.photos && isPhotoCarousel(aweme)) return true;
        if (cfg.shop && containsShopAnchor(aweme)) return true;
        if (cfg.shortClips && isUnderShortDuration(aweme)) return true;
        if (cfg.reposts && isUserRepost(aweme)) return true;
        if (cfg.autoDub && hasAiDubTrack(aweme)) return true;
        if (cfg.aiContent && isAiGeneratedContent(aweme)) return true;
        return false;
    }

    /**
     * Комплексная проверка рекламного или проплаченного коммерческого поста TikTok:
     * стандартные объявления (isAd / isSoftAd / AwemeRawAd / LinkAdData / AdSchedule)
     * и коммерческая разметка AwemeCommerceStruct (BrandedContent / PseudoAd / ContextualAd).
     */
    public static boolean isAdOrSponsored(Aweme aweme) {
        if (aweme == null) return false;
        try {
            if (aweme.isAd()) return true;
        } catch (Throwable ignored) {
        }
        try {
            if (Boolean.TRUE.equals(invokeZeroArg(resolveSoftAdGetter(), aweme))) return true;
            if (invokeZeroArg(resolveRawAdGetter(), aweme) != null) return true;
            if (invokeZeroArg(resolveLinkAdGetter(), aweme) != null) return true;
            Object schedule = invokeZeroArg(resolveAdScheduleGetter(), aweme);
            if (schedule instanceof String && !((String) schedule).trim().isEmpty()) return true;
            Object adSrc = invokeZeroArg(resolveAdSourceGetter(), aweme);
            if (adSrc instanceof Number && ((Number) adSrc).intValue() > 0) return true;
            Object brands = invokeZeroArg(resolveBrandAccountsGetter(), aweme);
            if (brands instanceof List && !((List<?>) brands).isEmpty()) return true;
            Object comList = invokeZeroArg(resolveCommerceListGetter(), aweme);
            if (comList instanceof List && !((List<?>) comList).isEmpty()) return true;
            Object commerce = invokeZeroArg(resolveCommerceAuthGetter(), aweme);
            if (commerce != null && isCommercialStructAd(commerce)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isCommercialStructAd(Object commerce) {
        if (commerce == null) return false;
        if (readBoolMethod(commerce, "isBrandedContent")
                || readBoolMethod(commerce, "isContextualAd")
                || readBoolMethod(commerce, "isDiversionAd")
                || readBoolMethod(commerce, "isPseudoAd")) {
            return true;
        }
        if (readIntMethod(commerce, "getAdSource") > 0 || readIntMethod(commerce, "getDarkPostStatus") > 0) {
            return true;
        }
        try {
            Object pseudo = commerce.getClass().getMethod("getPseudoAdData").invoke(commerce);
            if (pseudo != null) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object adId = commerce.getClass().getMethod("getAdId").invoke(commerce);
            if (adId instanceof String && !((String) adId).trim().isEmpty()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean readBoolMethod(Object target, String name) {
        try {
            Object v = target.getClass().getMethod(name).invoke(target);
            return Boolean.TRUE.equals(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readIntMethod(Object target, String name) {
        try {
            Object v = target.getClass().getMethod(name).invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Object invokeZeroArg(Method m, Object target) {
        if (m == null || target == null) return null;
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isLiveEntry(Aweme aweme) {
        try {
            return aweme.getAwemeType() == AWEME_LIVE_ROOM
                    || aweme.getLiveId() != 0L
                    || aweme.getRoomFeedCellStruct() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPhotoCarousel(Aweme aweme) {
        try {
            return aweme.getPhotoModeImageInfo() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isUnderShortDuration(Aweme aweme) {
        if (isPhotoCarousel(aweme)) return false;
        try {
            Video video = aweme.getVideo();
            if (video == null) return false;
            int durationMs = video.getDuration();
            return durationMs > 0 && durationMs < SHORT_THRESHOLD_MS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isUserRepost(Aweme aweme) {
        try {
            if (aweme.getForwardItem() != null) return true;
            Method m = resolveUpvoteGetter();
            return m != null && m.invoke(aweme) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasAiDubTrack(Aweme aweme) {
        try {
            Audio audio = aweme.getAudio();
            if (audio == null) return false;
            List<?> tts = audio.getTtsInfos();
            return tts != null && !tts.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Проверяет штатные AIGC-структуры TikTok ({@code Aweme.getAigcInfo()} и
     * {@code Aweme.getModerationAigcInfo()}) на пометку контента, созданного ИИ.
     */
    static boolean isAiGeneratedContent(Aweme aweme) {
        if (aweme == null) return false;
        try {
            Object aigc = invokeZeroArg(resolveAigcInfoGetter(), aweme);
            if (aigc != null) {
                if (readIntMethod(aigc, "getAIGCLabelType") > 0) return true;
                if (readIntField(aigc, "AIGCLabelType") > 0) return true;
                if (readBoolField(aigc, "createByAI")) return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object modAigc = invokeZeroArg(resolveModAigcInfoGetter(), aweme);
            if (modAigc != null) {
                if (readBoolMethod(modAigc, "isSuspectedAI")) return true;
                if (readIntField(modAigc, "aigcSpecialLabel") > 0) return true;
                if (readIntField(modAigc, "moderationAigcLabelType") > 0) return true;
                if (readIntField(modAigc, "moderationUserLabelStatus") > 0) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int readIntField(Object target, String fieldName) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(target);
            return v instanceof Number ? ((Number) v).intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean readBoolField(Object target, String fieldName) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            return Boolean.TRUE.equals(f.get(target));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean containsShopAnchor(Aweme aweme) {
        try {
            Method infoM = resolveAnchorInfoGetter();
            if (infoM != null) {
                Object singleAnchor = infoM.invoke(aweme);
                if (singleAnchor != null && looksCommercialAnchor(singleAnchor.toString())) {
                    return true;
                }
            }
            Method m = resolveAnchorsGetter();
            if (m == null) return false;
            Object anchors = m.invoke(aweme);
            if (!(anchors instanceof List)) return false;
            for (Object anchor : (List<?>) anchors) {
                if (anchor != null && looksCommercialAnchor(anchor.toString())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean looksCommercialAnchor(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("shop") || lower.contains("ecom") || lower.contains("affiliate");
    }

    private static Method resolveOptionalAwemeMethod(String name) {
        try {
            return Aweme.class.getMethod(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method resolveSoftAdGetter() {
        if (!softAdChecked) {
            synchronized (FeedHook.class) {
                if (!softAdChecked) {
                    cachedSoftAdGetter = resolveOptionalAwemeMethod("isSoftAd");
                    softAdChecked = true;
                }
            }
        }
        return cachedSoftAdGetter;
    }

    private static Method resolveRawAdGetter() {
        if (!rawAdChecked) {
            synchronized (FeedHook.class) {
                if (!rawAdChecked) {
                    cachedRawAdGetter = resolveOptionalAwemeMethod("getAwemeRawAd");
                    rawAdChecked = true;
                }
            }
        }
        return cachedRawAdGetter;
    }

    private static Method resolveLinkAdGetter() {
        if (!linkAdChecked) {
            synchronized (FeedHook.class) {
                if (!linkAdChecked) {
                    cachedLinkAdGetter = resolveOptionalAwemeMethod("getLinkAdData");
                    linkAdChecked = true;
                }
            }
        }
        return cachedLinkAdGetter;
    }

    private static Method resolveAdScheduleGetter() {
        if (!adScheduleChecked) {
            synchronized (FeedHook.class) {
                if (!adScheduleChecked) {
                    cachedAdScheduleGetter = resolveOptionalAwemeMethod("getAdSchedule");
                    adScheduleChecked = true;
                }
            }
        }
        return cachedAdScheduleGetter;
    }

    private static Method resolveAdSourceGetter() {
        if (!adSourceChecked) {
            synchronized (FeedHook.class) {
                if (!adSourceChecked) {
                    cachedAdSourceGetter = resolveOptionalAwemeMethod("getAdAwemeSource");
                    adSourceChecked = true;
                }
            }
        }
        return cachedAdSourceGetter;
    }

    private static Method resolveBrandAccountsGetter() {
        if (!brandAccountsChecked) {
            synchronized (FeedHook.class) {
                if (!brandAccountsChecked) {
                    cachedBrandAccountsGetter = resolveOptionalAwemeMethod("getBrandContentAccounts");
                    brandAccountsChecked = true;
                }
            }
        }
        return cachedBrandAccountsGetter;
    }

    private static Method resolveCommerceListGetter() {
        if (!commerceListChecked) {
            synchronized (FeedHook.class) {
                if (!commerceListChecked) {
                    cachedCommerceListGetter = resolveOptionalAwemeMethod("getCommerceConfigDataList");
                    commerceListChecked = true;
                }
            }
        }
        return cachedCommerceListGetter;
    }

    private static Method resolveCommerceAuthGetter() {
        if (!commerceAuthChecked) {
            synchronized (FeedHook.class) {
                if (!commerceAuthChecked) {
                    cachedCommerceAuthGetter = resolveOptionalAwemeMethod("getCommerceVideoAuthInfo");
                    commerceAuthChecked = true;
                }
            }
        }
        return cachedCommerceAuthGetter;
    }

    private static Method resolveAnchorInfoGetter() {
        if (!anchorInfoChecked) {
            synchronized (FeedHook.class) {
                if (!anchorInfoChecked) {
                    cachedAnchorInfoGetter = resolveOptionalAwemeMethod("getAnchorInfo");
                    anchorInfoChecked = true;
                }
            }
        }
        return cachedAnchorInfoGetter;
    }

    private static Method resolveUpvoteGetter() {
        if (!upvoteChecked) {
            synchronized (FeedHook.class) {
                if (!upvoteChecked) {
                    try {
                        cachedUpvoteGetter = Aweme.class.getMethod("getUpvoteReason");
                    } catch (Throwable ignored) {
                    }
                    upvoteChecked = true;
                }
            }
        }
        return cachedUpvoteGetter;
    }

    private static Method resolveAnchorsGetter() {
        if (!anchorsChecked) {
            synchronized (FeedHook.class) {
                if (!anchorsChecked) {
                    try {
                        cachedAnchorsGetter = Aweme.class.getMethod("getAnchors");
                    } catch (Throwable ignored) {
                    }
                    anchorsChecked = true;
                }
            }
        }
        return cachedAnchorsGetter;
    }

    private static Method resolveAigcInfoGetter() {
        if (!aigcInfoChecked) {
            synchronized (FeedHook.class) {
                if (!aigcInfoChecked) {
                    cachedAigcInfoGetter = resolveOptionalAwemeMethod("getAigcInfo");
                    aigcInfoChecked = true;
                }
            }
        }
        return cachedAigcInfoGetter;
    }

    private static Method resolveModAigcInfoGetter() {
        if (!modAigcInfoChecked) {
            synchronized (FeedHook.class) {
                if (!modAigcInfoChecked) {
                    cachedModAigcInfoGetter = resolveOptionalAwemeMethod("getModerationAigcInfo");
                    modAigcInfoChecked = true;
                }
            }
        }
        return cachedModAigcInfoGetter;
    }
}
