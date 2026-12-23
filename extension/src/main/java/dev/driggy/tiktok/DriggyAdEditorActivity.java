/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Полноэкранный визуальный редактор выбора рекламного отрезка в стиле Material 3:
 * - предпросмотр видео на TextureView + MediaPlayer с паузой/перемоткой и зацикливанием отрезка;
 * - лента раскадровки (8 миниатюр MediaMetadataRetriever) с перетаскиваемыми ручками От/До и курсором;
 * - быстрые кнопки «Отсюда» / «Досюда», проверка уже размеченных сегментов и отправка клипа на сервер.
 */
public final class DriggyAdEditorActivity extends Activity {

    private static final String TAG = "DriggyAdEditor";

    static final String EXTRA_AID = "aid";
    static final String EXTRA_AUTHOR_UID = "author_uid";
    static final String EXTRA_DURATION_MS = "duration_ms";
    static final String EXTRA_VIDEO_URLS = "video_urls";

    private static final long MIN_SELECTION_MS = 1_000L;

    private DriggyUiTheme.Spec spec;
    private Object backCallbackToken;
    private String aid = "";
    private String authorUid = "";
    private long totalDurationMs = 15_000L;
    private ArrayList<String> videoUrls = new ArrayList<String>();

    private long startMs = 0L;
    private long endMs = 10_000L;
    private long currentMs = 0L;
    private boolean loopSegment = true;
    private boolean muted = false;
    private boolean playerPrepared = false;
    private boolean isPlaying = false;
    private boolean userDragging = false;
    private boolean destroyed = false;
    private long lastSeekDispatchMs = 0L;

    private File localVideoFile;
    private MediaPlayer mediaPlayer;
    private SurfaceTexture activeSurfaceTexture;
    private Surface activeSurface;
    private int videoWidth = 9;
    private int videoHeight = 16;

