/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея перехвата моделей загрузки TikTok (Video / PhotoModeImageUrlModel / ACLCommonShare /
 * VideoControl) основана на проекте MargyT (https://git.narez.xyz/narezany/MargyT),
 * Copyright (C) @narezany и авторы MargyT, GNU GPL-3.0-or-later с дополнительными условиями
 * раздела 7. Реализация переписана с нуля для Driggy в виде единого селектора источников.
 */
package dev.driggy.tiktok;

import com.ss.android.ugc.aweme.base.model.UrlModel;
import com.ss.android.ugc.aweme.feed.model.ACLCommonShare;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.aweme.feed.model.PhotoModeImageUrlModel;
import com.ss.android.ugc.aweme.feed.model.Video;
import com.ss.android.ugc.aweme.feed.model.VideoControl;
import com.ss.android.ugc.aweme.profile.model.User;

import java.util.List;

/**
 * Разрешение чистых ссылок на медиа и обход клиентских ограничений сохранения.
 */
public final class DownloadHook {

    private static final int ACL_STATUS_ALLOWED = 0;
    private static final int ACL_SHOW_FULL = 2;
    private static final int ACL_TRANSCODE_DIRECT = 1;

    private DownloadHook() {}

    // ------------------- Выбор адреса без водяного знака

    public static UrlModel getDownloadAddr(Video video) {
        if (video == null) {
            return null;
        }
        UrlModel defaultAddr = video.getDownloadAddr();
        if (!DriggyConfig.noWatermark()) {
            return defaultAddr;
        }
        try {
            UrlModel preferred = pickFirstPopulated(
                    video.getDownloadNoWatermarkAddr(),
                    video.getPlayAddr()
            );
            if (preferred != null) {
                return preferred;
            }
        } catch (Throwable ignored) {
        }
        return defaultAddr;
    }

    public static UrlModel ownerWatermarkImage(PhotoModeImageUrlModel slide) {
        if (slide == null) {
            return null;
        }
        return resolvePhotoAddress(slide, slide.ownerWatermarkImage);
    }

    public static UrlModel userWatermarkImage(PhotoModeImageUrlModel slide) {
        if (slide == null) {
            return null;
        }
        return resolvePhotoAddress(slide, slide.userWatermarkImage);
    }

    private static UrlModel resolvePhotoAddress(PhotoModeImageUrlModel slide, UrlModel original) {
        if (!DriggyConfig.noWatermark()) {
            return original;
        }
        try {
            UrlModel preferred = pickFirstPopulated(slide.displayImageNoWatermark);
            if (preferred != null) {
                return preferred;
            }
        } catch (Throwable ignored) {
        }
        return original;
    }

    private static UrlModel pickFirstPopulated(UrlModel... candidates) {
        for (UrlModel candidate : candidates) {
            if (hasDeliverableUrls(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean hasDeliverableUrls(UrlModel model) {
        if (model == null) {
            return false;
        }
        try {
            List<?> links = model.getUrlList();
            if (links == null || links.isEmpty()) {
                return false;
            }
            for (Object link : links) {
                if (link instanceof String && !((String) link).isEmpty()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ------------------- Снятие клиентских запретов сохранения

    public static int getCode(ACLCommonShare acl) {
        if (acl == null || DriggyConfig.alwaysAllowSave()) {
            return ACL_STATUS_ALLOWED;
        }
        return acl.getCode();
    }

    public static int getShowType(ACLCommonShare acl) {
        if (acl == null || DriggyConfig.alwaysAllowSave()) {
            return ACL_SHOW_FULL;
        }
        return acl.getShowType();
    }

    public static int getTranscode(ACLCommonShare acl) {
        if (acl == null || DriggyConfig.alwaysAllowSave()) {
            return ACL_TRANSCODE_DIRECT;
        }
        return acl.getTranscode();
    }

    public static boolean isPreventDownload(Aweme aweme) {
        if (aweme == null || DriggyConfig.alwaysAllowSave()) {
            return false;
        }
        return aweme.isPreventDownload();
    }

    public static boolean isPreventDownload(User user) {
        if (user == null || DriggyConfig.alwaysAllowSave()) {
            return false;
        }
        return user.isPreventDownload();
    }

    public static Boolean allowDownload(VideoControl control) {
        if (control == null) {
            return null;
        }
        return DriggyConfig.alwaysAllowSave() ? Boolean.TRUE : control.allowDownload;
    }
}
