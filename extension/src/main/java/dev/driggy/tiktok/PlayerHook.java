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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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

    private static final Map<String, List<AdAiClient.AdSegment>> AI_SEGMENTS_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<AdAiClient.AdSegment>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<AdAiClient.AdSegment>> eldest) {
                    return size() > 64;
                }
            });
    private static final Set<String> AI_IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService AI_ANALYZE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicLong ACTIVE_PLAYBACK_GEN = new AtomicLong(0L);
    private static final ConcurrentHashMap<String, Long> LAST_ACTION_MS_BY_AID =
            new ConcurrentHashMap<String, Long>();

    private static volatile String activeAid = "";
    private static volatile long activeDurationMs = 0L;
    private static volatile WeakReference<Object> activeCellRef = new WeakReference<Object>(null);
    private static volatile String lastSkippedFullAid = "";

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

    // ------------------- Автопропуск рекламы (обычный + ИИ)

    /**
     * Вызывается из {@code VideoViewCell.onRenderFirstFrame}:
     * сразу перелистывает спонсорский ролик при включённом {@code hide_ads}
     * и запускает фоновую проверку / ИИ-анализ встроенной рекламы по кадрам.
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

            if (DriggyConfig.hideAds() && FeedHook.isAdOrSponsored(aweme)) {
                if (!aid.equals(lastSkippedFullAid)) {
                    lastSkippedFullAid = aid;
                    skipToNextVideo(cell, "Рекламный ролик пропущен", null);
                }
                return;
            }

            VideoChaptersHelper.onCellBound(cell, aweme, aid, durationMs, gen);

            if (!DriggyConfig.aiAutoAdSkip()) {
                return;
            }

            List<AdAiClient.AdSegment> cached = AI_SEGMENTS_CACHE.get(aid);
            if (cached != null) {
                evaluateSegmentsForCell(cell, aid, 0L, durationMs, cached);
                return;
            }

            if (!AI_IN_FLIGHT.add(aid)) {
                return;
            }

            final String authorUid = ShareHook.extractAuthorUid(aweme);
            String rawDesc = "";
            try {
                rawDesc = aweme.getDesc();
            } catch (Throwable ignored) {
            }
            final String caption = rawDesc != null ? rawDesc : "";
            final List<String> videoUrls = ShareHook.collectVideoUrls(aweme);

            AI_ANALYZE_EXECUTOR.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        List<AdAiClient.AdSegment> segs = AdAiClient.fetchSegmentsSync(aid);
                        if (segs.isEmpty()
                                && gen == ACTIVE_PLAYBACK_GEN.get()
                                && aid.equals(activeAid)
                                && durationMs >= 6_000L
                                && durationMs <= 300_000L
                                && !videoUrls.isEmpty()) {
                            List<AdAiClient.FrameSample> frames = extractFramesForAi(
                                    videoUrls, durationMs, gen);
                            if (!frames.isEmpty() && gen == ACTIVE_PLAYBACK_GEN.get()) {
                                segs = AdAiClient.autoAnalyzeFramesSync(
                                        aid, authorUid, durationMs, caption, frames);
                            }
                        }
                        AI_SEGMENTS_CACHE.put(aid, segs != null
                                ? segs
                                : Collections.<AdAiClient.AdSegment>emptyList());

                        if (segs != null && !segs.isEmpty() && aid.equals(activeAid)) {
                            final Object curCell = activeCellRef.get();
                            final List<AdAiClient.AdSegment> hitList = segs;
                            if (curCell != null) {
                                new Handler(Looper.getMainLooper()).post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!aid.equals(activeAid)) return;
                                        long posMs = Math.max(0L, queryPlayerPositionMs(curCell));
                                        evaluateSegmentsForCell(curCell, aid, posMs, durationMs, hitList);
                                    }
                                });
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG_PLAYER, "Ошибка фоновой проверки рекламы ИИ", t);
                    } finally {
                        AI_IN_FLIGHT.remove(aid);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG_PLAYER, "Ошибка в onVideoFirstFrame", t);
        }
    }

    /**
     * Вызывается из {@code VideoViewCell.onPlayProgressChange(String, long, long)}:
     * автоматически перематывает рекламный отрезок или пролистывает полностью рекламное видео.
     */
    public static void onVideoProgress(Object cell, String aid, long currentMs, long durationMs) {
        if (cell == null || aid == null || aid.isEmpty()) {
            return;
        }
        VideoChaptersHelper.onProgress(cell, aid, currentMs);
        if (!DriggyConfig.aiAutoAdSkip()) {
            return;
        }
        try {
            List<AdAiClient.AdSegment> segs = AI_SEGMENTS_CACHE.get(aid);
            if (segs == null || segs.isEmpty()) return;
            long effectiveDur = durationMs > 0L ? durationMs : activeDurationMs;
            if (effectiveDur <= 0L) return;
            evaluateSegmentsForCell(cell, aid, currentMs, effectiveDur, segs);
        } catch (Throwable ignored) {
        }
    }

    private static void evaluateSegmentsForCell(
            Object cell,
            String aid,
            long curMs,
            long durMs,
            List<AdAiClient.AdSegment> segments
    ) {
        if (segments == null || segments.isEmpty() || durMs <= 0L) return;
        long now = SystemClock.uptimeMillis();
        Long lastAct = LAST_ACTION_MS_BY_AID.get(aid);
        if (lastAct != null && (now - lastAct.longValue()) < 2600L) {
            return;
        }

        for (AdAiClient.AdSegment seg : segments) {
            if (seg == null) continue;
            boolean fullVideo = "full".equals(seg.adType)
                    || (seg.startMs <= 1500L && seg.endMs >= durMs - 1500L);
            if (fullVideo) {
                LAST_ACTION_MS_BY_AID.put(aid, now);
                String brandHint = (seg.brand != null && !seg.brand.isEmpty())
                        ? (" (" + seg.brand + ")") : "";
                skipToNextVideo(cell, "ИИ пропустил рекламный ролик" + brandHint, aid);
                return;
            }
            if (curMs >= Math.max(0L, seg.startMs - 200L) && curMs < seg.endMs - 300L) {
                LAST_ACTION_MS_BY_AID.put(aid, now);
                long targetMs = Math.min(durMs - 350L, seg.endMs + 250L);
                if (targetMs >= durMs - 600L) {
                    String brandHint = (seg.brand != null && !seg.brand.isEmpty())
                            ? (" (" + seg.brand + ")") : "";
                    skipToNextVideo(cell, "ИИ пропустил концовку с рекламой" + brandHint, aid);
                } else {
                    float pct = Math.max(0f, Math.min(99.2f, (targetMs * 100f) / durMs));
                    seekPercent(cell, pct);
                    String brandHint = (seg.brand != null && !seg.brand.isEmpty())
                            ? (" • " + seg.brand) : "";
                    DriggyMd3.showOverlaySnackbar(
                            AppContext.get(),
                            "ИИ перемотал рекламу" + brandHint,
                            null, null
                    );
                }
                return;
            }
        }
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
            Object playerAbility = readFieldHierarchy(cell, "T");
            if (playerAbility == null) return -1L;
            Object val = playerAbility.getClass().getMethod("getCurrentPosition").invoke(playerAbility);
            return val instanceof Number ? ((Number) val).longValue() : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    static void seekPercent(final Object cell, final float percent) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Object playerAbility = readFieldHierarchy(cell, "T");
                    if (playerAbility == null) return;
                    try {
                        playerAbility.getClass().getMethod("a42", float.class).invoke(playerAbility, percent);
                        return;
                    } catch (NoSuchMethodException ignored) {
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

    private static void skipToNextVideo(final Object cell, final String snackbarText, final String guardAid) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (guardAid != null && !guardAid.equals(activeAid)) return;
                try {
                    Object vpAbility = readFieldHierarchy(cell, "L");
                    if (vpAbility == null) return;
                    Object curObj = vpAbility.getClass().getMethod("mV0").invoke(vpAbility);
                    int curIdx = curObj instanceof Number ? ((Number) curObj).intValue() : -1;
                    if (curIdx >= 0) {
                        vpAbility.getClass().getMethod("Ck1", int.class, boolean.class)
                                .invoke(vpAbility, curIdx + 1, true);
                        if (snackbarText != null && !snackbarText.isEmpty()) {
                            DriggyMd3.showOverlaySnackbar(AppContext.get(), snackbarText, null, null);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG_PLAYER, "Не удалось перелистнуть рекламное видео", t);
                }
            }
        });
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