    private FrameLayout videoViewport;
    private TextureView textureView;
    private PlayOverlayView playBadgeView;
    private LinearLayout loadingOverlay;
    private TextView loadingLabel;
    private TextView timeBadgeTv;
    private TextView muteBtnTv;
    private TimelineStripView timelineView;
    private TextView selectionSummaryTv;
    private TextView playToggleBtn;
    private TextView loopToggleBtn;
    private LinearLayout segmentsChipRow;
    private TextView segmentsStatusTv;
    private TextView statusTv;
    private TextView submitBtn;
    private final AtomicBoolean submitting = new AtomicBoolean(false);

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable playbackTicker = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            if (mediaPlayer != null && playerPrepared && !userDragging) {
                try {
                    if (mediaPlayer.isPlaying()) {
                        isPlaying = true;
                        long pos = Math.max(0L, mediaPlayer.getCurrentPosition());
                        if (loopSegment && pos >= endMs) {
                            seekPlayerExact(startMs, false);
                            pos = startMs;
                        }
                        currentMs = Math.min(totalDurationMs, pos);
                        refreshTimeLabels();
                        timelineView.invalidate();
                    } else if (isPlaying) {
                        isPlaying = false;
                        updatePlayControls();
                    }
                } catch (Throwable ignored) {
                }
            }
            uiHandler.postDelayed(this, 60L);
        }
    };

    private final Runnable hidePlayBadgeRunnable = new Runnable() {
        @Override
        public void run() {
            if (playBadgeView != null && isPlaying) {
                playBadgeView.animate().alpha(0f).setDuration(220L).start();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            AppContext.init(getApplicationContext());
            DriggyThemeSkin skin = DriggyThemeSkin.remembered(this);
            setTheme(skin.dark
                    ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(savedInstanceState);

            spec = DriggyUiTheme.resolve(this);
            DriggyUiTheme.configureSystemBars(this, spec);

            Intent intent = getIntent();
            if (intent != null) {
                String rawAid = intent.getStringExtra(EXTRA_AID);
                String rawUid = intent.getStringExtra(EXTRA_AUTHOR_UID);
                aid = rawAid != null ? rawAid.trim() : "";
                authorUid = rawUid != null ? rawUid.trim() : "";
                long rawDur = intent.getLongExtra(EXTRA_DURATION_MS, 15_000L);
                totalDurationMs = Math.max(2_000L, rawDur);
                ArrayList<String> urls = intent.getStringArrayListExtra(EXTRA_VIDEO_URLS);
                if (urls != null) videoUrls = urls;
            }
            if (savedInstanceState != null) {
                startMs = Math.max(0L, Math.min(totalDurationMs - MIN_SELECTION_MS, savedInstanceState.getLong("start_ms", 0L)));
                endMs = Math.min(totalDurationMs, Math.max(startMs + MIN_SELECTION_MS,
                        savedInstanceState.getLong("end_ms", Math.min(totalDurationMs, 10_000L))));
                currentMs = Math.max(0L, Math.min(totalDurationMs, savedInstanceState.getLong("current_ms", startMs)));
                loopSegment = savedInstanceState.getBoolean("loop_segment", true);
                muted = savedInstanceState.getBoolean("muted", false);
            } else {
                endMs = Math.min(totalDurationMs, Math.max(MIN_SELECTION_MS, 10_000L));
            }
            backCallbackToken = DriggyUiTheme.registerPredictiveBack(this, new Runnable() {
                @Override
                public void run() {
                    finishWithTransition();
                }
            });

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(spec.surface);
            root.setFitsSystemWindows(true);

            root.addView(buildTopBar());

            ScrollView scroller = new ScrollView(this);
            scroller.setFillViewport(true);
            scroller.setVerticalScrollBarEnabled(false);

            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(16), dp(4), dp(16), dp(24));

            content.addView(buildVideoPreviewCard());
            content.addView(buildSegmentsCard());
            content.addView(buildTimelineCard());
            content.addView(buildActionFooter());

            scroller.addView(content);
            root.addView(scroller, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            DriggyUiTheme.applySelectedFont(this, root);
            setContentView(root);

            refreshTimeLabels();
            updatePlayControls();
            fetchKnownSegments();
            startVideoDownload();
            uiHandler.postDelayed(playbackTicker, 120L);
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка запуска редактора рекламы", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausePlayback();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putLong("start_ms", startMs);
        outState.putLong("end_ms", endMs);
        outState.putLong("current_ms", currentMs);
        outState.putBoolean("loop_segment", loopSegment);
        outState.putBoolean("muted", muted);
    }

    @Override
    public void onBackPressed() {
        finishWithTransition();
    }

    private void finishWithTransition() {
        pausePlayback();
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    protected void onDestroy() {
        DriggyUiTheme.unregisterPredictiveBack(this, backCallbackToken);
        backCallbackToken = null;
        destroyed = true;
        uiHandler.removeCallbacksAndMessages(null);
        releaseMediaPlayer();
        if (timelineView != null) {
            timelineView.recycleBitmaps();
        }
        if (localVideoFile != null && localVideoFile.exists()) {
            try {
                localVideoFile.delete();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(16), dp(8));

        View backIcon = DriggyUiTheme.makeIconBadge(
                this,
                spec,
                DriggyUiTheme.IconKind.BACK,
                spec.standard ? Color.TRANSPARENT : spec.cardAlt,
                spec.text,
                40
        );
        LinearLayout backWrap = new LinearLayout(this);
        backWrap.setGravity(Gravity.CENTER);
        backWrap.setMinimumWidth(dp(48));
        backWrap.setMinimumHeight(dp(48));
        backWrap.addView(backIcon, new LinearLayout.LayoutParams(
                dp(spec.standard ? 24 : 40), dp(spec.standard ? 24 : 40)));
        backWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishWithTransition();
            }
        });
        bar.addView(backWrap, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(8);

        TextView title = new TextView(this);
        title.setText("Сообщить о рекламе");
        title.setTextColor(spec.text);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titles.addView(title);

        TextView sub = new TextView(this);
        sub.setText(aid.isEmpty() ? "Выберите фрагмент на видео" : ("Ролик #" + aid));
        sub.setTextColor(spec.mutedText);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        titles.addView(sub);

        bar.addView(titles, tLp);
        return bar;
    }

    private View buildVideoPreviewCard() {
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int viewportH = Math.max(dp(230), Math.min(dp(360), Math.round(screenH * 0.36f)));

        videoViewport = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0D0E12);
        bg.setCornerRadius(dp(spec.cardRadiusDp));
        bg.setStroke(Math.max(1, dp(1)), spec.stroke);
        videoViewport.setBackground(bg);
        videoViewport.setClipToOutline(true);

        textureView = new TextureView(this);
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        tvLp.gravity = Gravity.CENTER;
        videoViewport.addView(textureView, tvLp);

        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                activeSurfaceTexture = surface;
                tryPrepareMediaPlayer();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                activeSurfaceTexture = null;
                releaseMediaPlayer();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });

        playBadgeView = new PlayOverlayView(this);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(dp(64), dp(64));
        badgeLp.gravity = Gravity.CENTER;
        videoViewport.addView(playBadgeView, badgeLp);

        videoViewport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayback();
            }
        });

        timeBadgeTv = new TextView(this);
        timeBadgeTv.setTextColor(0xFFFFFFFF);
        timeBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        timeBadgeTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        timeBadgeTv.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable tbBg = new GradientDrawable();
        tbBg.setColor(0xAA000000);
        tbBg.setCornerRadius(dp(999));
        timeBadgeTv.setBackground(tbBg);
        FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.gravity = Gravity.TOP | Gravity.START;
        tbLp.setMargins(dp(12), dp(12), 0, 0);
        videoViewport.addView(timeBadgeTv, tbLp);

        muteBtnTv = new TextView(this);
        muteBtnTv.setTextColor(0xFFFFFFFF);
        muteBtnTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        muteBtnTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        muteBtnTv.setPadding(dp(12), dp(6), dp(12), dp(6));
        muteBtnTv.setMinHeight(dp(34));
        muteBtnTv.setGravity(Gravity.CENTER);
        muteBtnTv.setText("Звук вкл");
        GradientDrawable mbBg = new GradientDrawable();
        mbBg.setColor(0xAA000000);
        mbBg.setCornerRadius(dp(999));
        muteBtnTv.setBackground(mbBg);
        muteBtnTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                muted = !muted;
                applyVolume();
                muteBtnTv.setText(muted ? "Без звука" : "Звук вкл");
            }
        });
        FrameLayout.LayoutParams mbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mbLp.gravity = Gravity.TOP | Gravity.END;
        mbLp.setMargins(0, dp(10), dp(10), 0);
        videoViewport.addView(muteBtnTv, mbLp);

        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(0xCC0D0E12);
        ProgressBar pb = new ProgressBar(this);
        loadingOverlay.addView(pb, new LinearLayout.LayoutParams(dp(36), dp(36)));
        loadingLabel = new TextView(this);
        loadingLabel.setText("Загружаем ролик в редактор...");
        loadingLabel.setTextColor(0xFFE6E1E5);
        loadingLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        loadingLabel.setPadding(dp(16), dp(10), dp(16), 0);
        loadingLabel.setGravity(Gravity.CENTER);
        loadingOverlay.addView(loadingLabel);
        videoViewport.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, viewportH);
        cardLp.bottomMargin = dp(10);
        videoViewport.setLayoutParams(cardLp);
        return videoViewport;
    }

    private View buildSegmentsCard() {
        LinearLayout card = makeRoundedCard(dp(16));
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(10);
        card.setLayoutParams(cLp);

        segmentsStatusTv = new TextView(this);
        segmentsStatusTv.setText("Проверяем известные рекламные вставки...");
        segmentsStatusTv.setTextColor(spec.mutedText);
        segmentsStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        card.addView(segmentsStatusTv);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        segmentsChipRow = new LinearLayout(this);
        segmentsChipRow.setOrientation(LinearLayout.HORIZONTAL);
        segmentsChipRow.setVisibility(View.GONE);
        segmentsChipRow.setPadding(0, dp(8), 0, 0);
        hsv.addView(segmentsChipRow);
        card.addView(hsv);
        return card;
    }

    private View buildTimelineCard() {
        LinearLayout card = makeRoundedCard(dp(spec.cardRadiusDp));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(12);
        card.setLayoutParams(cLp);

        selectionSummaryTv = new TextView(this);
        selectionSummaryTv.setTextColor(spec.text);
        selectionSummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        selectionSummaryTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        selectionSummaryTv.setPadding(dp(2), 0, dp(2), dp(10));
        card.addView(selectionSummaryTv);

        timelineView = new TimelineStripView(this);
        LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(82));
        tlLp.bottomMargin = dp(12);
        card.addView(timelineView, tlLp);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.bottomMargin = dp(8);

        playToggleBtn = DriggyUiTheme.makeTonalButton(this, spec, "Воспроизвести", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayback();
            }
        });
        playToggleBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pLp.rightMargin = dp(8);
        row1.addView(playToggleBtn, pLp);

        loopToggleBtn = DriggyUiTheme.makeTonalButton(this, spec, "Повтор: вкл", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loopSegment = !loopSegment;
                updatePlayControls();
            }
        });
        loopToggleBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        row1.addView(loopToggleBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row1, r1Lp);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        TextView setStartBtn = DriggyUiTheme.makeTonalButton(this, spec, "Начало здесь", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long clamped = Math.max(0L, Math.min(currentMs, endMs - MIN_SELECTION_MS));
                startMs = clamped;
                if (currentMs < startMs) currentMs = startMs;
                refreshTimeLabels();
                timelineView.invalidate();
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.rightMargin = dp(8);
        row2.addView(setStartBtn, sLp);

        TextView setEndBtn = DriggyUiTheme.makeTonalButton(this, spec, "Конец здесь", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long clamped = Math.min(totalDurationMs, Math.max(currentMs, startMs + MIN_SELECTION_MS));
                endMs = clamped;
                if (currentMs > endMs) currentMs = endMs;
                refreshTimeLabels();
                timelineView.invalidate();
            }
        });
        row2.addView(setEndBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row2);

        return card;
    }

    private View buildActionFooter() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        statusTv = new TextView(this);
        statusTv.setText("Отмеченный фрагмент уйдёт на сервер Driggy и в сервис Google только для разовой проверки. Сам фрагмент не сохраняется.");
        statusTv.setTextColor(spec.mutedText);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statusTv.setLineSpacing(0f, 1.25f);
        statusTv.setPadding(dp(4), 0, dp(4), dp(12));
        box.addView(statusTv);

        submitBtn = DriggyUiTheme.makePrimaryButton(this, spec, "Отправить на проверку", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitSelectedClip();
            }
        });
        box.addView(submitBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private LinearLayout makeRoundedCard(int radiusPx) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(spec.card);
        bg.setCornerRadius(radiusPx);
        bg.setStroke(Math.max(1, dp(1)), spec.stroke);
        card.setBackground(bg);
        return card;
    }

    private void startVideoDownload() {
        if (videoUrls == null || videoUrls.isEmpty()) {
            loadingLabel.setText("Не удалось получить ссылку на видеопоток.");
            return;
        }
        final File target = new File(getCacheDir(), "driggy_edit_" + System.currentTimeMillis() + ".mp4");
        localVideoFile = target;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder err = new StringBuilder();
                final boolean ok = AdClipTrimmer.downloadFirstPlayable(videoUrls, target, err);
                if (destroyed) return;
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) return;
                        if (!ok) {
                            loadingLabel.setText("Ошибка загрузки видео"
                                    + (err.length() == 0 ? "." : ": " + err));
                            return;
                        }
                        tryPrepareMediaPlayer();
                        extractTimelineThumbnails(target);
                    }
                });
            }
        }, "driggy-editor-dl").start();
    }

    private void tryPrepareMediaPlayer() {
        if (destroyed || activeSurfaceTexture == null || localVideoFile == null
                || !localVideoFile.isFile() || localVideoFile.length() == 0L || mediaPlayer != null) {
            return;
        }
        try {
            playerPrepared = false;
            mediaPlayer = new MediaPlayer();
            activeSurface = new Surface(activeSurfaceTexture);
            mediaPlayer.setSurface(activeSurface);
            mediaPlayer.setDataSource(localVideoFile.getAbsolutePath());
            mediaPlayer.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
                    if (width > 0 && height > 0) {
                        videoWidth = width;
                        videoHeight = height;
                        applyVideoViewportScale();
                    }
                }
            });
            mediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    if (destroyed) return;
                    playerPrepared = true;
                    long realDur = Math.max(2_000L, mp.getDuration());
                    totalDurationMs = realDur;
                    if (endMs > realDur || endMs < MIN_SELECTION_MS) {
                        endMs = Math.min(realDur, Math.max(MIN_SELECTION_MS, 10_000L));
                    }
                    if (startMs >= endMs) {
                        startMs = Math.max(0L, endMs - MIN_SELECTION_MS);
                    }
                    currentMs = startMs;
                    applyVolume();
                    applyVideoViewportScale();
                    loadingOverlay.setVisibility(View.GONE);
                    seekPlayerExact(startMs, false);
                    refreshTimeLabels();
                    timelineView.invalidate();
                    startPlayback();
                }
            });
            mediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    if (destroyed) return;
                    if (loopSegment) {
                        seekPlayerExact(startMs, false);
                        currentMs = startMs;
                        startPlayback();
                    } else {
                        isPlaying = false;
                        updatePlayControls();
                    }
                }
            });
            mediaPlayer.prepareAsync();
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка инициализации плеера", t);
            loadingLabel.setText("Не удалось открыть видеоплеер: " + t.getClass().getSimpleName());
        }
    }

    private void applyVideoViewportScale() {
        if (videoViewport == null || textureView == null || videoWidth <= 0 || videoHeight <= 0) return;
        int vw = videoViewport.getWidth();
        int vh = videoViewport.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float videoAspect = (float) videoWidth / (float) videoHeight;
        float boxAspect = (float) vw / (float) vh;
        int targetW = vw;
        int targetH = vh;
        if (videoAspect > boxAspect) {
            targetH = Math.max(1, Math.round(vw / videoAspect));
        } else {
            targetW = Math.max(1, Math.round(vh * videoAspect));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetW, targetH);
        lp.gravity = Gravity.CENTER;
        textureView.setLayoutParams(lp);
    }

    private void extractTimelineThumbnails(final File file) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Bitmap> frames = new ArrayList<Bitmap>(8);
                MediaMetadataRetriever mmr = null;
                try {
                    mmr = new MediaMetadataRetriever();
                    mmr.setDataSource(file.getAbsolutePath());
                    String durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    long durMs = durStr != null ? Math.max(1_000L, Long.parseLong(durStr)) : totalDurationMs;
                    int thumbCount = 8;
                    for (int i = 0; i < thumbCount; i++) {
                        if (destroyed) break;
                        long atUs = Math.round((durMs * 1000.0) * (i + 0.5) / thumbCount);
                        Bitmap raw = mmr.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        if (raw != null) {
                            int targetH = dp(76);
                            int targetW = Math.max(dp(42), Math.round(targetH * (float) raw.getWidth() / Math.max(1, raw.getHeight())));
                            Bitmap scaled = Bitmap.createScaledBitmap(raw, Math.min(targetW, dp(96)), targetH, true);
                            if (scaled != raw) raw.recycle();
                            frames.add(scaled);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Не удалось извлечь миниатюры раскадровки", t);
                } finally {
                    if (mmr != null) {
                        try { mmr.release(); } catch (Throwable ignored) {}
                    }
                }
                if (destroyed) {
                    for (Bitmap b : frames) {
                        if (b != null && !b.isRecycled()) b.recycle();
                    }
                    return;
                }
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!destroyed && timelineView != null) {
                            timelineView.setFrames(frames);
                        }
                    }
                });
            }
        }, "driggy-thumbs").start();
    }

    private void fetchKnownSegments() {
        AdAiClient.fetchSegmentsAsync(aid, new AdAiClient.SegmentsCallback() {
            @Override
            public void onLoaded(final List<AdAiClient.AdSegment> segments) {
                if (destroyed) return;
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) return;
                        if (segments == null || segments.isEmpty()) {
                            segmentsStatusTv.setText("По этому ролику ещё нет отмеченных рекламных вставок.");
                            segmentsStatusTv.setTextColor(spec.mutedText);
                            segmentsChipRow.setVisibility(View.GONE);
                            return;
                        }
                        segmentsStatusTv.setText("Уже отмеченные вставки (нажмите, чтобы перейти к отрезку):");
                        segmentsStatusTv.setTextColor(spec.accent);
                        segmentsChipRow.removeAllViews();
                        segmentsChipRow.setVisibility(View.VISIBLE);
                        for (int i = 0; i < Math.min(5, segments.size()); i++) {
                            final AdAiClient.AdSegment seg = segments.get(i);
                            String label = String.format(Locale.US, "%.1f–%.1f с",
                                    seg.startMs / 1000.0, seg.endMs / 1000.0)
                                    + (seg.brand.isEmpty() ? "" : (" • " + seg.brand));
                            TextView chip = DriggyUiTheme.makeTonalButton(DriggyAdEditorActivity.this, spec, label,
                                    new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            long s = Math.max(0L, Math.min(seg.startMs, totalDurationMs - MIN_SELECTION_MS));
                                            long e = Math.min(totalDurationMs, Math.max(s + MIN_SELECTION_MS, seg.endMs));
                                            startMs = s;
                                            endMs = e;
                                            currentMs = s;
                                            seekPlayerExact(s, false);
                                            refreshTimeLabels();
                                            timelineView.invalidate();
                                        }
                                    });
                            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            cLp.rightMargin = dp(8);
                            segmentsChipRow.addView(chip, cLp);
                        }
                    }
                });
            }
        });
    }

    private void togglePlayback() {
        if (!playerPrepared || mediaPlayer == null) return;
        if (isPlaying) {
            pausePlayback();
        } else {
            if (loopSegment && (currentMs < startMs || currentMs >= endMs - 150L)) {
                currentMs = startMs;
                seekPlayerExact(startMs, false);
            }
            startPlayback();
        }
    }

    private void startPlayback() {
        if (!playerPrepared || mediaPlayer == null) return;
        try {
            mediaPlayer.start();
            isPlaying = true;
            updatePlayControls();
        } catch (Throwable ignored) {
        }
    }

    private void pausePlayback() {
        if (mediaPlayer != null && playerPrepared) {
            try {
                if (mediaPlayer.isPlaying()) mediaPlayer.pause();
            } catch (Throwable ignored) {
            }
        }
        isPlaying = false;
        updatePlayControls();
    }

    private void applyVolume() {
        if (mediaPlayer != null) {
            try {
                float v = muted ? 0f : 1f;
                mediaPlayer.setVolume(v, v);
            } catch (Throwable ignored) {
            }
        }
    }

    private void seekPlayerExact(long ms, boolean throttled) {
        if (mediaPlayer == null || !playerPrepared) return;
        long now = SystemClock.uptimeMillis();
        if (throttled && (now - lastSeekDispatchMs) < 55L) {
            return;
        }
        lastSeekDispatchMs = now;
        try {
            long clamped = Math.max(0L, Math.min(totalDurationMs, ms));
            if (Build.VERSION.SDK_INT >= 26) {
                mediaPlayer.seekTo(clamped, MediaPlayer.SEEK_CLOSEST);
            } else {
                mediaPlayer.seekTo((int) clamped);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseMediaPlayer() {
        playerPrepared = false;
        isPlaying = false;
        if (mediaPlayer != null) {
            try {
                mediaPlayer.reset();
            } catch (Throwable ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Throwable ignored) {
            }
            mediaPlayer = null;
        }
        if (activeSurface != null) {
            try {
                activeSurface.release();
            } catch (Throwable ignored) {
            }
            activeSurface = null;
        }
    }

    private void updatePlayControls() {
        if (playToggleBtn != null) {
            playToggleBtn.setText(isPlaying ? "Пауза" : "Воспроизвести");
        }
        if (loopToggleBtn != null) {
            loopToggleBtn.setText(loopSegment ? "Повтор: вкл" : "Повтор: выкл");
        }
        if (playBadgeView != null) {
            playBadgeView.setPlaying(isPlaying);
            uiHandler.removeCallbacks(hidePlayBadgeRunnable);
            if (isPlaying) {
                playBadgeView.setAlpha(0.85f);
                uiHandler.postDelayed(hidePlayBadgeRunnable, 800L);
            } else {
                playBadgeView.setAlpha(1f);
            }
        }
    }

    private void refreshTimeLabels() {
        if (timeBadgeTv != null) {
            timeBadgeTv.setText(String.format(Locale.US, "%.1f / %.1f с",
                    currentMs / 1000.0, totalDurationMs / 1000.0));
        }
        if (selectionSummaryTv != null) {
            long span = Math.max(MIN_SELECTION_MS, endMs - startMs);
            selectionSummaryTv.setText(String.format(Locale.US,
                    "Отрезок: %.1f – %.1f с  (длительность %.1f с)",
                    startMs / 1000.0, endMs / 1000.0, span / 1000.0));
        }
    }

    private void submitSelectedClip() {
        if (!DriggyConfig.consentAdReport()) {
            DriggyUiTheme.showConsentDialog(
                    this,
                    DriggyUiTheme.IconKind.SHIELD,
                    "Разрешить отправку фрагмента?",
                    "Выбранный фрагмент видео будет отправлен через сервер Driggy в сервис Google только для разовой проверки и сразу удалён. Номер автора ролика не сохраняется.",
                    new Runnable() {
                        @Override
                        public void run() {
                            DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_AD_REPORT, true);
                            submitSelectedClip();
                        }
                    },
                    null
            );
            return;
        }
        if (!submitting.compareAndSet(false, true)) return;
        pausePlayback();
        final long sMs = startMs;
        final long eMs = Math.max(sMs + MIN_SELECTION_MS, endMs);

        submitBtn.setEnabled(false);
        submitBtn.setAlpha(0.6f);
        submitBtn.setText("Обработка...");
        statusTv.setText(String.format(Locale.US,
                "1/2: Вырезаем отрезок %.1f–%.1f с...", sMs / 1000.0, eMs / 1000.0));
        statusTv.setTextColor(spec.accent);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final AdClipTrimmer.TrimmedClip trimmed =
                        (localVideoFile != null && localVideoFile.isFile() && localVideoFile.length() > 0L)
                                ? AdClipTrimmer.trimLocalFile(localVideoFile, sMs, eMs)
                                : AdClipTrimmer.downloadAndTrim(getApplicationContext(), videoUrls, sMs, eMs);

                if (destroyed) return;
                if (!trimmed.ok) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed) return;
                            submitting.set(false);
                            submitBtn.setEnabled(true);
                            submitBtn.setAlpha(1f);
                            submitBtn.setText("Отправить на проверку");
                            statusTv.setText(trimmed.error);
                            statusTv.setTextColor(spec.dangerFg);
                        }
                    });
                    return;
                }

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) return;
                        statusTv.setText(String.format(Locale.US,
                                "2/2: Отправка (%d КБ) и проверка...", trimmed.bytes.length / 1024));
                    }
                });

                final AdAiClient.ReportResult res = AdAiClient.submitClipSync(
                        aid, authorUid, sMs, eMs, totalDurationMs, trimmed.bytes, trimmed.mimeType);

                if (destroyed) return;
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) return;
                        submitting.set(false);
                        submitBtn.setEnabled(true);
                        submitBtn.setAlpha(1f);
                        submitBtn.setText("Проверить ещё фрагмент");

                        if (!res.ok) {
                            statusTv.setText(res.errorMessage);
                            statusTv.setTextColor(spec.dangerFg);
                            return;
                        }

                        String verdict = res.isAd == null
                                ? "Проверка завершена"
                                : (res.isAd.booleanValue() ? "Подтверждена реклама" : "Реклама не найдена");
                        StringBuilder out = new StringBuilder();
                        out.append(verdict);
                        if (!res.adType.isEmpty()) out.append(" [").append(res.adType).append("]");
                        if (!res.brand.isEmpty()) out.append(" • ").append(res.brand);
                        if (!res.summary.isEmpty()) out.append("\n").append(res.summary);
                        if (!res.aiError.isEmpty()) out.append("\n(").append(res.aiError).append(")");

                        statusTv.setText(out.toString());
                        statusTv.setTextColor(spec.text);
                        DriggyUiTheme.showSnackbar(DriggyAdEditorActivity.this, verdict);
                        fetchKnownSegments();
                    }
                });
            }
        }, "driggy-ad-submit").start();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Круглый индикатор Play / Pause поверх TextureView.
     */
    private final class PlayOverlayView extends View {
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path triPath = new Path();
        private boolean playingState;

        PlayOverlayView(Context context) {
            super(context);
            circlePaint.setColor(0x99000000);
            iconPaint.setColor(0xFFFFFFFF);
            iconPaint.setStyle(Paint.Style.FILL);
        }

        void setPlaying(boolean playing) {
            if (this.playingState != playing) {
                this.playingState = playing;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            canvas.drawCircle(cx, cy, Math.min(w, h) * 0.45f, circlePaint);

            if (playingState) {
                float barW = w * 0.09f;
                float barH = h * 0.34f;
                float gap = w * 0.08f;
                float top = cy - barH * 0.5f;
                float r = dp(2);
                canvas.drawRoundRect(cx - gap * 0.5f - barW, top, cx - gap * 0.5f, top + barH, r, r, iconPaint);
                canvas.drawRoundRect(cx + gap * 0.5f, top, cx + gap * 0.5f + barW, top + barH, r, r, iconPaint);
            } else {
                float r = Math.min(w, h) * 0.19f;
                triPath.reset();
                triPath.moveTo(cx - r * 0.55f, cy - r * 0.9f);
                triPath.lineTo(cx + r * 0.95f, cy);
                triPath.lineTo(cx - r * 0.55f, cy + r * 0.9f);
                triPath.close();
                canvas.drawPath(triPath, iconPaint);
            }
        }
    }

    /**
     * Лента раскадровки с двумя перетаскиваемыми ручками [От / До] и перемоткой пальцем.
     */
    private final class TimelineStripView extends View {
        private static final int MODE_NONE = 0;
        private static final int MODE_START = 1;
        private static final int MODE_END = 2;
        private static final int MODE_PLAYHEAD = 3;

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gripPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path clipPath = new Path();
        private final RectF trackRect = new RectF();
        private final List<Bitmap> frames = new ArrayList<Bitmap>();
        private int dragMode = MODE_NONE;

        TimelineStripView(Context context) {
            super(context);
            trackPaint.setColor(0xFF1F2229);
            scrimPaint.setColor(0x99000000);
            borderPaint.setColor(spec.accent);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dp(3));
            handlePaint.setColor(spec.accent);
            gripPaint.setColor(spec.onAccent);
            gripPaint.setStrokeWidth(dp(2));
            gripPaint.setStrokeCap(Paint.Cap.ROUND);
            playheadPaint.setColor(Color.WHITE);
            playheadPaint.setStrokeWidth(dp(3));
            playheadPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setFrames(List<Bitmap> next) {
            recycleBitmaps();
            if (next != null) frames.addAll(next);
            invalidate();
        }

        void recycleBitmaps() {
            for (Bitmap b : frames) {
                if (b != null && !b.isRecycled()) b.recycle();
            }
            frames.clear();
        }

        private float padX() {
            return dp(14);
        }

        private float msToX(long ms) {
            float left = padX();
            float right = Math.max(left + 1f, getWidth() - padX());
            float frac = Math.max(0f, Math.min(1f, (float) ms / Math.max(1L, totalDurationMs)));
            return left + frac * (right - left);
        }

        private long xToMs(float x) {
            float left = padX();
            float right = Math.max(left + 1f, getWidth() - padX());
            float frac = Math.max(0f, Math.min(1f, (x - left) / (right - left)));
            return Math.round(frac * totalDurationMs);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            float left = padX();
            float right = w - padX();
            float top = dp(8);
            float bottom = h - dp(8);
            trackRect.set(left, top, right, bottom);

            float corner = dp(10);
            clipPath.reset();
            clipPath.addRoundRect(trackRect, corner, corner, Path.Direction.CW);

            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(trackRect, trackPaint);

            if (!frames.isEmpty()) {
                float cellW = trackRect.width() / frames.size();
                for (int i = 0; i < frames.size(); i++) {
                    Bitmap bmp = frames.get(i);
                    if (bmp == null || bmp.isRecycled()) continue;
                    RectF dst = new RectF(
                            left + i * cellW,
                            top,
                            left + (i + 1) * cellW + 1f,
                            bottom
                    );
                    canvas.drawBitmap(bmp, null, dst, thumbPaint);
                }
            }

            float startX = msToX(startMs);
            float endX = msToX(endMs);
            if (startX > left) {
                canvas.drawRect(left, top, startX, bottom, scrimPaint);
            }
            if (endX < right) {
                canvas.drawRect(endX, top, right, bottom, scrimPaint);
            }
            canvas.restore();

            canvas.drawRoundRect(startX, top, endX, bottom, dp(6), dp(6), borderPaint);

            float handleW = dp(14);
            float handleR = dp(6);
            // Левая ручка (От)
            RectF lh = new RectF(startX - handleW * 0.7f, top - dp(2), startX + handleW * 0.3f, bottom + dp(2));
            canvas.drawRoundRect(lh, handleR, handleR, handlePaint);
            canvas.drawLine(lh.centerX(), top + dp(16), lh.centerX(), bottom - dp(16), gripPaint);

            // Правая ручка (До)
            RectF rh = new RectF(endX - handleW * 0.3f, top - dp(2), endX + handleW * 0.7f, bottom + dp(2));
            canvas.drawRoundRect(rh, handleR, handleR, handlePaint);
            canvas.drawLine(rh.centerX(), top + dp(16), rh.centerX(), bottom - dp(16), gripPaint);

            // Ползунок текущей позиции воспроизведения
            float playX = msToX(currentMs);
            canvas.drawLine(playX, dp(2), playX, h - dp(2), playheadPaint);
            canvas.drawCircle(playX, dp(5), dp(5), playheadPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (getWidth() <= 0) return false;
            float x = event.getX();
            float startX = msToX(startMs);
            float endX = msToX(endMs);
            float hitSlope = dp(28);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    float dStart = Math.abs(x - startX);
                    float dEnd = Math.abs(x - endX);
                    if (dStart <= hitSlope && dStart <= dEnd) {
                        dragMode = MODE_START;
                    } else if (dEnd <= hitSlope) {
                        dragMode = MODE_END;
                    } else {
                        dragMode = MODE_PLAYHEAD;
                    }
                    pausePlayback();
                    userDragging = true;
                    handleDrag(x, false);
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    handleDrag(x, true);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    handleDrag(x, false);
                    dragMode = MODE_NONE;
                    userDragging = false;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    return true;
                }
                default:
                    return super.onTouchEvent(event);
            }
        }

        private void handleDrag(float x, boolean throttled) {
            long t = xToMs(x);
            if (dragMode == MODE_START) {
                startMs = Math.max(0L, Math.min(t, endMs - MIN_SELECTION_MS));
                currentMs = startMs;
            } else if (dragMode == MODE_END) {
                endMs = Math.min(totalDurationMs, Math.max(t, startMs + MIN_SELECTION_MS));
                currentMs = endMs;
            } else if (dragMode == MODE_PLAYHEAD) {
                currentMs = Math.max(0L, Math.min(totalDurationMs, t));
            }
            seekPlayerExact(currentMs, throttled);
            refreshTimeLabels();
            invalidate();
        }
    }
}
