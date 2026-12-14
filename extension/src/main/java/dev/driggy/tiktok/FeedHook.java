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

        boolean anyEnabled() {
            return ads || live || photos || shop || shortClips || reposts || autoDub;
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
        if (cfg.ads && safeIsAd(aweme)) return true;
        if (cfg.live && isLiveEntry(aweme)) return true;
        if (cfg.photos && isPhotoCarousel(aweme)) return true;
        if (cfg.shop && containsShopAnchor(aweme)) return true;
        if (cfg.shortClips && isUnderShortDuration(aweme)) return true;
        if (cfg.reposts && isUserRepost(aweme)) return true;
        if (cfg.autoDub && hasAiDubTrack(aweme)) return true;
        return false;
    }

    private static boolean safeIsAd(Aweme aweme) {
        try {
            return aweme.isAd();
        } catch (Throwable ignored) {
            return false;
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

    private static boolean containsShopAnchor(Aweme aweme) {
        try {
            Method m = resolveAnchorsGetter();
            if (m == null) return false;
            Object anchors = m.invoke(aweme);
            if (!(anchors instanceof List)) return false;
            for (Object anchor : (List<?>) anchors) {
                if (anchor != null && anchor.toString().toLowerCase(Locale.ROOT).contains("shop")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
}
