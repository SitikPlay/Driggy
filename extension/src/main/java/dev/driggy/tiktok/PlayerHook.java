/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Перехват метода setSeekBarShowType основан на проекте MargyT
 * (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Реализация переписана с нуля для Driggy (отдельный реестр классов/представлений и
 * независимая блокировка двойного лайка IDiggComponentAbility.handleDoubleClick).
 */
package dev.driggy.tiktok;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.feed.platform.panel.digg.IDiggComponentAbility;

import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Контроллер плеера: управление отображением шкалы перемотки и защитой от случайного лайка.
 */
public final class PlayerHook {

    private static final String TAG_PLAYER = "DriggyPlayer";
    private static final int MODE_ALWAYS_SHOWN = 0;

    private static final Map<Object, Integer> VIEW_ORIGINAL_MODES = new WeakHashMap<Object, Integer>();
    private static final ConcurrentHashMap<Class<?>, Method> SETTER_BY_CLASS =
            new ConcurrentHashMap<Class<?>, Method>();

    private static final AtomicLong ACTIVE_PLAYBACK_GEN = new AtomicLong(0L);

    private static volatile String activeAid = "";
    private static volatile long activeDurationMs = 0L;
    private static volatile WeakReference<Object> activeCellRef = new WeakReference<Object>(null);
    private static volatile String lastSkippedFullAid = "";
    private static volatile String lastFailedSkipAid = "";
    private static volatile String lastCheckedProgressAid = "";

    private PlayerHook() {}

    /** Возвращает {@code true}, если кнопку визуального поиска при паузе нужно скрыть. */
    public static boolean shouldHidePauseSearch() {
        return DriggyConfig.hidePauseSearch();
    }

    public static void setSeekBarShowType(Object controller, int requestedMode) {
        if (controller == null) {
            return;
        }
        synchronized (VIEW_ORIGINAL_MODES) {
            VIEW_ORIGINAL_MODES.put(controller, requestedMode);
        }
        VideoChaptersHelper.onSeekBarBound(controller);
        int effectiveMode = DriggyConfig.alwaysSeekbar() ? MODE_ALWAYS_SHOWN : requestedMode;
        applyModeReflective(controller, effectiveMode);
    }

    /**
     * Подавляет лайк по двойному нажатию на видео, оставляя рабочий клик по кнопке сердечка.
     */
    public static void handleDoubleClick(Object ability, MotionEvent event) {
        if (ability == null || DriggyConfig.antiAccidentalLike()) {
            return;
        }
        if (ability instanceof IDiggComponentAbility) {
            try {
                ((IDiggComponentAbility) ability).handleDoubleClick(event);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void refreshAll() {
        final Object[] targets;
        final int[] originalModes;
        synchronized (VIEW_ORIGINAL_MODES) {
            int n = VIEW_ORIGINAL_MODES.size();
            targets = new Object[n];
            originalModes = new int[n];
            int idx = 0;
            for (Map.Entry<Object, Integer> entry : VIEW_ORIGINAL_MODES.entrySet()) {
                targets[idx] = entry.getKey();
                originalModes[idx] = entry.getValue() != null ? entry.getValue() : MODE_ALWAYS_SHOWN;
                idx++;
            }
        }
        final boolean forceVisible = DriggyConfig.alwaysSeekbar();
        final Handler uiHandler = new Handler(Looper.getMainLooper());
        for (int i = 0; i < targets.length; i++) {
            final Object controller = targets[i];
            if (controller == null) continue;
            final int resolvedMode = forceVisible ? MODE_ALWAYS_SHOWN : originalModes[i];
            Runnable update = new Runnable() {
                @Override
                public void run() {
                    applyModeReflective(controller, resolvedMode);
                }
            };
            if (controller instanceof View) {
                ((View) controller).post(update);
            } else {
                uiHandler.post(update);
            }
        }
    }

    private static void applyModeReflective(Object controller, int mode) {
        try {
            Class<?> runtimeClass = controller.getClass();
            Method setter = SETTER_BY_CLASS.get(runtimeClass);
            if (setter == null) {
                setter = runtimeClass.getMethod("setSeekBarShowType", int.class);
                setter.setAccessible(true);
                SETTER_BY_CLASS.putIfAbsent(runtimeClass, setter);
            }
            setter.invoke(controller, mode);
        } catch (Throwable ignored) {
        }
    }

    // ------------------- Автопропуск рекламы и роликов с меткой ИИ TikTok

    static void resetSkipGuards() {
        lastSkippedFullAid = "";
        lastFailedSkipAid = "";
        lastCheckedProgressAid = "";
    }

    /**
     * Вызывается из {@code VideoViewCell.onRenderFirstFrame}:
     * перелистывает рекламные посты (если включено {@code hide_ads}) или ролики с официальной
     * меткой TikTok «Содержит контент, созданный ИИ» (если включено {@code hide_ai_content}),
     * без отправки видео в нейросеть.
     */
    public static void onVideoFirstFrame(final Object cell) {
        if (cell == null) return;
        try {
            final Aweme aweme = extractAwemeFromCell(cell);
            if (aweme == null) return;
            final String aid = ShareHook.extractAid(aweme);
            if (aid == null || aid.trim().isEmpty()) return;

            final long durationMs = ShareHook.resolveDurationMs(aweme);
            activeAid = aid;
            activeDurationMs = durationMs;
            activeCellRef = new WeakReference<Object>(cell);
            final long gen = ACTIVE_PLAYBACK_GEN.incrementAndGet();

            if (tryAutoSkipIfEnabled(cell, aweme, aid)) {
                return;
            }

            VideoChaptersHelper.onCellBound(cell, aweme, aid, durationMs, gen);
        } catch (Throwable t) {
            Log.w(TAG_PLAYER, "Ошибка в onVideoFirstFrame", t);
        }
    }

    /**
     * Вызывается из {@code VideoViewCell.onPlayProgressChange(String, long, long)}:
     * обновляет прогресс глав видео и подстраховывает автопропуск предзагруженных роликов.
     */
    public static void onVideoProgress(Object cell, String aid, long currentMs, long durationMs) {
        if (cell == null || aid == null || aid.isEmpty()) {
            return;
        }
        VideoChaptersHelper.onProgress(cell, aid, currentMs);
        if (!DriggyConfig.hideAds() && !DriggyConfig.hideAiContent()) {
            return;
        }
        if (aid.equals(lastCheckedProgressAid)
                || aid.equals(lastSkippedFullAid)
                || aid.equals(lastFailedSkipAid)) {
            return;
        }
        lastCheckedProgressAid = aid;
        try {
            Aweme aweme = extractAwemeFromCell(cell);
            if (aweme != null) {
                tryAutoSkipIfEnabled(cell, aweme, aid);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean tryAutoSkipIfEnabled(Object cell, Aweme aweme, String aid) {
        if (cell == null || aweme == null || aid == null || aid.isEmpty()) {
            return false;
        }
        boolean byAd = DriggyConfig.hideAds() && FeedHook.isAdOrSponsored(aweme);
        boolean byAi = !byAd && DriggyConfig.hideAiContent() && FeedHook.isAiGeneratedContent(aweme);
        if (!byAd && !byAi) {
            return false;
        }
        if (aid.equals(lastSkippedFullAid) || aid.equals(lastFailedSkipAid)) {
            return false;
        }
        String label = byAd
                ? "Рекламный ролик пропущен"
                : "ИИ-контент (метка TikTok) пропущен";
        skipToNextVideo(cell, aid, label, byAd, byAi);
        return true;
    }

    static long currentPlaybackGen() {
        return ACTIVE_PLAYBACK_GEN.get();
    }

    static List<AdAiClient.FrameSample> extractFramesForAi(
            List<String> videoUrls,
            long durationMs,
            long expectedGen
    ) {
        return extractFramesForAi(videoUrls, durationMs, expectedGen, new int[]{8, 24, 41, 58, 75, 91});
    }

    static List<AdAiClient.FrameSample> extractFramesForAi(
            List<String> videoUrls,
            long durationMs,
            long expectedGen,
            int[] pcts
    ) {
        List<AdAiClient.FrameSample> out = new ArrayList<AdAiClient.FrameSample>();
        if (videoUrls == null || pcts == null) return out;
        int maxUrls = Math.min(videoUrls.size(), 2);
        for (int uIdx = 0; uIdx < maxUrls && out.isEmpty(); uIdx++) {
            if (expectedGen != ACTIVE_PLAYBACK_GEN.get()) return out;
            String url = videoUrls.get(uIdx);
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36");
                    mmr.setDataSource(url, headers);
                } else {
                    mmr.setDataSource(url);
                }
                for (int pct : pcts) {
                    if (expectedGen != ACTIVE_PLAYBACK_GEN.get()) break;
                    long tsMs = (durationMs * pct) / 100L;
                    Bitmap bmp = mmr.getFrameAtTime(tsMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (bmp == null) continue;
                    String b64 = encodeScaledJpegBase64(bmp);
                    bmp.recycle();
                    if (!b64.isEmpty()) {
                        out.add(new AdAiClient.FrameSample(tsMs, b64));
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    mmr.release();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    private static String encodeScaledJpegBase64(Bitmap src) {
        if (src == null) return "";
        Bitmap scaled = src;
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int maxDim = Math.max(w, h);
            if (maxDim > 360 && maxDim > 0) {
                float scale = 360f / maxDim;
                int nw = Math.max(64, Math.round(w * scale));
                int nh = Math.max(64, Math.round(h * scale));
                scaled = Bitmap.createScaledBitmap(src, nw, nh, true);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(20_000);
            scaled.compress(Bitmap.CompressFormat.JPEG, 58, baos);
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (scaled != src) {
                try {
                    scaled.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Aweme extractAwemeFromCell(Object cell) {
        try {
            Object val = cell.getClass().getMethod("getAweme").invoke(cell);
            return val instanceof Aweme ? (Aweme) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static long queryPlayerPositionMs(Object cell) {
        try {
            Object playerAbility = resolveCellAbility(cell, "T", "IPlayerComponentAbility");
            if (playerAbility == null) return -1L;
            Object val = playerAbility.getClass().getMethod("getCurrentPosition").invoke(playerAbility);
            return val instanceof Number ? ((Number) val).longValue() : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    static Object currentActiveCell() {
        return activeCellRef.get();
    }

    static void seekPercent(final Object cell, final float percent) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Object targetCell = cell != null ? cell : activeCellRef.get();
                    Object playerAbility = resolveCellAbility(targetCell, "T", "IPlayerComponentAbility");
                    if (playerAbility == null) return;
                    Method seekAbility = resolvePlayerSeekMethod(playerAbility);
                    if (seekAbility != null) {
                        seekAbility.invoke(playerAbility, percent);
                        return;
                    }
                    Object pm = playerAbility.getClass().getMethod("getPlayerManager").invoke(playerAbility);
                    if (pm != null) {
                        pm.getClass().getMethod("seek", float.class).invoke(pm, percent);
                    }
                } catch (Throwable t) {
                    Log.w(TAG_PLAYER, "Не удалось перемотать видео к " + percent + "%", t);
                }
            }
        });
    }

    private static void skipToNextVideo(
            final Object cell,
            final String guardAid,
            final String snackbarText,
            final boolean requireAdsToggle,
            final boolean requireAiToggle
    ) {
        if (cell == null || guardAid == null || guardAid.isEmpty()) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (requireAdsToggle && !DriggyConfig.hideAds()) return;
                if (requireAiToggle && !DriggyConfig.hideAiContent()) return;
                try {
                    Aweme currentCellAweme = extractAwemeFromCell(cell);
                    String currentCellAid = ShareHook.extractAid(currentCellAweme);
                    if (currentCellAid == null || !guardAid.equals(currentCellAid)) {
                        return;
                    }

                    Object vpAbility = resolveCellAbility(cell, "L", "IViewPagerComponentAbility");
                    if (vpAbility == null) {
                        lastFailedSkipAid = guardAid;
                        return;
                    }
                    String visibleAid = resolveCurrentPagerAid(vpAbility);
                    if (visibleAid != null && !visibleAid.isEmpty() && !guardAid.equals(visibleAid)) {
                        return;
                    }

                    Method getIndexMethod = resolveVpCurrentIndexMethod(vpAbility);
                    Method setIndexMethod = resolveVpMoveMethod(vpAbility);
                    if (getIndexMethod == null || setIndexMethod == null) {
                        lastFailedSkipAid = guardAid;
                        return;
                    }

                    Object curObj = getIndexMethod.invoke(vpAbility);
                    int curIdx = curObj instanceof Number ? ((Number) curObj).intValue() : -1;
                    if (curIdx < 0) {
                        lastFailedSkipAid = guardAid;
                        return;
                    }

                    int targetIdx = curIdx + 1;
                    Object moved = setIndexMethod.getParameterTypes().length == 1
                            ? setIndexMethod.invoke(vpAbility, targetIdx)
                            : setIndexMethod.invoke(vpAbility, targetIdx, Boolean.TRUE);
                    if (moved instanceof Boolean && !((Boolean) moved).booleanValue()) {
                        lastFailedSkipAid = guardAid;
                        return;
                    }

                    Object afterObj = getIndexMethod.invoke(vpAbility);
                    int afterIdx = afterObj instanceof Number ? ((Number) afterObj).intValue() : -1;
                    if (afterIdx >= 0 && afterIdx <= curIdx) {
                        lastFailedSkipAid = guardAid;
                        return;
                    }

                    lastSkippedFullAid = guardAid;
                    if (snackbarText != null && !snackbarText.isEmpty()) {
                        DriggyMd3.showOverlaySnackbar(AppContext.get(), snackbarText, null, null);
                    }
                } catch (Throwable t) {
                    Log.w(TAG_PLAYER, "Не удалось перелистнуть видео", t);
                }
            }
        });
    }

    private static String resolveCurrentPagerAid(Object vpAbility) {
        Class<?> cls = vpAbility.getClass();
        for (String name : new String[]{"LLLJ", "LIZLLL"}) {
            try {
                Method m = cls.getMethod(name);
                Object val = m.invoke(vpAbility);
                if (val instanceof Aweme) {
                    String aid = ShareHook.extractAid((Aweme) val);
                    if (aid != null && !aid.isEmpty()) {
                        return aid;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object resolveCellAbility(Object cell, String primaryField, String ifaceSuffix) {
        if (cell == null) return null;
        Object direct = readFieldHierarchy(cell, primaryField);
        if (direct != null) return direct;
        for (Class<?> cls = cell.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType().getName().endsWith(ifaceSuffix)) {
                    try {
                        f.setAccessible(true);
                        return f.get(cell);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static Class<?> findInterfaceBySuffix(Class<?> cls, String suffix) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Class<?> itf : c.getInterfaces()) {
                if (itf.getName().endsWith(suffix)) {
                    return itf;
                }
            }
        }
        return cls;
    }

    private static Method resolvePlayerSeekMethod(Object playerAbility) {
        Class<?> cls = playerAbility.getClass();
        for (String name : new String[]{"x32", "a42"}) {
            try {
                return cls.getMethod(name, float.class);
            } catch (NoSuchMethodException ignored) {
            }
        }
        Class<?> itf = findInterfaceBySuffix(cls, "IPlayerComponentAbility");
        for (Method m : itf.getMethods()) {
            if (m.getReturnType() == void.class
                    && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == float.class) {
                return m;
            }
        }
        return null;
    }

    private static Method resolveVpCurrentIndexMethod(Object vpAbility) {
        Class<?> cls = vpAbility.getClass();
        for (String name : new String[]{"LJIILL", "NU0", "mV0"}) {
            try {
                Method m = cls.getMethod(name);
                if (m.getReturnType() == int.class) return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Method resolveVpMoveMethod(Object vpAbility) {
        Class<?> cls = vpAbility.getClass();
        for (String name : new String[]{"Sj1", "Ck1"}) {
            try {
                return cls.getMethod(name, int.class, boolean.class);
            } catch (NoSuchMethodException ignored) {
            }
        }
        try {
            return cls.getMethod("Ku", int.class);
        } catch (NoSuchMethodException ignored) {
        }
        Class<?> itf = findInterfaceBySuffix(cls, "IViewPagerComponentAbility");
        for (Method m : itf.getMethods()) {
            Class<?>[] pts = m.getParameterTypes();
            if (m.getReturnType() == boolean.class
                    && pts.length == 2
                    && pts[0] == int.class
                    && pts[1] == boolean.class) {
                return m;
            }
        }
        return null;
    }

    static Object readFieldHierarchy(Object target, String fieldName) {
        Class<?> cls = target.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }
}
