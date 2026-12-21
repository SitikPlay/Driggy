/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import com.ss.android.ugc.aweme.feed.model.Aweme;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Управляет разделением видеороликов на смысловые части:
 * - кнопка «Разбить на части» в меню «Поделиться» (редактор с ИИ/вручную для тестеров и список для зрителей);
 * - маленькие кликабельные точки разделения прямо на строчке видео (SeekBar), по тапу на которые
 *   плеер перематывается к выбранной части и показывает её название прямо над полосой.
 */
final class VideoChaptersHelper {

    private static final String TAG = "DriggyChapters";
    private static final int TAG_OVERLAY_OBJ = 0x4452434F; // "DRCO"
    private static final int TAG_TOUCH_ATTACHED = 0x44524354; // "DRCT"
    private static final String CALLOUT_TAG = "DRIGGY_CHAPTER_CALLOUT";
    private static final long MIN_CHAPTER_START_THRESHOLD_MS = 500L;

    private static final Map<String, List<AdAiClient.VideoChapter>> CHAPTERS_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<AdAiClient.VideoChapter>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<AdAiClient.VideoChapter>> eldest) {
                    return size() > 64;
                }
            });
    private static final Set<String> FETCH_IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final Map<String, WeakReference<Object>> CELL_BY_AID =
            Collections.synchronizedMap(new LinkedHashMap<String, WeakReference<Object>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, WeakReference<Object>> eldest) {
                    return size() > 16;
                }
            });
    private static final WeakHashMap<ViewGroup, Boolean> SEEK_CONTROLLERS = new WeakHashMap<ViewGroup, Boolean>();
    private static final ConcurrentHashMap<Class<?>, Field> RECT_FIELD_BY_CLASS =
            new ConcurrentHashMap<Class<?>, Field>();
    private static final ExecutorService CHAPTER_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler UI_HANDLER = new Handler(Looper.getMainLooper());

    private static volatile String activeAid = "";
    private static volatile Aweme activeAweme;
    private static volatile long activeDurationMs = 15_000L;
    private static volatile long activeCurrentMs = 0L;
    private static volatile int activeHighlightedIdx = -1;
    private static volatile Runnable pendingCalloutDismiss;

    private VideoChaptersHelper() {}

    static void onSeekBarBound(final Object controller) {
        if (!(controller instanceof ViewGroup)) return;
        final ViewGroup vg = (ViewGroup) controller;
        synchronized (SEEK_CONTROLLERS) {
            SEEK_CONTROLLERS.put(vg, Boolean.TRUE);
        }
        UI_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                attachAndRefreshController(vg);
            }
        });
    }

    static void onCellBound(
            final Object cell,
            final Aweme aweme,
            final String aid,
            final long durationMs,
            final long generation
    ) {
        if (cell == null || aid == null || aid.trim().isEmpty()) return;
        final String cleanAid = aid.trim();
        CELL_BY_AID.put(cleanAid, new WeakReference<Object>(cell));
        activeAid = cleanAid;
        activeAweme = aweme;
        activeDurationMs = Math.max(1_000L, durationMs);
        activeCurrentMs = 0L;
        activeHighlightedIdx = -1;

        refreshSeekBarsUi();
        if (!DriggyConfig.videoChaptersEnabled()) {
            return;
        }

        List<AdAiClient.VideoChapter> cached = CHAPTERS_CACHE.get(cleanAid);
        if (cached != null) {
            return;
        }
        if (!FETCH_IN_FLIGHT.add(cleanAid)) {
            return;
        }

        CHAPTER_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!AdAiClient.isVideoInChaptersCatalogBlocking(AppContext.get(), cleanAid)) {
                        return;
                    }
                    AdAiClient.ChaptersResult res = AdAiClient.fetchChaptersSync(cleanAid);
                    if (res.ok) {
                        CHAPTERS_CACHE.put(cleanAid, res.chapters);
                        if (cleanAid.equals(activeAid) && generation == PlayerHook.currentPlaybackGen()) {
                            Object curCell = PlayerHook.currentActiveCell();
                            long posMs = curCell != null ? Math.max(0L, PlayerHook.queryPlayerPositionMs(curCell)) : 0L;
                            activeCurrentMs = posMs;
                            refreshSeekBarsUi();
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка фоновой загрузки частей видео", t);
                } finally {
                    FETCH_IN_FLIGHT.remove(cleanAid);
                }
            }
        });
    }

    static void onProgress(final Object cell, final String aid, final long currentMs) {
        if (cell == null || aid == null || !DriggyConfig.videoChaptersEnabled()) return;
        if (!aid.equals(activeAid)) return;
        activeCurrentMs = Math.max(0L, currentMs);
        List<AdAiClient.VideoChapter> chapters = CHAPTERS_CACHE.get(aid);
        if (chapters == null || chapters.isEmpty()) return;

        int newIdx = findActiveChapterIndex(chapters, currentMs);
        if (newIdx != activeHighlightedIdx) {
            activeHighlightedIdx = newIdx;
            invalidateAttachedSeekBars();
        }
    }

    static void refreshSeekBarsUi() {
        UI_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                List<ViewGroup> targets;
                synchronized (SEEK_CONTROLLERS) {
                    targets = new ArrayList<ViewGroup>(SEEK_CONTROLLERS.keySet());
                }
                for (int i = 0; i < targets.size(); i++) {
                    attachAndRefreshController(targets.get(i));
                }
                if (targets.isEmpty()) {
                    tryAttachFromTopActivity();
                }
            }
        });
    }

    private static void invalidateAttachedSeekBars() {
        UI_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                List<ViewGroup> targets;
                synchronized (SEEK_CONTROLLERS) {
                    targets = new ArrayList<ViewGroup>(SEEK_CONTROLLERS.keySet());
                }
                for (int i = 0; i < targets.size(); i++) {
                    SeekBar sb = findSeekBar(targets.get(i));
                    if (sb != null && sb.isAttachedToWindow()) {
                        Object tag = sb.getTag(TAG_OVERLAY_OBJ);
                        if (tag instanceof Drawable) {
                            ((Drawable) tag).invalidateSelf();
                        }
                        sb.invalidate();
                    }
                }
            }
        });
    }

    private static void tryAttachFromTopActivity() {
        try {
            Activity act = DriggySettingsInjector.currentTopActivity();
            if (act == null || act.getWindow() == null) return;
            View decor = act.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) return;
            SeekBar sb = findSeekBar((ViewGroup) decor);
            if (sb != null && sb.getParent() instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) sb.getParent();
                synchronized (SEEK_CONTROLLERS) {
                    SEEK_CONTROLLERS.put(vg, Boolean.TRUE);
                }
                attachAndRefreshController(vg);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void attachAndRefreshController(ViewGroup vg) {
        if (vg == null) return;
        final SeekBar sb = findSeekBar(vg);
        if (sb == null) return;

        try {
            Object existing = sb.getTag(TAG_OVERLAY_OBJ);
            final ChapterDotsOverlay overlay;
            if (existing instanceof ChapterDotsOverlay) {
                overlay = (ChapterDotsOverlay) existing;
            } else {
                overlay = new ChapterDotsOverlay(sb);
                sb.getOverlay().add(overlay);
                sb.setTag(TAG_OVERLAY_OBJ, overlay);
                sb.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(
                            View v, int left, int top, int right, int bottom,
                            int oldLeft, int oldTop, int oldRight, int oldBottom
                    ) {
                        overlay.setBounds(0, 0, v.getWidth(), v.getHeight());
                        overlay.invalidateSelf();
                    }
                });
            }
            overlay.setBounds(0, 0, sb.getWidth(), sb.getHeight());
            overlay.invalidateSelf();

            if (!Boolean.TRUE.equals(sb.getTag(TAG_TOUCH_ATTACHED))) {
                sb.setTag(TAG_TOUCH_ATTACHED, Boolean.TRUE);
                sb.setOnTouchListener(new ChapterSeekTouchListener(sb));
            }
            sb.invalidate();
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка привязки точек глав к полосе видео", t);
        }
    }

    private static SeekBar findSeekBar(ViewGroup root) {
        if (root == null) return null;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof SeekBar) {
                return (SeekBar) child;
            }
            if (child instanceof ViewGroup) {
                SeekBar nested = findSeekBar((ViewGroup) child);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    // ------------------- Расчёт позиций и отрисовка точек на полосе видео

    private static List<AdAiClient.VideoChapter> currentActiveChapters() {
        if (!DriggyConfig.videoChaptersEnabled()) {
            return Collections.emptyList();
        }
        String aid = activeAid;
        if (aid == null || aid.isEmpty()) return Collections.emptyList();
        List<AdAiClient.VideoChapter> list = CHAPTERS_CACHE.get(aid);
        return list != null ? list : Collections.<AdAiClient.VideoChapter>emptyList();
    }

    private static List<DotPoint> computeDotPoints(
            List<AdAiClient.VideoChapter> chapters,
            long durMs,
            SeekBar sb
    ) {
        if (chapters == null || chapters.isEmpty() || durMs <= 0L || sb == null) {
            return Collections.emptyList();
        }
        int w = sb.getWidth();
        int padL = sb.getPaddingLeft();
        int padR = sb.getPaddingRight();
        int trackW = w - padL - padR;
        if (trackW <= 0) return Collections.emptyList();

        float margin = dpF(sb.getContext(), 4.8f);
        float minX = padL + Math.min(margin, trackW * 0.25f);
        float maxX = (w - padR) - Math.min(margin, trackW * 0.25f);

        List<DotPoint> pts = new ArrayList<DotPoint>(chapters.size());
        for (int i = 0; i < chapters.size(); i++) {
            AdAiClient.VideoChapter ch = chapters.get(i);
            if (i == 0 && ch.startMs <= MIN_CHAPTER_START_THRESHOLD_MS && chapters.size() < 2) {
                continue;
            }
            float frac = Math.max(0f, Math.min(1f, ch.startMs / (float) durMs));
            float rawX = padL + frac * trackW;
            float clampedX = Math.max(minX, Math.min(maxX, rawX));
            pts.add(new DotPoint(i, ch, clampedX));
        }
        return pts;
    }

    private static float resolveTrackCenterY(SeekBar sb) {
        if (sb == null) return 0f;
        try {
            Drawable pd = sb.getProgressDrawable();
            if (pd != null) {
                Field rfField = RECT_FIELD_BY_CLASS.get(pd.getClass());
                if (rfField == null && !RECT_FIELD_BY_CLASS.containsKey(pd.getClass())) {
                    for (Class<?> c = pd.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                        for (Field f : c.getDeclaredFields()) {
                            if (f.getType() == RectF.class) {
                                f.setAccessible(true);
                                RECT_FIELD_BY_CLASS.putIfAbsent(pd.getClass(), f);
                                rfField = f;
                                break;
                            }
                        }
                        if (rfField != null) break;
                    }
                }
                if (rfField != null) {
                    Object val = rfField.get(pd);
                    if (val instanceof RectF) {
                        RectF rf = (RectF) val;
                        if (rf.bottom > rf.top && rf.bottom <= sb.getHeight() * 1.5f) {
                            return sb.getPaddingTop() + rf.centerY();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.getHeight() * 0.5f;
    }

    private static final class DotPoint {
        final int chapterIndex;
        final AdAiClient.VideoChapter chapter;
        final float x;

        DotPoint(int chapterIndex, AdAiClient.VideoChapter chapter, float x) {
            this.chapterIndex = chapterIndex;
            this.chapter = chapter;
            this.x = x;
        }
    }

    private static final class ChapterDotsOverlay extends Drawable {
        private final WeakReference<SeekBar> seekBarRef;
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ChapterDotsOverlay(SeekBar sb) {
            this.seekBarRef = new WeakReference<SeekBar>(sb);
            haloPaint.setStyle(Paint.Style.FILL);
            fillPaint.setStyle(Paint.Style.FILL);
            ringPaint.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas canvas) {
            SeekBar sb = seekBarRef.get();
            if (sb == null || !sb.isShown() || sb.getAlpha() <= 0.02f) return;
            List<AdAiClient.VideoChapter> chapters = currentActiveChapters();
            if (chapters.isEmpty()) return;

            int w = sb.getWidth();
            int h = sb.getHeight();
            if (w <= 0 || h <= 0) return;

            List<DotPoint> pts = computeDotPoints(chapters, activeDurationMs, sb);
            if (pts.isEmpty()) return;

            Context ctx = sb.getContext();
            DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(ctx);
            float cy = resolveTrackCenterY(sb);
            int activeIdx = findActiveChapterIndex(chapters, activeCurrentMs);

            float rBase = dpF(ctx, 3.0f);
            float rActive = dpF(ctx, 3.9f);
            float haloPad = dpF(ctx, 1.3f);
            float ringStroke = dpF(ctx, 1.2f);
            ringPaint.setStrokeWidth(ringStroke);

            for (int i = 0; i < pts.size(); i++) {
                DotPoint pt = pts.get(i);
                boolean active = pt.chapterIndex == activeIdx;
                float r = active ? rActive : rBase;

                haloPaint.setColor(0xD80E1116);
                canvas.drawCircle(pt.x, cy, r + haloPad, haloPaint);

                if (active) {
                    fillPaint.setColor(spec.accent);
                    canvas.drawCircle(pt.x, cy, r, fillPaint);
                    ringPaint.setColor(0xFFFFFFFF);
                    canvas.drawCircle(pt.x, cy, Math.max(1f, r - ringStroke * 0.3f), ringPaint);
                } else {
                    fillPaint.setColor(0xFFF7F8FA);
                    canvas.drawCircle(pt.x, cy, r, fillPaint);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class ChapterSeekTouchListener implements View.OnTouchListener {
        private final WeakReference<SeekBar> seekBarRef;
        private int candidateIndex = -1;
        private float downX;
        private float downY;
        private boolean moved;
        private boolean handlingSyntheticCancel;

        ChapterSeekTouchListener(SeekBar sb) {
            this.seekBarRef = new WeakReference<SeekBar>(sb);
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (handlingSyntheticCancel || !(v instanceof SeekBar)) {
                return false;
            }
            SeekBar sb = seekBarRef.get();
            if (sb == null || !DriggyConfig.videoChaptersEnabled()) {
                return false;
            }
            List<AdAiClient.VideoChapter> chapters = currentActiveChapters();
            if (chapters.isEmpty()) {
                candidateIndex = -1;
                return false;
            }

            int action = ev.getActionMasked();
            float slopPx = dpF(sb.getContext(), 10f);

            if (action == MotionEvent.ACTION_DOWN) {
                candidateIndex = findNearestDotIndex(chapters, activeDurationMs, sb, ev.getX());
                downX = ev.getX();
                downY = ev.getY();
                moved = false;
                return false;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (candidateIndex >= 0 && !moved) {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if ((dx * dx + dy * dy) > (slopPx * slopPx)) {
                        moved = true;
                        candidateIndex = -1;
                    }
                }
                return false;
            }

            if (action == MotionEvent.ACTION_CANCEL) {
                candidateIndex = -1;
                moved = false;
                return false;
            }

            if (action == MotionEvent.ACTION_UP && candidateIndex >= 0 && !moved) {
                int targetIdx = candidateIndex;
                candidateIndex = -1;
                if (targetIdx >= 0 && targetIdx < chapters.size()) {
                    AdAiClient.VideoChapter ch = chapters.get(targetIdx);
                    handlingSyntheticCancel = true;
                    try {
                        MotionEvent cancel = MotionEvent.obtain(ev);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        sb.onTouchEvent(cancel);
                        cancel.recycle();
                    } finally {
                        handlingSyntheticCancel = false;
                    }

                    long dur = Math.max(1_000L, activeDurationMs);
                    float pct = Math.max(0f, Math.min(99.5f, (ch.startMs * 100f) / dur));
                    Object cell = resolveCellForAid(activeAid);
                    PlayerHook.seekPercent(cell, pct);
                    activeCurrentMs = ch.startMs;
                    activeHighlightedIdx = targetIdx;
                    sb.invalidate();

                    showChapterJumpCallout(sb, targetIdx, ch, chapters, dur);
                    return true;
                }
            }

            candidateIndex = -1;
            moved = false;
            return false;
        }
    }

    private static Object resolveCellForAid(String aid) {
        if (aid != null && !aid.isEmpty()) {
            WeakReference<Object> ref = CELL_BY_AID.get(aid);
            if (ref != null) {
                Object cell = ref.get();
                if (cell != null) return cell;
            }
        }
        return PlayerHook.currentActiveCell();
    }

    private static int findNearestDotIndex(
            List<AdAiClient.VideoChapter> chapters,
            long durMs,
            SeekBar sb,
            float touchX
    ) {
        List<DotPoint> pts = computeDotPoints(chapters, durMs, sb);
        if (pts.isEmpty()) return -1;
        float hitRadius = dpF(sb.getContext(), 20f);
        int bestIdx = -1;
        float bestDist = hitRadius;
        for (int i = 0; i < pts.size(); i++) {
            DotPoint pt = pts.get(i);
            float dist = Math.abs(touchX - pt.x);
            if (dist <= bestDist) {
                bestDist = dist;
                bestIdx = pt.chapterIndex;
            }
        }
        return bestIdx;
    }

    private static void showChapterJumpCallout(
            final SeekBar sb,
            final int index,
            final AdAiClient.VideoChapter ch,
            final List<AdAiClient.VideoChapter> chapters,
            final long durMs
    ) {
        final Activity host = resolveActivity(sb.getContext());
        if (host == null || host.getWindow() == null) return;
        View decorView = host.getWindow().getDecorView();
        if (!(decorView instanceof ViewGroup)) return;
        final ViewGroup decor = (ViewGroup) decorView;

        try {
            if (pendingCalloutDismiss != null) {
                UI_HANDLER.removeCallbacks(pendingCalloutDismiss);
                pendingCalloutDismiss = null;
            }
            View old = decor.findViewWithTag(CALLOUT_TAG);
            if (old != null) decor.removeView(old);

            DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(host);
            LinearLayout pill = new LinearLayout(host);
            pill.setTag(CALLOUT_TAG);
            pill.setOrientation(LinearLayout.HORIZONTAL);
            pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setPadding(dp(host, 14), dp(host, 8), dp(host, 14), dp(host, 8));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE813161B);
            bg.setCornerRadius(dp(host, 999));
            bg.setStroke(Math.max(1, dp(host, 1)), DriggyUiTheme.applyAlpha(spec.accent, 0.72f));
            pill.setBackground(bg);

            TextView badge = new TextView(host);
            badge.setText(String.valueOf(index + 1));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badge.setTextColor(spec.onAccent);
            badge.setGravity(Gravity.CENTER);
            int badgeSize = dp(host, 20);
            GradientDrawable bBg = new GradientDrawable();
            bBg.setColor(spec.accent);
            bBg.setShape(GradientDrawable.OVAL);
            badge.setBackground(bBg);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(badgeSize, badgeSize);
            bLp.rightMargin = dp(host, 8);
            pill.addView(badge, bLp);

            TextView label = new TextView(host);
            label.setText(ch.title + " · " + formatSec(ch.startMs));
            label.setTextColor(0xFFF6F7FB);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setSingleLine(true);
            label.setMaxLines(1);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMaxWidth(dp(host, 230));
            pill.addView(label);

            final Object curCell = resolveCellForAid(activeAid);
            pill.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (pendingCalloutDismiss != null) {
                        UI_HANDLER.removeCallbacks(pendingCalloutDismiss);
                        pendingCalloutDismiss = null;
                    }
                    decor.removeView(v);
                    if (BadgeHook.isCurrentUserTesterOrDeveloper(host) && DriggyConfig.chaptersEditorEnabled()) {
                        openTesterEditorSheet(host, curCell, activeAweme, activeAid, durMs);
                    } else {
                        openViewerChaptersSheet(host, curCell, chapters, durMs);
                    }
                }
            });

            int[] sbLoc = new int[2];
            sb.getLocationInWindow(sbLoc);
            int decorH = decor.getHeight() > 0 ? decor.getHeight() : host.getResources().getDisplayMetrics().heightPixels;
            int bottomMargin = Math.max(dp(host, 84), (decorH - sbLoc[1]) + dp(host, 10));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = bottomMargin;
            pill.setAlpha(0f);
            pill.setTranslationY(dp(host, 6));
            decor.addView(pill, lp);
            pill.animate().alpha(1f).translationY(0f).setDuration(150L).start();

            final WeakReference<View> pillRef = new WeakReference<View>(pill);
            Runnable dismiss = new Runnable() {
                @Override
                public void run() {
                    final View target = pillRef.get();
                    if (target == null || target.getParent() != decor) return;
                    target.animate().alpha(0f).setDuration(220L).withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (target.getParent() == decor) decor.removeView(target);
                        }
                    }).start();
                }
            };
            pendingCalloutDismiss = dismiss;
            UI_HANDLER.postDelayed(dismiss, 2400L);
        } catch (Throwable ignored) {
        }
    }

    private static int findActiveChapterIndex(List<AdAiClient.VideoChapter> chapters, long curMs) {
        for (int i = 0; i < chapters.size(); i++) {
            AdAiClient.VideoChapter ch = chapters.get(i);
            if (ch != null && curMs >= Math.max(0L, ch.startMs - 150L) && curMs < ch.endMs) {
                return i;
            }
        }
        return -1;
    }

    // ------------------- Вход из «Поделиться» -> «Разбить на части»

    static void openFromShareSheet(
            final Context ctx,
            final Aweme aweme,
            final String aid,
            final long rawDurationMs
    ) {
        final Activity host = resolveActivity(ctx);
        if (host == null || host.isFinishing() || host.isDestroyed() || aid == null || aid.trim().isEmpty()) {
            return;
        }
        final String cleanAid = aid.trim();
        WeakReference<Object> ref = CELL_BY_AID.get(cleanAid);
        final Object cell = (ref != null && ref.get() != null) ? ref.get() : PlayerHook.currentActiveCell();

        if (BadgeHook.isCurrentUserTesterOrDeveloper(host) && DriggyConfig.chaptersEditorEnabled()) {
            openTesterEditorSheet(host, cell, aweme, cleanAid, rawDurationMs);
            return;
        }

        List<AdAiClient.VideoChapter> cached = CHAPTERS_CACHE.get(cleanAid);
        if (cached != null && !cached.isEmpty()) {
            openViewerChaptersSheet(host, cell, cached, rawDurationMs);
            return;
        }

        DriggyUiTheme.showSnackbar(host, "Проверяем готовые части видео...");
        CHAPTER_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final AdAiClient.ChaptersResult res = AdAiClient.isVideoInChaptersCatalogBlocking(AppContext.get(), cleanAid)
                        ? AdAiClient.fetchChaptersSync(cleanAid)
                        : null;
                if (res != null && res.ok && !res.chapters.isEmpty()) {
                    CHAPTERS_CACHE.put(cleanAid, res.chapters);
                    if (cleanAid.equals(activeAid)) refreshSeekBarsUi();
                }
                UI_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (host.isFinishing() || host.isDestroyed()) return;
                        if (res != null && res.ok && !res.chapters.isEmpty()) {
                            openViewerChaptersSheet(host, cell, res.chapters, rawDurationMs);
                        } else {
                            DriggyUiTheme.showSnackbar(
                                    host,
                                    "Части пока не добавлены. Создавать и менять их могут тестеры и разработчики."
                            );
                        }
                    }
                });
            }
        });
    }

    private static void openViewerChaptersSheet(
            final Activity host,
            final Object cell,
            final List<AdAiClient.VideoChapter> chapters,
            final long rawDurationMs
    ) {
        final DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(host);
        final LinearLayout content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] sheetRef = new Dialog[1];
        for (int i = 0; i < chapters.size(); i++) {
            final AdAiClient.VideoChapter ch = chapters.get(i);
            LinearLayout card = new LinearLayout(host);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(host, 14), dp(host, 10), dp(host, 14), dp(host, 10));
            card.setBackground(DriggyUiTheme.makeGroupedRowBackground(host, spec, i, chapters.size(), false));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = i == 0 ? 0 : dp(host, 2);
            card.setLayoutParams(lp);

            TextView titleTv = new TextView(host);
            titleTv.setText((i + 1) + ". " + ch.title);
            titleTv.setTextColor(spec.text);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            card.addView(titleTv);

            TextView timeTv = new TextView(host);
            timeTv.setText(formatSec(ch.startMs) + " — " + formatSec(ch.endMs));
            timeTv.setTextColor(spec.accent);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            timeTv.setPadding(0, dp(host, 2), 0, 0);
            card.addView(timeTv);

            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Object targetCell = cell != null ? cell : PlayerHook.currentActiveCell();
                    long dur = rawDurationMs > 0L ? rawDurationMs : 15_000L;
                    float pct = Math.max(0f, Math.min(99.5f, (ch.startMs * 100f) / dur));
                    PlayerHook.seekPercent(targetCell, pct);
                    activeCurrentMs = ch.startMs;
                    invalidateAttachedSeekBars();
                    if (sheetRef[0] != null) sheetRef[0].dismiss();
                }
            });
            content.addView(card);
        }
        sheetRef[0] = DriggyUiTheme.showBottomSheet(host, spec, "Части видео", content);
    }

    // ------------------- Редактор частей видео (только тестер или разработчик)

    static void openTesterEditorSheet(
            final Context ctx,
            final Object cell,
            final Aweme aweme,
            final String aid,
            final long rawDurationMs
    ) {
        final Activity host = resolveActivity(ctx);
        if (host == null || host.isFinishing() || host.isDestroyed()) return;

        if (!BadgeHook.isCurrentUserTesterOrDeveloper(host)) {
            DriggyUiTheme.showSnackbar(
                    host,
                    "Создавать и менять части могут пользователи со значком тестера или разработчика"
            );
            return;
        }
        if (!DriggyConfig.chaptersEditorEnabled()) {
            DriggyUiTheme.showSnackbar(
                    host,
                    "Включите редактор частей видео в настройках Driggy («Дополнительно»)."
            );
            return;
        }

        final String selfUid = BadgeHook.currentUidForActions();
        if (selfUid == null || selfUid.isEmpty()) {
            DriggyUiTheme.showSnackbar(host, "Откройте профиль, чтобы определить номер аккаунта");
            return;
        }

        final long durMs = Math.max(5_000L, rawDurationMs);
        final DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(host);
        final List<AdAiClient.VideoChapter> working = new ArrayList<AdAiClient.VideoChapter>();
        List<AdAiClient.VideoChapter> initial = CHAPTERS_CACHE.get(aid);
        if (initial != null) working.addAll(initial);

        final LinearLayout content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);

        TextView subtitle = new TextView(host);
        subtitle.setText("Разбейте ролик через ИИ или вручную — на полосе видео появятся точки перехода для всех зрителей.");
        subtitle.setTextColor(spec.mutedText);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        subtitle.setLineSpacing(0f, 1.25f);
        subtitle.setPadding(0, 0, 0, dp(host, 12));
        content.addView(subtitle);

        final LinearLayout topActions = new LinearLayout(host);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        final TextView aiBtn = DriggyUiTheme.makePrimaryButton(
                host, spec, working.isEmpty() ? "Разбить с ИИ" : "Переразбить ИИ", null);
        LinearLayout.LayoutParams aiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aiLp.rightMargin = dp(host, 8);
        topActions.addView(aiBtn, aiLp);

        final TextView addBtn = DriggyUiTheme.makeTonalButton(host, spec, "+ Часть", null);
        topActions.addView(addBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(topActions);

        final LinearLayout progressRow = new LinearLayout(host);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setPadding(0, dp(host, 10), 0, dp(host, 4));
        progressRow.setVisibility(View.GONE);
        ProgressBar pb = new ProgressBar(host);
        progressRow.addView(pb, new LinearLayout.LayoutParams(dp(host, 20), dp(host, 20)));
        final TextView progressTv = new TextView(host);
        progressTv.setTextColor(spec.accent);
        progressTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        progressTv.setPadding(dp(host, 10), 0, 0, 0);
        progressRow.addView(progressTv);
        content.addView(progressRow);

        final LinearLayout listContainer = new LinearLayout(host);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lcLp.topMargin = dp(host, 12);
        content.addView(listContainer, lcLp);

        final TextView saveBtn = DriggyUiTheme.makePrimaryButton(host, spec, "Сохранить для всех", null);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(host, 12);
        content.addView(saveBtn, sLp);

        final Dialog[] sheetRef = new Dialog[1];
        final Runnable[] renderListRef = new Runnable[1];

        renderListRef[0] = new Runnable() {
            @Override
            public void run() {
                listContainer.removeAllViews();
                if (working.isEmpty()) {
                    TextView empty = new TextView(host);
                    empty.setText("Частей пока нет. Нажмите «Разбить с ИИ» или добавьте первую часть вручную.");
                    empty.setTextColor(spec.mutedText);
                    empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                    empty.setPadding(dp(host, 4), dp(host, 6), dp(host, 4), dp(host, 6));
                    listContainer.addView(empty);
                    return;
                }
                for (int i = 0; i < working.size(); i++) {
                    final int idx = i;
                    final AdAiClient.VideoChapter ch = working.get(i);

                    LinearLayout row = new LinearLayout(host);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setMinimumHeight(dp(host, 56));
                    row.setPadding(dp(host, 12), dp(host, 10), dp(host, 10), dp(host, 10));
                    row.setBackground(DriggyUiTheme.makeGroupedRowBackground(
                            host, spec, i, working.size(), false));
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = i < working.size() - 1 ? dp(host, 2) : dp(host, 6);
                    row.setLayoutParams(rLp);

                    LinearLayout col = new LinearLayout(host);
                    col.setOrientation(LinearLayout.VERTICAL);

                    TextView tvTitle = new TextView(host);
                    tvTitle.setText((idx + 1) + ". " + ch.title);
                    tvTitle.setTextColor(spec.text);
                    tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    col.addView(tvTitle);

                    TextView tvTime = new TextView(host);
                    tvTime.setText(formatSec(ch.startMs) + " – " + formatSec(ch.endMs));
                    tvTime.setTextColor(spec.mutedText);
                    tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    col.addView(tvTime);

                    col.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            Object targetCell = cell != null ? cell : PlayerHook.currentActiveCell();
                            float pct = Math.max(0f, Math.min(99.5f, (ch.startMs * 100f) / durMs));
                            PlayerHook.seekPercent(targetCell, pct);
                        }
                    });
                    row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView editBtn = DriggyUiTheme.makeTonalButton(host, spec, "Изм.", new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openChapterEditDialog(host, spec, durMs, working, idx, renderListRef[0]);
                        }
                    });
                    row.addView(editBtn);
                    listContainer.addView(row);
                }
            }
        };
        renderListRef[0].run();

        addBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Object targetCell = cell != null ? cell : PlayerHook.currentActiveCell();
                long cur = targetCell != null ? Math.max(0L, PlayerHook.queryPlayerPositionMs(targetCell)) : 0L;
                long start = Math.min(Math.max(0L, durMs - 2000L), cur);
                long end = Math.min(durMs, start + Math.max(3000L, (durMs - start) / 2));
                working.add(new AdAiClient.VideoChapter(start, end, "Часть " + (working.size() + 1)));
                int newIdx = working.size() - 1;
                renderListRef[0].run();
                openChapterEditDialog(host, spec, durMs, working, newIdx, renderListRef[0]);
            }
        });

        final Runnable runAiSplit = new Runnable() {
            @Override
            public void run() {
                progressRow.setVisibility(View.VISIBLE);
                progressTv.setText("Готовим кадры и делим видео с помощью ИИ...");
                aiBtn.setEnabled(false);
                saveBtn.setEnabled(false);

                final List<String> urls = aweme != null ? ShareHook.collectVideoUrls(aweme) : Collections.<String>emptyList();
                String rawCaption = "";
                try {
                    if (aweme != null && aweme.getDesc() != null) rawCaption = aweme.getDesc();
                } catch (Throwable ignored) {
                }
                final String caption = rawCaption;
                final long gen = PlayerHook.currentPlaybackGen();

                CHAPTER_EXECUTOR.execute(new Runnable() {
                    @Override
                    public void run() {
                        List<AdAiClient.FrameSample> frames = PlayerHook.extractFramesForAi(
                                urls, durMs, gen, new int[]{4, 16, 29, 43, 57, 71, 84, 95});
                        final AdAiClient.ChaptersResult res = AdAiClient.generateChaptersSync(
                                selfUid, aid, durMs, caption, frames);
                        UI_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                progressRow.setVisibility(View.GONE);
                                aiBtn.setEnabled(true);
                                saveBtn.setEnabled(true);
                                if (res.ok && !res.chapters.isEmpty()) {
                                    working.clear();
                                    working.addAll(res.chapters);
                                    CHAPTERS_CACHE.put(aid, res.chapters);
                                    refreshSeekBarsUi();
                                    aiBtn.setText("Переразбить ИИ");
                                    renderListRef[0].run();
                                    DriggyUiTheme.showSnackbar(host, "ИИ выделил частей: " + res.chapters.size());
                                } else {
                                    String err = !res.errorMessage.isEmpty()
                                            ? res.errorMessage
                                            : "Не удалось разбить видео на части";
                                    DriggyUiTheme.showSnackbar(host, err);
                                }
                            }
                        });
                    }
                });
            }
        };

        aiBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ensureChaptersConsent(host, runAiSplit);
            }
        });

        final Runnable runSaveChapters = new Runnable() {
            @Override
            public void run() {
                progressRow.setVisibility(View.VISIBLE);
                progressTv.setText("Сохраняем части на сервер для всех зрителей...");
                saveBtn.setEnabled(false);
                aiBtn.setEnabled(false);

                final List<AdAiClient.VideoChapter> snapshot = new ArrayList<AdAiClient.VideoChapter>(working);
                CHAPTER_EXECUTOR.execute(new Runnable() {
                    @Override
                    public void run() {
                        final AdAiClient.ChaptersResult res = AdAiClient.saveChaptersSync(
                                selfUid, aid, durMs, snapshot);
                        UI_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                progressRow.setVisibility(View.GONE);
                                saveBtn.setEnabled(true);
                                aiBtn.setEnabled(true);
                                if (res.ok) {
                                    CHAPTERS_CACHE.put(aid, res.chapters);
                                    refreshSeekBarsUi();
                                    if (sheetRef[0] != null) sheetRef[0].dismiss();
                                    DriggyUiTheme.showSnackbar(
                                            host,
                                            "Сохранено частей: " + res.chapters.size() + " — точки добавлены на полосу видео"
                                    );
                                } else {
                                    DriggyUiTheme.showSnackbar(
                                            host,
                                            !res.errorMessage.isEmpty() ? res.errorMessage : "Не удалось сохранить части"
                                    );
                                }
                            }
                        });
                    }
                });
            }
        };

        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ensureChaptersConsent(host, runSaveChapters);
            }
        });

        sheetRef[0] = DriggyUiTheme.showBottomSheet(host, spec, "Разбить на части", content);
    }

    private static void ensureChaptersConsent(final Activity host, final Runnable onAllowed) {
        if (DriggyConfig.consentChaptersCreate()) {
            onAllowed.run();
            return;
        }
        DriggyUiTheme.showConsentDialog(
                host,
                DriggyUiTheme.IconKind.CHAPTERS,
                "Разрешить отправку для оглавления?",
                "Для создания и правки частей на сервер Driggy (а при авторазбивке — и в Google) отправляются ваш номер аккаунта, несколько кадров и описание ролика. Готовые части станут видны всем зрителям.",
                new Runnable() {
                    @Override
                    public void run() {
                        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_CHAPTERS_CREATE, true);
                        onAllowed.run();
                    }
                },
                null
        );
    }

    private static void openChapterEditDialog(
            final Activity host,
            final DriggyUiTheme.Spec spec,
            final long durMs,
            final List<AdAiClient.VideoChapter> working,
            final int index,
            final Runnable onUpdated
    ) {
        if (index < 0 || index >= working.size()) return;
        AdAiClient.VideoChapter current = working.get(index);

        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);

        final EditText etTitle = makeStyledField(host, spec, "Название части", current.title,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        form.addView(etTitle);

        LinearLayout timeRow = new LinearLayout(host);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(host, 10);

        final EditText etStart = makeStyledField(host, spec, "Начало (сек)",
                String.valueOf(Math.round(current.startMs / 1000.0)), InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.rightMargin = dp(host, 8);
        timeRow.addView(etStart, sLp);

        final EditText etEnd = makeStyledField(host, spec, "Конец (сек)",
                String.valueOf(Math.round(current.endMs / 1000.0)), InputType.TYPE_CLASS_NUMBER);
        timeRow.addView(etEnd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        form.addView(timeRow, trLp);

        DriggyUiTheme.showDialog(
                host,
                spec,
                null,
                "Редактировать часть",
                "Укажите название и границы в секундах (до " + Math.round(durMs / 1000.0) + " с).",
                form,
                "Применить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        String title = etTitle.getText().toString().trim();
                        if (title.isEmpty()) {
                            DriggyUiTheme.showSnackbar(host, "Введите название части");
                            return false;
                        }
                        long startSec = parseSec(etStart.getText().toString(), 0L);
                        long endSec = parseSec(etEnd.getText().toString(), Math.max(1L, Math.round(durMs / 1000.0)));
                        long sMs = Math.max(0L, Math.min(durMs - 500L, startSec * 1000L));
                        long eMs = Math.max(sMs + 500L, Math.min(durMs, endSec * 1000L));
                        working.set(index, new AdAiClient.VideoChapter(sMs, eMs, title));
                        if (onUpdated != null) onUpdated.run();
                        return true;
                    }
                },
                "Удалить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        if (index >= 0 && index < working.size()) {
                            working.remove(index);
                            if (onUpdated != null) onUpdated.run();
                        }
                        return true;
                    }
                }
        );
    }

    private static EditText makeStyledField(Context ctx, DriggyUiTheme.Spec spec, String hint, String value, int inputType) {
        EditText et = new EditText(ctx);
        et.setInputType(inputType);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(spec.text);
        et.setHintTextColor(spec.mutedText);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setMinimumHeight(dp(ctx, 48));
        et.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(spec.cardAlt);
        bg.setCornerRadius(dp(ctx, spec.smallRadiusDp));
        bg.setStroke(Math.max(1, dp(ctx, 1)), spec.stroke);
        et.setBackground(bg);
        return et;
    }

    private static long parseSec(String raw, long fallback) {
        try {
            return Long.parseLong(raw.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String formatSec(long ms) {
        long sec = Math.max(0L, Math.round(ms / 1000.0));
        long m = sec / 60L;
        long s = sec % 60L;
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private static Activity resolveActivity(Context ctx) {
        Activity a = DriggyUiTheme.findActivity(ctx);
        if (a != null && !a.isFinishing() && !a.isDestroyed()) return a;
        return DriggySettingsInjector.currentTopActivity();
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    private static float dpF(Context ctx, float dp) {
        return dp * ctx.getResources().getDisplayMetrics().density;
    }
}
