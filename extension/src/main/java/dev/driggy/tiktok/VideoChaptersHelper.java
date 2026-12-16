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
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.ss.android.ugc.aweme.feed.model.Aweme;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Управляет разделением видеороликов на смысловые части (ИИ-главы):
 * - отображает готовые главы для всех пользователей поверх ролика;
 * - разрешает создание, перегенерацию через ИИ и ручное редактирование частей
 *   пользователям со значком {@code tester} или {@code developer} (бета-функция).
 */
final class VideoChaptersHelper {

    private static final String TAG = "DriggyChapters";
    private static final String BAR_VIEW_TAG = "DRIGGY_CHAPTER_BAR";
    private static final int TAG_BOUND_AID = 0x44524341; // "DRCA"
    private static final long MIN_SPLITTABLE_MS = 7_000L;

    private static final Map<String, List<AdAiClient.VideoChapter>> CHAPTERS_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<AdAiClient.VideoChapter>>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<AdAiClient.VideoChapter>> eldest) {
                    return size() > 64;
                }
            });
    private static final Set<String> FETCH_IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService CHAPTER_EXECUTOR = Executors.newSingleThreadExecutor();

    private VideoChaptersHelper() {}

    static void onCellBound(
            final Object cell,
            final Aweme aweme,
            final String aid,
            final long durationMs,
            final long generation
    ) {
        if (cell == null || aid == null || aid.trim().isEmpty()) return;
        if (!DriggyConfig.videoChaptersEnabled()) {
            hideBarOnUi(cell, aid);
            return;
        }

        final String cleanAid = aid.trim();
        final List<AdAiClient.VideoChapter> cached = CHAPTERS_CACHE.get(cleanAid);
        postRenderBar(cell, aweme, cleanAid, durationMs, cached != null ? cached : Collections.<AdAiClient.VideoChapter>emptyList(), 0L);

        if (cached != null) {
            return;
        }
        if (!FETCH_IN_FLIGHT.add(cleanAid)) {
            return;
        }

        final WeakReference<Object> cellRef = new WeakReference<Object>(cell);
        CHAPTER_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    AdAiClient.ChaptersResult res = AdAiClient.fetchChaptersSync(cleanAid);
                    if (res.ok) {
                        CHAPTERS_CACHE.put(cleanAid, res.chapters);
                        final Object targetCell = cellRef.get();
                        if (targetCell != null && generation == PlayerHook.currentPlaybackGen()) {
                            long posMs = Math.max(0L, PlayerHook.queryPlayerPositionMs(targetCell));
                            postRenderBar(targetCell, aweme, cleanAid, durationMs, res.chapters, posMs);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка фоновой загрузки глав видео", t);
                } finally {
                    FETCH_IN_FLIGHT.remove(cleanAid);
                }
            }
        });
    }

    static void onProgress(final Object cell, final String aid, final long currentMs) {
        if (cell == null || aid == null || !DriggyConfig.videoChaptersEnabled()) return;
        List<AdAiClient.VideoChapter> chapters = CHAPTERS_CACHE.get(aid);
        if (chapters == null || chapters.isEmpty()) return;

        ViewGroup container = resolveCellRootContainer(cell);
        if (container == null) return;
        View bar = container.findViewWithTag(BAR_VIEW_TAG);
        if (bar == null || bar.getVisibility() != View.VISIBLE) return;
        if (!aid.equals(bar.getTag(TAG_BOUND_AID))) return;

        updateActivePillHighlight(bar, chapters, currentMs);
    }

    private static void hideBarOnUi(final Object cell, final String aid) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                ViewGroup container = resolveCellRootContainer(cell);
                if (container == null) return;
                View existing = container.findViewWithTag(BAR_VIEW_TAG);
                if (existing != null) {
                    existing.setTag(TAG_BOUND_AID, aid);
                    existing.setVisibility(View.GONE);
                }
            }
        });
    }

    private static void postRenderBar(
            final Object cell,
            final Aweme aweme,
            final String aid,
            final long durationMs,
            final List<AdAiClient.VideoChapter> chapters,
            final long currentMs
    ) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                renderBarInternal(cell, aweme, aid, durationMs, chapters, currentMs);
            }
        });
    }

    private static void renderBarInternal(
            final Object cell,
            final Aweme aweme,
            final String aid,
            final long durationMs,
            final List<AdAiClient.VideoChapter> chapters,
            final long currentMs
    ) {
        try {
            ViewGroup root = resolveCellRootContainer(cell);
            if (root == null) return;
            final Context ctx = root.getContext();
            if (ctx == null) return;

            boolean canEdit = BadgeHook.isCurrentUserTesterOrDeveloper(ctx);
            boolean hasChapters = chapters != null && !chapters.isEmpty();

            LinearLayout bar = findExistingBar(root);
            if (!hasChapters && (!canEdit || durationMs < MIN_SPLITTABLE_MS)) {
                if (bar != null) {
                    bar.setTag(TAG_BOUND_AID, aid);
                    bar.setVisibility(View.GONE);
                }
                return;
            }

            if (bar == null) {
                bar = createBarContainer(root);
            }
            bar.setTag(TAG_BOUND_AID, aid);
            bar.removeAllViews();

            DriggyMd3.Palette m3 = DriggyMd3.currentPalette(ctx);
            int d1 = dp(ctx, 1);

            if (hasChapters) {
                HorizontalScrollView hsv = new HorizontalScrollView(ctx);
                hsv.setHorizontalScrollBarEnabled(false);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(d1 * 8, d1 * 4, d1 * 8, d1 * 4);

                for (int i = 0; i < chapters.size(); i++) {
                    final AdAiClient.VideoChapter ch = chapters.get(i);
                    boolean active = isChapterActive(ch, currentMs);
                    TextView pill = makeChapterPill(
                            ctx,
                            m3,
                            (i + 1) + ". " + ch.title + " · " + formatSec(ch.startMs),
                            active,
                            false
                    );
                    pill.setTag(Integer.valueOf(i));
                    pill.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            long dur = durationMs > 0L ? durationMs : 15_000L;
                            float pct = Math.max(0f, Math.min(99.5f, (ch.startMs * 100f) / dur));
                            PlayerHook.seekPercent(cell, pct);
                            Activity host = resolveActivity(ctx);
                            if (host != null) {
                                DriggyMd3.showOverlaySnackbar(
                                        host,
                                        ch.title + " (" + formatSec(ch.startMs) + ")",
                                        null, null
                                );
                            }
                        }
                    });
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    pLp.rightMargin = dp(ctx, 6);
                    row.addView(pill, pLp);
                }

                if (canEdit) {
                    TextView editBtn = makeChapterPill(ctx, m3, "✎", false, true);
                    editBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openTesterEditorSheet(ctx, cell, aweme, aid, durationMs);
                        }
                    });
                    row.addView(editBtn);
                }

                hsv.addView(row);
                bar.addView(hsv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                TextView splitPill = makeChapterPill(ctx, m3, "✦ Разбить на части (ИИ)", false, true);
                splitPill.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openTesterEditorSheet(ctx, cell, aweme, aid, durationMs);
                    }
                });
                bar.addView(splitPill);
            }

            bar.setVisibility(View.VISIBLE);
            bar.bringToFront();
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка отрисовки панели глав", t);
        }
    }

    private static void updateActivePillHighlight(
            View bar,
            List<AdAiClient.VideoChapter> chapters,
            long currentMs
    ) {
        if (!(bar instanceof LinearLayout)) return;
        LinearLayout ll = (LinearLayout) bar;
        if (ll.getChildCount() == 0 || !(ll.getChildAt(0) instanceof HorizontalScrollView)) return;
        HorizontalScrollView hsv = (HorizontalScrollView) ll.getChildAt(0);
        if (hsv.getChildCount() == 0 || !(hsv.getChildAt(0) instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) hsv.getChildAt(0);
        DriggyMd3.Palette m3 = DriggyMd3.currentPalette(bar.getContext());

        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            Object tag = child.getTag();
            if (!(tag instanceof Integer) || !(child instanceof TextView)) continue;
            int idx = ((Integer) tag).intValue();
            if (idx < 0 || idx >= chapters.size()) continue;
            boolean active = isChapterActive(chapters.get(idx), currentMs);
            styleChapterPill((TextView) child, m3, active, false);
        }
    }

    private static boolean isChapterActive(AdAiClient.VideoChapter ch, long curMs) {
        return ch != null && curMs >= Math.max(0L, ch.startMs - 150L) && curMs < ch.endMs;
    }

    private static TextView makeChapterPill(
            Context ctx,
            DriggyMd3.Palette m3,
            String text,
            boolean active,
            boolean actionChip
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setSingleLine(true);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(dp(ctx, 190));
        tv.setMinHeight(dp(ctx, 32));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 11), dp(ctx, 6), dp(ctx, 11), dp(ctx, 6));
        styleChapterPill(tv, m3, active, actionChip);
        DriggyMd3.attachPressMotion(tv);
        return tv;
    }

    private static void styleChapterPill(
            TextView tv,
            DriggyMd3.Palette m3,
            boolean active,
            boolean actionChip
    ) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(tv.getContext(), 999));
        if (active) {
            bg.setColor(m3.primary);
            bg.setStroke(0, Color.TRANSPARENT);
            tv.setTextColor(m3.onPrimary);
        } else if (actionChip) {
            bg.setColor(DriggyMd3.applyAlpha(m3.primaryContainer, 0.92f));
            bg.setStroke(Math.max(1, dp(tv.getContext(), 1)), DriggyMd3.applyAlpha(m3.primary, 0.55f));
            tv.setTextColor(m3.onPrimaryContainer);
        } else {
            bg.setColor(0xBD121418);
            bg.setStroke(Math.max(1, dp(tv.getContext(), 1)), 0x44FFFFFF);
            tv.setTextColor(0xFFF4F6FA);
        }
        tv.setBackground(bg);
    }

    private static LinearLayout findExistingBar(ViewGroup root) {
        View found = root.findViewWithTag(BAR_VIEW_TAG);
        return found instanceof LinearLayout ? (LinearLayout) found : null;
    }

    private static LinearLayout createBarContainer(ViewGroup root) {
        Context ctx = root.getContext();
        LinearLayout bar = new LinearLayout(ctx);
        bar.setTag(BAR_VIEW_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);

        int topOffset = resolveTopSafeOffset(root) + dp(ctx, 56);
        int sideMargin = dp(ctx, 12);

        if (root instanceof FrameLayout) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.setMargins(sideMargin, topOffset, sideMargin, 0);
            root.addView(bar, lp);
        } else if (root instanceof RelativeLayout) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
            lp.setMargins(sideMargin, topOffset, sideMargin, 0);
            root.addView(bar, lp);
        } else {
            ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(sideMargin, topOffset, sideMargin, 0);
            root.addView(bar, lp);
        }
        return bar;
    }

    // ------------------- Bottom Sheet редактор частей видео (только tester / developer)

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
            DriggyMd3.showOverlaySnackbar(
                    host,
                    "Редактирование частей в бета-режиме доступно только тестерам и разработчикам",
                    null, null
            );
            return;
        }

        final String selfUid = BadgeHook.currentUidForActions();
        if (selfUid == null || selfUid.isEmpty()) {
            DriggyMd3.showOverlaySnackbar(host, "Откройте профиль, чтобы определить ваш UID", null, null);
            return;
        }

        final long durMs = Math.max(5_000L, rawDurationMs);
        final DriggyMd3.Palette m3 = DriggyMd3.currentPalette(host);
        final Handler ui = new Handler(Looper.getMainLooper());
        final List<AdAiClient.VideoChapter> working = new ArrayList<AdAiClient.VideoChapter>();
        List<AdAiClient.VideoChapter> initial = CHAPTERS_CACHE.get(aid);
        if (initial != null) working.addAll(initial);

        final LinearLayout content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);

        TextView subtitle = new TextView(host);
        subtitle.setText("Бета для тестеров и разработчиков: разбейте видео через ИИ или отредактируйте части вручную — результат увидят все зрители.");
        subtitle.setTextColor(m3.onSurfaceVariant);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        subtitle.setLineSpacing(0f, 1.25f);
        subtitle.setPadding(0, 0, 0, dp(host, 12));
        content.addView(subtitle);

        final LinearLayout topActions = new LinearLayout(host);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        final TextView aiBtn = DriggyMd3.makeFilledButton(
                host, m3, working.isEmpty() ? "Разбить с ИИ" : "Переразбить ИИ", null);
        LinearLayout.LayoutParams aiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aiLp.rightMargin = dp(host, 8);
        topActions.addView(aiBtn, aiLp);

        final TextView addBtn = DriggyMd3.makeTonalButton(host, m3, "+ Часть", null);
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
        progressTv.setTextColor(m3.primary);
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

        final TextView saveBtn = DriggyMd3.makeFilledButton(host, m3, "Сохранить изменения для всех", null);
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
                    empty.setTextColor(m3.onSurfaceVariant);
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
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(m3.surfaceContainer);
                    bg.setCornerRadius(dp(host, m3.expressive ? 16 : 10));
                    row.setBackground(bg);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = dp(host, 8);
                    row.setLayoutParams(rLp);

                    LinearLayout col = new LinearLayout(host);
                    col.setOrientation(LinearLayout.VERTICAL);

                    TextView tvTitle = new TextView(host);
                    tvTitle.setText((idx + 1) + ". " + ch.title);
                    tvTitle.setTextColor(m3.onSurface);
                    tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    col.addView(tvTitle);

                    TextView tvTime = new TextView(host);
                    tvTime.setText(formatSec(ch.startMs) + " – " + formatSec(ch.endMs));
                    tvTime.setTextColor(m3.onSurfaceVariant);
                    tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    col.addView(tvTime);

                    col.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            float pct = Math.max(0f, Math.min(99.5f, (ch.startMs * 100f) / durMs));
                            PlayerHook.seekPercent(cell, pct);
                        }
                    });
                    row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView editBtn = DriggyMd3.makeOutlinedButton(host, m3, "Изм.", new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openChapterEditDialog(host, m3, durMs, working, idx, renderListRef[0]);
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
                long cur = Math.max(0L, PlayerHook.queryPlayerPositionMs(cell));
                long start = Math.min(Math.max(0L, durMs - 2000L), cur);
                long end = Math.min(durMs, start + Math.max(3000L, (durMs - start) / 2));
                working.add(new AdAiClient.VideoChapter(start, end, "Часть " + (working.size() + 1)));
                int newIdx = working.size() - 1;
                renderListRef[0].run();
                openChapterEditDialog(host, m3, durMs, working, newIdx, renderListRef[0]);
            }
        });

        aiBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                progressRow.setVisibility(View.VISIBLE);
                progressTv.setText("Извлекаем кадры и делим видео с помощью ИИ...");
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
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                progressRow.setVisibility(View.GONE);
                                aiBtn.setEnabled(true);
                                saveBtn.setEnabled(true);
                                if (res.ok && !res.chapters.isEmpty()) {
                                    working.clear();
                                    working.addAll(res.chapters);
                                    CHAPTERS_CACHE.put(aid, res.chapters);
                                    postRenderBar(cell, aweme, aid, durMs, res.chapters,
                                            Math.max(0L, PlayerHook.queryPlayerPositionMs(cell)));
                                    aiBtn.setText("Переразбить ИИ");
                                    renderListRef[0].run();
                                    DriggyMd3.showOverlaySnackbar(
                                            host,
                                            "ИИ выделил частей: " + res.chapters.size(),
                                            null, null
                                    );
                                } else {
                                    String err = !res.errorMessage.isEmpty()
                                            ? res.errorMessage
                                            : "Не удалось разбить видео на части";
                                    DriggyMd3.showOverlaySnackbar(host, err, null, null);
                                }
                            }
                        });
                    }
                });
            }
        });

        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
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
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                progressRow.setVisibility(View.GONE);
                                saveBtn.setEnabled(true);
                                aiBtn.setEnabled(true);
                                if (res.ok) {
                                    CHAPTERS_CACHE.put(aid, res.chapters);
                                    postRenderBar(cell, aweme, aid, durMs, res.chapters,
                                            Math.max(0L, PlayerHook.queryPlayerPositionMs(cell)));
                                    if (sheetRef[0] != null) sheetRef[0].dismiss();
                                    DriggyMd3.showOverlaySnackbar(
                                            host,
                                            "Сохранено частей: " + res.chapters.size() + " — теперь видят все",
                                            null, null
                                    );
                                } else {
                                    DriggyMd3.showOverlaySnackbar(
                                            host,
                                            !res.errorMessage.isEmpty() ? res.errorMessage : "Ошибка сохранения",
                                            null, null
                                    );
                                }
                            }
                        });
                    }
                });
            }
        });

        sheetRef[0] = DriggyMd3.showM3BottomSheet(host, m3, "Части видео (Бета)", content);
    }

    private static void openChapterEditDialog(
            final Activity host,
            final DriggyMd3.Palette m3,
            final long durMs,
            final List<AdAiClient.VideoChapter> working,
            final int index,
            final Runnable onUpdated
    ) {
        if (index < 0 || index >= working.size()) return;
        AdAiClient.VideoChapter current = working.get(index);

        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);

        final EditText etTitle = makeStyledField(host, m3, "Название части", current.title,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        form.addView(etTitle);

        LinearLayout timeRow = new LinearLayout(host);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(host, 10);

        final EditText etStart = makeStyledField(host, m3, "Начало (сек)",
                String.valueOf(Math.round(current.startMs / 1000.0)), InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.rightMargin = dp(host, 8);
        timeRow.addView(etStart, sLp);

        final EditText etEnd = makeStyledField(host, m3, "Конец (сек)",
                String.valueOf(Math.round(current.endMs / 1000.0)), InputType.TYPE_CLASS_NUMBER);
        timeRow.addView(etEnd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        form.addView(timeRow, trLp);

        DriggyMd3.showM3Dialog(
                host,
                m3,
                null,
                "Редактировать часть",
                "Укажите название и границы в секундах (до " + Math.round(durMs / 1000.0) + " с).",
                form,
                "Применить",
                new DriggyMd3.OnDialogClickListener() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        String title = etTitle.getText().toString().trim();
                        if (title.isEmpty()) {
                            DriggyMd3.showOverlaySnackbar(host, "Введите название части", null, null);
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
                new DriggyMd3.OnDialogClickListener() {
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

    private static EditText makeStyledField(Context ctx, DriggyMd3.Palette m3, String hint, String value, int inputType) {
        EditText et = new EditText(ctx);
        et.setInputType(inputType);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(m3.onSurface);
        et.setHintTextColor(m3.onSurfaceVariant);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setMinimumHeight(dp(ctx, 48));
        et.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(m3.surfaceContainer);
        bg.setCornerRadius(dp(ctx, 12));
        bg.setStroke(Math.max(1, dp(ctx, 1)), m3.outlineVariant);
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

    private static ViewGroup resolveCellRootContainer(Object cell) {
        if (cell == null) return null;
        try {
            Method m = cell.getClass().getMethod("getRootView");
            Object val = m.invoke(cell);
            if (val instanceof ViewGroup) return (ViewGroup) val;
        } catch (Throwable ignored) {
        }
        for (String fname : new String[]{"LLLLLLLLL", "LLLIIIL", "LLLLLZ"}) {
            Object fVal = PlayerHook.readFieldHierarchy(cell, fname);
            if (fVal instanceof ViewGroup) return (ViewGroup) fVal;
        }
        return null;
    }

    private static int resolveTopSafeOffset(View root) {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                WindowInsets insets = root.getRootWindowInsets();
                if (insets != null && insets.getSystemWindowInsetTop() > 0) {
                    return insets.getSystemWindowInsetTop();
                }
            }
        } catch (Throwable ignored) {
        }
        int resId = root.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            return root.getResources().getDimensionPixelSize(resId);
        }
        return dp(root.getContext(), 28);
    }

    private static Activity resolveActivity(Context ctx) {
        Activity a = DriggyMd3.findActivity(ctx);
        if (a != null && !a.isFinishing() && !a.isDestroyed()) return a;
        return DriggySettingsInjector.currentTopActivity();
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }
}
