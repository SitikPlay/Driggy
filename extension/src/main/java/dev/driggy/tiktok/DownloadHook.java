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

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ss.android.ugc.aweme.base.model.UrlModel;
import com.ss.android.ugc.aweme.feed.model.ACLCommonShare;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.aweme.feed.model.PhotoModeImageUrlModel;
import com.ss.android.ugc.aweme.feed.model.Video;
import com.ss.android.ugc.aweme.feed.model.VideoControl;
import com.ss.android.ugc.aweme.profile.model.User;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Разрешение чистых ссылок на медиа, выбор качества MP4 и обход клиентских ограничений сохранения.
 */
public final class DownloadHook {

    private static final int ACL_STATUS_ALLOWED = 0;
    private static final int ACL_SHOW_FULL = 2;
    private static final int ACL_TRANSCODE_DIRECT = 1;
    private static final long SELECTION_TTL_MS = 120_000L;

    private static final ThreadLocal<Object> BYPASS_ACTION = new ThreadLocal<Object>();
    private static final ConcurrentHashMap<String, SelectedQuality> SELECTED_BY_AID =
            new ConcurrentHashMap<String, SelectedQuality>();
    private static final Map<Video, SelectedQuality> SELECTED_BY_VIDEO =
            Collections.synchronizedMap(new WeakHashMap<Video, SelectedQuality>());
    private static final ExecutorService AUDIO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile SelectedQuality lastSelection;

    private DownloadHook() {}

    // ------------------- Выбор качества MP4 и звука перед сохранением

    private static final class SelectedQuality {
        final String aid;
        final UrlModel urlModel;
        final String cacheSalt;
        final boolean noWatermark;
        final long createdAtMs;

        SelectedQuality(String aid, UrlModel urlModel, String cacheSalt, boolean noWatermark) {
            this.aid = aid;
            this.urlModel = urlModel;
            this.cacheSalt = cacheSalt;
            this.noWatermark = noWatermark;
            this.createdAtMs = System.currentTimeMillis();
        }

        boolean isFresh() {
            return (System.currentTimeMillis() - createdAtMs) <= SELECTION_TTL_MS;
        }
    }

    private static final class Mp4Option {
        final UrlModel urlModel;
        final int width;
        final int height;
        final int shortSide;
        final int bitRate;
        final long fps;
        final long sizeBytes;
        final String codec;
        final String gearName;
        final boolean hasExplicitBitrate;
        final boolean isAudioOnly;
        final String audioLabel;
        final String cacheSalt;

        Mp4Option(
                UrlModel urlModel,
                int width,
                int height,
                int bitRate,
                long fps,
                long sizeBytes,
                String codec,
                String gearName,
                boolean hasExplicitBitrate,
                boolean isAudioOnly,
                String audioLabel,
                String cacheSalt
        ) {
            this.urlModel = urlModel;
            this.width = width;
            this.height = height;
            int minSide = (width > 0 && height > 0) ? Math.min(width, height) : Math.max(width, height);
            this.shortSide = Math.max(0, minSide);
            this.bitRate = Math.max(0, bitRate);
            this.fps = Math.max(0L, fps);
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.codec = codec;
            this.gearName = gearName;
            this.hasExplicitBitrate = hasExplicitBitrate;
            this.isAudioOnly = isAudioOnly;
            this.audioLabel = audioLabel;
            this.cacheSalt = cacheSalt;
        }

        String optionTitle(boolean isBest) {
            if (isAudioOnly) {
                return "Только звук";
            }
            if (isBest) {
                return shortSide > 0
                        ? ("Лучшее · " + shortSide + "p")
                        : "Лучшее качество";
            }
            if (shortSide > 0) {
                return shortSide + "p";
            }
            return "Видео";
        }

        String optionSubtitle() {
            if (isAudioOnly) {
                if (audioLabel != null && !audioLabel.isEmpty()) {
                    return audioLabel;
                }
                return hasDeliverableUrls(urlModel) ? "MP3 · звуковая дорожка" : "M4A · извлечь из видео";
            }
            List<String> parts = new ArrayList<String>();
            parts.add("MP4");
            if (codec != null && !codec.isEmpty()) {
                parts.add(codec);
            }
            if (fps >= 45L) {
                parts.add(fps + " fps");
            }
            if (sizeBytes > 0L) {
                double mb = sizeBytes / (1024.0 * 1024.0);
                if (mb >= 0.1) {
                    parts.add(String.format(Locale.US, "%.1f МБ", mb));
                } else {
                    parts.add(Math.max(1L, sizeBytes / 1024L) + " КБ");
                }
            } else if (bitRate > 0) {
                int kbps = Math.max(1, bitRate / 1000);
                if (kbps >= 1000) {
                    parts.add(String.format(Locale.US, "%.1f Мбит/с", kbps / 1000.0));
                } else {
                    parts.add(kbps + " кбит/с");
                }
            } else if (width > 0 && height > 0) {
                parts.add(width + "×" + height);
            }
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) joined.append(" · ");
                joined.append(parts.get(i));
            }
            return joined.toString();
        }
    }

    static Boolean getActiveNoWatermarkOverride() {
        SelectedQuality sel = lastSelection;
        if (sel != null && sel.isFresh()) {
            return Boolean.valueOf(sel.noWatermark);
        }
        return null;
    }

    /**
     * Вызывается в начале {@code BaseDownloadOnAwemeAction.LJIIZILJ(Activity, struct)}
     * при нажатии «Скачать» (или иконки сохранения). Показывает окно выбора качества MP4.
     *
     * @return {@code true}, если открыт диалог выбора и исходное скачивание нужно поставить на паузу.
     */
    public static boolean beforeExecuteDownload(
            Object baseAction,
            Activity activity,
            Object downloadStruct,
            String execMethodName
    ) {
        if (baseAction == null || activity == null || downloadStruct == null) {
            return false;
        }
        if (BYPASS_ACTION.get() == baseAction) {
            BYPASS_ACTION.remove();
            return false;
        }
        if (activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }

        final Aweme aweme = extractAwemeFromStruct(downloadStruct);
        if (aweme == null || isPhotoPost(aweme)) {
            return false;
        }
        final List<Mp4Option> options = collectMp4Options(aweme);
        if (options.isEmpty()) {
            return false;
        }

        final Runnable showUi = new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                showQualityPickerSheet(baseAction, activity, downloadStruct, execMethodName, aweme, options);
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            showUi.run();
        } else {
            new Handler(Looper.getMainLooper()).post(showUi);
        }
        return true;
    }

    /**
     * Переопределяет итоговый {@code UrlModel} и ключ кэша внутри holder'а резолвера
     * ({@code "tag_no_water"}), если пользователь выбрал конкретное качество MP4.
     */
    public static void overrideDownloadHolder(Object holder, Aweme aweme) {
        if (holder == null || aweme == null) {
            return;
        }
        SelectedQuality selected = findActiveSelection(aweme);
        if (selected == null) {
            return;
        }
        try {
            UrlModel targetUrl = selected.urlModel;
            if (!selected.noWatermark) {
                try {
                    Video v = aweme.getVideo();
                    UrlModel wmAddr = v != null ? v.getDownloadAddr() : null;
                    if (hasDeliverableUrls(wmAddr)) {
                        targetUrl = wmAddr;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!hasDeliverableUrls(targetUrl)) {
                return;
            }
            Field urlField = findUrlModelField(holder.getClass());
            if (urlField != null) {
                urlField.set(holder, targetUrl);
            }
            Field cacheKeyField = findCacheKeyStringField(holder);
            if (cacheKeyField != null) {
                String uri = null;
                try {
                    uri = targetUrl.getUri();
                } catch (Throwable ignored) {
                }
                String tag = selected.noWatermark ? "|nowm|" : "|wm|";
                String digest = md5Hex((uri != null ? uri : "") + tag + selected.cacheSalt);
                if (digest != null) {
                    cacheKeyField.set(holder, digest);
                }
            }
            setHolderNeedWatermarkFlag(holder, !selected.noWatermark);
        } catch (Throwable ignored) {
        }
    }

    public static boolean getDownloadWithoutWatermark(Aweme aweme) {
        if (aweme == null) {
            return false;
        }
        SelectedQuality sel = findActiveSelection(aweme);
        if (sel != null) {
            return !sel.noWatermark && safeOriginalWithoutWmFlag(aweme);
        }
        return safeOriginalWithoutWmFlag(aweme);
    }

    private static boolean safeOriginalWithoutWmFlag(Aweme aweme) {
        try {
            return aweme.getDownloadWithoutWatermark();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void setHolderNeedWatermarkFlag(Object holder, boolean needWatermark) {
        try {
            Field f = holder.getClass().getDeclaredField("LIZJ");
            if (f.getType() == boolean.class) {
                f.setAccessible(true);
                f.setBoolean(holder, needWatermark);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class M3RadioDot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private int activeColor;
        private int inactiveColor;
        private boolean selected;

        M3RadioDot(Activity activity, DriggyMd3.Palette m3, boolean selected) {
            super(activity);
            this.density = activity.getResources().getDisplayMetrics().density;
            this.activeColor = m3.primary;
            this.inactiveColor = m3.outline;
            this.selected = selected;
        }

        void setSelectedState(boolean selected, int activeColor, int inactiveColor) {
            this.selected = selected;
            this.activeColor = activeColor;
            this.inactiveColor = inactiveColor;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 2f * density;
            if (r <= 1f) return;

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f * density);
            paint.setColor(selected ? activeColor : inactiveColor);
            canvas.drawCircle(cx, cy, r, paint);

            if (selected) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(activeColor);
                canvas.drawCircle(cx, cy, r * 0.52f, paint);
            }
        }
    }

    private static final DriggyMd3.ShapeKind[] QUALITY_SHAPES = new DriggyMd3.ShapeKind[]{
            DriggyMd3.ShapeKind.CLOVER,
            DriggyMd3.ShapeKind.SOFT_HEX,
            DriggyMd3.ShapeKind.SCALLOP,
            DriggyMd3.ShapeKind.GEM,
            DriggyMd3.ShapeKind.SQUIRCLE
    };

    private static void showQualityPickerSheet(
            final Object baseAction,
            final Activity activity,
            final Object downloadStruct,
            final String execMethodName,
            final Aweme aweme,
            final List<Mp4Option> options
    ) {
        try {
            final DriggyMd3.Palette m3 = DriggyMd3.currentPalette(activity);
            final float density = activity.getResources().getDisplayMetrics().density;
            final int count = options.size();
            final float outerDp = m3.expressive ? 18f : 12f;
            final float innerDp = m3.expressive ? 6f : 2f;

            final int[] selectedIndex = new int[]{0};
            final boolean[] noWatermarkChoice = new boolean[]{DriggyConfig.noWatermark()};
            final boolean[] started = new boolean[1];
            final Dialog[] sheetHolder = new Dialog[1];

            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);

            LinearLayout headerRow = new LinearLayout(activity);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hdrLp.bottomMargin = DriggyMd3.dp(activity, 10);

            DriggyMd3.ShapeView heroShape = new DriggyMd3.ShapeView(
                    activity,
                    m3.expressive ? DriggyMd3.ShapeKind.SCALLOP : DriggyMd3.ShapeKind.SQUIRCLE,
                    m3.primaryContainer,
                    0,
                    DriggyMd3.GlyphKind.DOWNLOAD,
                    m3.onPrimaryContainer
            );
            headerRow.addView(heroShape, new LinearLayout.LayoutParams(
                    DriggyMd3.dp(activity, 36), DriggyMd3.dp(activity, 36)));

            LinearLayout hdrTextCol = new LinearLayout(activity);
            hdrTextCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams hdrTextLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            hdrTextLp.leftMargin = DriggyMd3.dp(activity, 10);

            TextView titleTv = new TextView(activity);
            titleTv.setText("Сохранить медиа");
            titleTv.setTextColor(m3.onSurface);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            hdrTextCol.addView(titleTv);

            final TextView subtitleTv = new TextView(activity);
            subtitleTv.setTextColor(m3.onSurfaceVariant);
            subtitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            subtitleTv.setSingleLine(true);
            subtitleTv.setEllipsize(TextUtils.TruncateAt.END);
            hdrTextCol.addView(subtitleTv);
            headerRow.addView(hdrTextCol, hdrTextLp);
            body.addView(headerRow, hdrLp);

            LinearLayout wmRow = new LinearLayout(activity);
            wmRow.setOrientation(LinearLayout.HORIZONTAL);
            wmRow.setGravity(Gravity.CENTER_VERTICAL);
            wmRow.setMinimumHeight(DriggyMd3.dp(activity, 44));
            wmRow.setPadding(
                    DriggyMd3.dp(activity, 12),
                    DriggyMd3.dp(activity, 6),
                    DriggyMd3.dp(activity, 12),
                    DriggyMd3.dp(activity, 6)
            );
            GradientDrawable wmBg = new GradientDrawable();
            wmBg.setColor(m3.surfaceContainer);
            wmBg.setCornerRadius(DriggyMd3.dp(activity, m3.expressive ? 16 : 12));
            wmRow.setBackground(wmBg);
            LinearLayout.LayoutParams wmLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wmLp.bottomMargin = DriggyMd3.dp(activity, 8);

            final DriggyMd3.ShapeView wmBadge = new DriggyMd3.ShapeView(
                    activity,
                    m3.expressive ? DriggyMd3.ShapeKind.SOFT_HEX : DriggyMd3.ShapeKind.SQUIRCLE,
                    noWatermarkChoice[0] ? m3.primaryContainer : m3.secondaryContainer,
                    0,
                    DriggyMd3.GlyphKind.SHIELD,
                    noWatermarkChoice[0] ? m3.onPrimaryContainer : m3.onSecondaryContainer
            );
            wmRow.addView(wmBadge, new LinearLayout.LayoutParams(
                    DriggyMd3.dp(activity, 28), DriggyMd3.dp(activity, 28)));

            TextView wmLabel = new TextView(activity);
            wmLabel.setText("Без водяного знака");
            wmLabel.setTextColor(m3.onSurface);
            wmLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            wmLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams wmTextLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            wmTextLp.leftMargin = DriggyMd3.dp(activity, 10);
            wmRow.addView(wmLabel, wmTextLp);

            final DriggyMd3.M3SwitchView wmSwitch = new DriggyMd3.M3SwitchView(
                    activity, m3, noWatermarkChoice[0]);
            wmRow.addView(wmSwitch);
            body.addView(wmRow, wmLp);

            LinearLayout listContainer = new LinearLayout(activity);
            listContainer.setOrientation(LinearLayout.VERTICAL);

            final LinearLayout[] rowViews = new LinearLayout[count];
            final DriggyMd3.ShapeView[] shapeViews = new DriggyMd3.ShapeView[count];
            final M3RadioDot[] radioViews = new M3RadioDot[count];
            final TextView[] rowTitleViews = new TextView[count];
            final TextView[] rowSubViews = new TextView[count];

            final Runnable updateHeaderSubtitle = new Runnable() {
                @Override
                public void run() {
                    Mp4Option cur = options.get(selectedIndex[0]);
                    if (cur.isAudioOnly) {
                        subtitleTv.setText("Звуковая дорожка · в папку Music/Driggy");
                    } else if (noWatermarkChoice[0]) {
                        subtitleTv.setText("Видео (MP4) или звук · без логотипа TikTok");
                    } else {
                        subtitleTv.setText("Оригинал TikTok · с водяным знаком");
                    }
                }
            };

            final Runnable applySelectionStyles = new Runnable() {
                @Override
                public void run() {
                    int sel = selectedIndex[0];
                    for (int idx = 0; idx < count; idx++) {
                        boolean active = (idx == sel);
                        Mp4Option opt = options.get(idx);
                        int fill = active ? m3.primaryContainer : m3.surfaceContainerLow;
                        int titleClr = active ? m3.onPrimaryContainer : m3.onSurface;
                        int subClr = active ? m3.onPrimaryContainer : m3.onSurfaceVariant;
                        DriggyMd3.ShapeKind sk = opt.isAudioOnly
                                ? (m3.expressive ? DriggyMd3.ShapeKind.GEM : DriggyMd3.ShapeKind.SQUIRCLE)
                                : (m3.expressive
                                        ? QUALITY_SHAPES[idx % QUALITY_SHAPES.length]
                                        : DriggyMd3.ShapeKind.SQUIRCLE);
                        DriggyMd3.GlyphKind baseGlyph = opt.isAudioOnly
                                ? DriggyMd3.GlyphKind.MIC
                                : DriggyMd3.GlyphKind.DOWNLOAD;
                        rowViews[idx].setBackground(DriggyMd3.groupedCardDrawable(
                                idx, count, fill, 0, density, outerDp, innerDp));
                        shapeViews[idx].configure(
                                sk,
                                active ? m3.primary : m3.secondaryContainer,
                                0,
                                active ? DriggyMd3.GlyphKind.CHECK : baseGlyph,
                                active ? m3.onPrimary : m3.onSecondaryContainer
                        );
                        radioViews[idx].setSelectedState(active, m3.primary, m3.outline);
                        rowTitleViews[idx].setTextColor(titleClr);
                        rowSubViews[idx].setTextColor(subClr);
                    }
                    updateHeaderSubtitle.run();
                }
            };

            wmSwitch.setOnCheckedChangeListener(new DriggyMd3.M3SwitchView.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(DriggyMd3.M3SwitchView view, boolean isChecked) {
                    noWatermarkChoice[0] = isChecked;
                    wmBadge.configure(
                            m3.expressive ? DriggyMd3.ShapeKind.SOFT_HEX : DriggyMd3.ShapeKind.SQUIRCLE,
                            isChecked ? m3.primaryContainer : m3.secondaryContainer,
                            0,
                            DriggyMd3.GlyphKind.SHIELD,
                            isChecked ? m3.onPrimaryContainer : m3.onSecondaryContainer
                    );
                    updateHeaderSubtitle.run();
                }
            });
            wmRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    wmSwitch.toggle();
                }
            });

            for (int i = 0; i < count; i++) {
                final int rowIdx = i;
                final Mp4Option opt = options.get(i);
                final boolean isBest = (!opt.isAudioOnly && i == 0);
                final DriggyMd3.ShapeKind sk = opt.isAudioOnly
                        ? (m3.expressive ? DriggyMd3.ShapeKind.GEM : DriggyMd3.ShapeKind.SQUIRCLE)
                        : (m3.expressive
                                ? QUALITY_SHAPES[i % QUALITY_SHAPES.length]
                                : DriggyMd3.ShapeKind.SQUIRCLE);

                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(DriggyMd3.dp(activity, 46));
                row.setPadding(
                        DriggyMd3.dp(activity, 10),
                        DriggyMd3.dp(activity, 6),
                        DriggyMd3.dp(activity, 12),
                        DriggyMd3.dp(activity, 6)
                );

                final DriggyMd3.ShapeView shapeBadge = new DriggyMd3.ShapeView(
                        activity,
                        sk,
                        m3.secondaryContainer,
                        0,
                        opt.isAudioOnly ? DriggyMd3.GlyphKind.MIC : DriggyMd3.GlyphKind.DOWNLOAD,
                        m3.onSecondaryContainer
                );
                row.addView(shapeBadge, new LinearLayout.LayoutParams(
                        DriggyMd3.dp(activity, 32), DriggyMd3.dp(activity, 32)));

                LinearLayout textCol = new LinearLayout(activity);
                textCol.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                textLp.leftMargin = DriggyMd3.dp(activity, 10);
                textLp.rightMargin = DriggyMd3.dp(activity, 8);

                TextView rTitleTv = new TextView(activity);
                rTitleTv.setText(opt.optionTitle(isBest));
                rTitleTv.setSingleLine(true);
                rTitleTv.setEllipsize(TextUtils.TruncateAt.END);
                rTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                rTitleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                textCol.addView(rTitleTv);

                TextView rSubTv = new TextView(activity);
                rSubTv.setText(opt.optionSubtitle());
                rSubTv.setSingleLine(true);
                rSubTv.setEllipsize(TextUtils.TruncateAt.END);
                rSubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                textCol.addView(rSubTv);
                row.addView(textCol, textLp);

                M3RadioDot radio = new M3RadioDot(activity, m3, i == selectedIndex[0]);
                row.addView(radio, new LinearLayout.LayoutParams(
                        DriggyMd3.dp(activity, 18), DriggyMd3.dp(activity, 18)));

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (selectedIndex[0] != rowIdx) {
                            selectedIndex[0] = rowIdx;
                            applySelectionStyles.run();
                            shapeBadge.animate().scaleX(1.10f).scaleY(1.10f).setDuration(90L)
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            shapeBadge.animate().scaleX(1f).scaleY(1f).setDuration(130L).start();
                                        }
                                    }).start();
                        }
                    }
                });
                DriggyMd3.attachPressMotion(row);

                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.bottomMargin = (i == count - 1) ? 0 : DriggyMd3.dp(activity, 2);

                rowViews[i] = row;
                shapeViews[i] = shapeBadge;
                radioViews[i] = radio;
                rowTitleViews[i] = rTitleTv;
                rowSubViews[i] = rSubTv;
                listContainer.addView(row, rowLp);
            }

            applySelectionStyles.run();

            final int maxScrollPx = DriggyMd3.dp(activity, 184);
            ScrollView scroller = new ScrollView(activity) {
                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    int mode = MeasureSpec.getMode(heightMeasureSpec);
                    int size = MeasureSpec.getSize(heightMeasureSpec);
                    int capped = (mode == MeasureSpec.UNSPECIFIED || size <= 0)
                            ? maxScrollPx
                            : Math.min(size, maxScrollPx);
                    super.onMeasure(
                            widthMeasureSpec,
                            MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST)
                    );
                }
            };
            scroller.setVerticalScrollBarEnabled(false);
            scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroller.addView(listContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            body.addView(scroller, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout actionsRow = new LinearLayout(activity);
            actionsRow.setOrientation(LinearLayout.HORIZONTAL);
            actionsRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actionsLp.topMargin = DriggyMd3.dp(activity, 10);

            TextView cancelBtn = DriggyMd3.makeTonalButton(activity, m3, "Отмена", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (sheetHolder[0] != null) {
                        sheetHolder[0].cancel();
                    }
                }
            });
            LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cancelLp.rightMargin = DriggyMd3.dp(activity, 8);
            actionsRow.addView(cancelBtn, cancelLp);

            final Mp4Option fallbackVideo = (!options.isEmpty() && !options.get(0).isAudioOnly) ? options.get(0) : null;
            TextView saveBtn = DriggyMd3.makeFilledButton(activity, m3, "Скачать", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (started[0]) return;
                    started[0] = true;
                    if (sheetHolder[0] != null) {
                        try {
                            sheetHolder[0].dismiss();
                        } catch (Throwable ignored) {
                        }
                    }
                    Mp4Option chosen = options.get(selectedIndex[0]);
                    if (chosen.isAudioOnly) {
                        saveAudioOnlyAsync(activity, aweme, chosen, fallbackVideo);
                    } else {
                        triggerDownloadWithOption(
                                baseAction, activity, downloadStruct, execMethodName,
                                aweme, chosen, noWatermarkChoice[0]);
                    }
                }
            });
            LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
            actionsRow.addView(saveBtn, saveLp);
            body.addView(actionsRow, actionsLp);

            Dialog sheet = DriggyMd3.showM3BottomSheet(activity, m3, null, body);
            sheetHolder[0] = sheet;
            if (sheet == null) {
                if (fallbackVideo != null) {
                    triggerDownloadWithOption(
                            baseAction, activity, downloadStruct, execMethodName,
                            aweme, fallbackVideo, noWatermarkChoice[0]);
                } else {
                    saveAudioOnlyAsync(activity, aweme, options.get(0), null);
                }
            }
        } catch (Throwable ignored) {
            Mp4Option first = options.get(0);
            if (first.isAudioOnly) {
                saveAudioOnlyAsync(activity, aweme, first, null);
            } else {
                triggerDownloadWithOption(
                        baseAction, activity, downloadStruct, execMethodName,
                        aweme, first, DriggyConfig.noWatermark());
            }
        }
    }

    private static void triggerDownloadWithOption(
            Object baseAction,
            Activity activity,
            Object downloadStruct,
            String execMethodName,
            Aweme aweme,
            Mp4Option option,
            boolean noWatermark
    ) {
        recordSelection(aweme, option, noWatermark);
        invokeOriginalExecute(baseAction, activity, downloadStruct, execMethodName);
    }

    private static void recordSelection(Aweme aweme, Mp4Option option, boolean noWatermark) {
        if (aweme == null || option == null || !hasDeliverableUrls(option.urlModel)) {
            return;
        }
        String aid = safeAid(aweme);
        SelectedQuality entry = new SelectedQuality(aid, option.urlModel, option.cacheSalt, noWatermark);
        if (aid != null && !aid.isEmpty()) {
            SELECTED_BY_AID.put(aid, entry);
        }
        try {
            Video v = aweme.getVideo();
            if (v != null) {
                SELECTED_BY_VIDEO.put(v, entry);
            }
        } catch (Throwable ignored) {
        }
        lastSelection = entry;
    }

    private static void saveAudioOnlyAsync(
            final Activity activity,
            final Aweme aweme,
            final Mp4Option audioOption,
            final Mp4Option fallbackVideoOption
    ) {
        DriggyMd3.showOverlaySnackbar(activity, "Сохраняем звук...", null, null);
        AUDIO_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                String savedDisplayName = null;
                String errorMsg = "Не удалось скачать звуковую дорожку.";
                File cacheDir = activity.getCacheDir();
                long stamp = System.currentTimeMillis();
                File tmpAudio = cacheDir != null ? new File(cacheDir, "driggy_aud_" + stamp + ".bin") : null;
                File tmpMp4 = cacheDir != null ? new File(cacheDir, "driggy_vid_" + stamp + ".mp4") : null;
                File tmpM4a = cacheDir != null ? new File(cacheDir, "driggy_ext_" + stamp + ".m4a") : null;

                try {
                    File readyFile = null;
                    String ext = ".mp3";
                    String mime = "audio/mpeg";

                    List<String> audioUrls = extractUrlStrings(audioOption != null ? audioOption.urlModel : null);
                    if (!audioUrls.isEmpty() && tmpAudio != null) {
                        StringBuilder err = new StringBuilder();
                        if (AdClipTrimmer.downloadFirstPlayable(audioUrls, tmpAudio, err) && tmpAudio.length() > 1024L) {
                            readyFile = tmpAudio;
                            if (looksLikeMp4Container(tmpAudio) || containsExt(audioUrls, ".m4a")) {
                                ext = ".m4a";
                                mime = "audio/mp4";
                            }
                        } else if (err.length() > 0) {
                            errorMsg = err.toString();
                        }
                    }

                    if (readyFile == null && fallbackVideoOption != null && tmpMp4 != null && tmpM4a != null) {
                        List<String> videoUrls = extractUrlStrings(fallbackVideoOption.urlModel);
                        if (!videoUrls.isEmpty()
                                && AdClipTrimmer.downloadFirstPlayable(videoUrls, tmpMp4, null)
                                && AdClipTrimmer.extractAudioTrack(tmpMp4, tmpM4a)
                                && tmpM4a.length() > 1024L) {
                            readyFile = tmpM4a;
                            ext = ".m4a";
                            mime = "audio/mp4";
                        }
                    }

                    if (readyFile != null) {
                        String baseName = buildSafeAudioFileName(aweme, audioOption);
                        String displayName = baseName + ext;
                        savedDisplayName = writeAudioToMusicFolder(activity, readyFile, displayName, mime);
                        if (savedDisplayName == null) {
                            errorMsg = "Не удалось записать файл в Music/Driggy.";
                        }
                    }
                } catch (Throwable t) {
                    errorMsg = t.getMessage() != null ? t.getMessage() : "Ошибка сохранения звука";
                } finally {
                    deleteQuietly(tmpAudio);
                    deleteQuietly(tmpMp4);
                    deleteQuietly(tmpM4a);
                }

                final String finalSaved = savedDisplayName;
                final String finalErr = errorMsg;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (finalSaved != null) {
                            DriggyMd3.showOverlaySnackbar(
                                    activity,
                                    "Звук сохранён: Music/Driggy/" + finalSaved,
                                    null, null
                            );
                        } else {
                            DriggyMd3.showOverlaySnackbar(activity, finalErr, null, null);
                        }
                    }
                });
            }
        });
    }

    private static List<String> extractUrlStrings(UrlModel um) {
        if (um == null) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        try {
            List<?> raw = um.getUrlList();
            if (raw != null) {
                for (Object o : raw) {
                    if (o instanceof String) {
                        String s = ((String) o).trim();
                        if (s.startsWith("http")) {
                            out.add(s);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean containsExt(List<String> urls, String ext) {
        for (String u : urls) {
            if (u != null && u.toLowerCase(Locale.ROOT).contains(ext)) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeMp4Container(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[12];
            int n = fis.read(buf);
            return n >= 8 && buf[4] == 'f' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p';
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String buildSafeAudioFileName(Aweme aweme, Mp4Option opt) {
        String raw = opt != null ? opt.audioLabel : null;
        if (raw != null) {
            if (raw.startsWith("MP3 · ")) raw = raw.substring(6);
            else if (raw.startsWith("M4A · ")) raw = raw.substring(6);
        }
        if (raw == null || raw.isEmpty()) {
            String aid = safeAid(aweme);
            raw = "Driggy_" + (aid != null && !aid.isEmpty() ? aid : String.valueOf(System.currentTimeMillis()));
        } else {
            String aid = safeAid(aweme);
            if (aid != null && !aid.isEmpty()) {
                raw = raw + "_" + aid.substring(Math.max(0, aid.length() - 6));
            }
        }
        String sanitized = raw.replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "_").trim();
        if (sanitized.length() > 48) {
            sanitized = sanitized.substring(0, 48).trim();
        }
        return sanitized.isEmpty() ? ("Driggy_" + System.currentTimeMillis()) : sanitized;
    }

    private static String writeAudioToMusicFolder(
            Activity activity,
            File sourceFile,
            String displayName,
            String mimeType
    ) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver cr = activity.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                cv.put("relative_path", Environment.DIRECTORY_MUSIC + "/Driggy");
                cv.put("is_pending", Integer.valueOf(1));
                Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (InputStream in = new FileInputStream(sourceFile);
                         OutputStream out = cr.openOutputStream(uri)) {
                        if (out == null) {
                            cr.delete(uri, null, null);
                            return null;
                        }
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            out.write(buf, 0, n);
                        }
                        out.flush();
                    }
                    ContentValues done = new ContentValues();
                    done.put("is_pending", Integer.valueOf(0));
                    cr.update(uri, done, null, null);
                    return displayName;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            File musicDir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    "Driggy");
            if (!musicDir.exists()) {
                musicDir.mkdirs();
            }
            File dst = new File(musicDir, displayName);
            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            MediaScannerConnection.scanFile(
                    activity.getApplicationContext(),
                    new String[]{dst.getAbsolutePath()},
                    new String[]{mimeType},
                    null
            );
            return displayName;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static SelectedQuality findActiveSelection(Aweme aweme) {
        if (aweme == null) {
            return null;
        }
        String aid = safeAid(aweme);
        if (aid != null && !aid.isEmpty()) {
            SelectedQuality s = SELECTED_BY_AID.get(aid);
            if (s != null) {
                if (s.isFresh()) {
                    return s;
                }
                SELECTED_BY_AID.remove(aid, s);
            }
        }
        try {
            Video v = aweme.getVideo();
            if (v != null) {
                SelectedQuality vs = SELECTED_BY_VIDEO.get(v);
                if (vs != null && vs.isFresh()) {
                    return vs;
                }
            }
        } catch (Throwable ignored) {
        }
        SelectedQuality fallback = lastSelection;
        if (fallback != null && fallback.isFresh()
                && (aid == null || aid.isEmpty() || aid.equals(fallback.aid))) {
            return fallback;
        }
        return null;
    }

    private static void invokeOriginalExecute(
            Object baseAction,
            Activity activity,
            Object downloadStruct,
            String execMethodName
    ) {
        if (baseAction == null || activity == null || downloadStruct == null || execMethodName == null) {
            return;
        }
        Method target = findExecuteMethod(baseAction.getClass(), downloadStruct.getClass(), execMethodName);
        if (target == null) {
            return;
        }
        BYPASS_ACTION.set(baseAction);
        try {
            target.invoke(baseAction, activity, downloadStruct);
        } catch (Throwable ignored) {
        } finally {
            BYPASS_ACTION.remove();
        }
    }

    private static Method findExecuteMethod(Class<?> actionClass, Class<?> structClass, String methodName) {
        for (Class<?> c = actionClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!methodName.equals(m.getName())) continue;
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 2
                        && params[0].isAssignableFrom(Activity.class)
                        && params[1].isAssignableFrom(structClass)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static List<Mp4Option> collectMp4Options(Aweme aweme) {
        if (aweme == null || isPhotoPost(aweme)) {
            return Collections.emptyList();
        }
        Video video;
        try {
            video = aweme.getVideo();
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        if (video == null) {
            return Collections.emptyList();
        }

        int videoW = Math.max(0, invokeInt(video, "getWidth"));
        int videoH = Math.max(0, invokeInt(video, "getHeight"));
        int durationMs = 0;
        try {
            durationMs = Math.max(0, video.getDuration());
        } catch (Throwable ignored) {
        }

        Map<String, Mp4Option> dedup = new LinkedHashMap<String, Mp4Option>();

        List<?> bitRates = invokeList(video, "getBitRate");
        if (bitRates == null || bitRates.isEmpty()) {
            bitRates = invokeList(video, "getRawBitRate");
        }
        if (bitRates != null) {
            for (int i = 0; i < bitRates.size(); i++) {
                Object br = bitRates.get(i);
                if (br == null || invokeBool(br, "isDash")) {
                    continue;
                }
                Object simExtra = invokeNoArg(br, "getSimVideoExtra");
                if ("dash".equalsIgnoreCase(invokeString(simExtra, "getFormat"))) {
                    continue;
                }
                String fmt = invokeString(br, "getFormat");
                if (!isMp4FormatString(fmt)) {
                    continue;
                }
                UrlModel um = resolveBitRateUrlModel(br);
                if (!hasUsableMp4Urls(um)) {
                    continue;
                }
                int w = Math.max(0, invokeInt(br, "getVideoWidth"));
                int h = Math.max(0, invokeInt(br, "getVideoHeight"));
                if (w <= 0 || h <= 0) {
                    w = Math.max(w, safeWidth(um));
                    h = Math.max(h, safeHeight(um));
                }
                String gear = invokeString(br, "getGearName");
                if ((w <= 0 || h <= 0) && gear != null) {
                    int parsed = parseResolutionHint(gear);
                    if (parsed > 0) {
                        if (videoW > 0 && videoH > 0) {
                            if (videoW <= videoH) {
                                w = parsed;
                                h = Math.round(parsed * (videoH / (float) videoW));
                            } else {
                                h = parsed;
                                w = Math.round(parsed * (videoW / (float) videoH));
                            }
                        } else {
                            w = parsed;
                            h = parsed;
                        }
                    }
                }
                if (w <= 0 || h <= 0) {
                    w = videoW;
                    h = videoH;
                }
                int rate = Math.max(0, invokeInt(br, "getBitRate"));
                int bytevc1 = invokeInt(br, "isBytevc1");
                String codec = (bytevc1 == 1 || (gear != null && gear.toLowerCase(Locale.ROOT).contains("bytevc")))
                        ? "HEVC"
                        : "H.264";
                long fps = Math.max(0L, invokeLong(br, "getFps"));
                long size = Math.max(0L, invokeInt(br, "getSize"));
                if (size <= 0L && rate > 0 && durationMs > 0) {
                    size = ((long) rate * (long) durationMs) / 8000L;
                }
                Mp4Option opt = new Mp4Option(
                        um, w, h, rate, fps, size, codec, gear, rate > 0, false, null,
                        "br_" + w + "x" + h + "_" + rate + "_" + codec + "_" + i);
                addDeduplicatedOption(dedup, opt);
            }
        }

        try {
            UrlModel noWm = video.getDownloadNoWatermarkAddr();
            addDirectVideoCandidate(dedup, noWm, videoW, videoH, "H.264", "nowm");
        } catch (Throwable ignored) {
        }
        addDirectVideoCandidate(dedup, invokeUrlModel(video, "getPlayAddrH264"), videoW, videoH, "H.264", "h264");
        addDirectVideoCandidate(dedup, invokeUrlModel(video, "getPlayAddrBytevc1"), videoW, videoH, "HEVC", "hevc");
        try {
            addDirectVideoCandidate(dedup, video.getPlayAddr(), videoW, videoH, "H.264", "play");
        } catch (Throwable ignored) {
        }
        if (dedup.isEmpty()) {
            try {
                addDirectVideoCandidate(dedup, video.getDownloadAddr(), videoW, videoH, "H.264", "dl");
            } catch (Throwable ignored) {
            }
        }

        List<Mp4Option> sorted = new ArrayList<Mp4Option>(dedup.values());
        Collections.sort(sorted, new Comparator<Mp4Option>() {
            @Override
            public int compare(Mp4Option a, Mp4Option b) {
                int c = Integer.compare(b.shortSide, a.shortSide);
                if (c != 0) return c;
                long areaA = (long) a.width * (long) a.height;
                long areaB = (long) b.width * (long) b.height;
                c = Long.compare(areaB, areaA);
                if (c != 0) return c;
                c = Integer.compare(b.bitRate, a.bitRate);
                if (c != 0) return c;
                c = Long.compare(b.sizeBytes, a.sizeBytes);
                if (c != 0) return c;
                c = Boolean.compare(b.hasExplicitBitrate, a.hasExplicitBitrate);
                if (c != 0) return c;
                // При прочих равных отдаём приоритет H.264 ради максимальной совместимости MP4
                return "H.264".equals(b.codec) ? 1 : ("H.264".equals(a.codec) ? -1 : 0);
            }
        });

        Mp4Option audioOpt = buildAudioOption(aweme, sorted.isEmpty() ? null : sorted.get(0));
        if (audioOpt != null) {
            sorted.add(audioOpt);
        }
        return sorted;
    }

    private static Mp4Option buildAudioOption(Aweme aweme, Mp4Option bestVideo) {
        try {
            Object music = invokeNoArg(aweme, "getMusic");
            UrlModel playUrl = null;
            String title = null;
            String author = null;
            if (music != null) {
                playUrl = invokeUrlModel(music, "getPlayUrl");
                if (!hasDeliverableUrls(playUrl)) {
                    playUrl = invokeUrlModel(music, "getReuseAudioPlayUrl");
                }
                title = invokeString(music, "getMusicName");
                author = invokeString(music, "getAuthorName");
            }
            if (!hasDeliverableUrls(playUrl) && bestVideo == null) {
                return null;
            }
            String label = null;
            if (title != null && !title.trim().isEmpty()) {
                label = title.trim();
                if (author != null && !author.trim().isEmpty() && !label.contains(author.trim())) {
                    label = label + " — " + author.trim();
                }
            } else if (author != null && !author.trim().isEmpty()) {
                label = author.trim();
            }
            String subtitle = label != null
                    ? ((hasDeliverableUrls(playUrl) ? "MP3 · " : "M4A · ") + label)
                    : (hasDeliverableUrls(playUrl) ? "MP3 · оригинальный звук" : "M4A · извлечь аудио из видео");
            return new Mp4Option(
                    playUrl, 0, 0, 0, 0L, 0L,
                    hasDeliverableUrls(playUrl) ? "MP3" : "M4A",
                    "audio", false, true, subtitle, "audio"
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void addDirectVideoCandidate(
            Map<String, Mp4Option> dedup,
            UrlModel um,
            int fallbackW,
            int fallbackH,
            String codec,
            String tag
    ) {
        if (!hasUsableMp4Urls(um)) {
            return;
        }
        String urlSig = primaryUrlSignature(um);
        int w = safeWidth(um) > 0 ? safeWidth(um) : fallbackW;
        int h = safeHeight(um) > 0 ? safeHeight(um) : fallbackH;
        int side = (w > 0 && h > 0) ? Math.min(w, h) : Math.max(w, h);
        for (Mp4Option existing : dedup.values()) {
            if (urlSig != null && urlSig.equals(primaryUrlSignature(existing.urlModel))) {
                return;
            }
            if (side > 0 && existing.shortSide == side && codec.equals(existing.codec)
                    && existing.hasExplicitBitrate) {
                return;
            }
        }
        long size = Math.max(0L, invokeLong(um, "getSize"));
        int rate = Math.max(0, invokeInt(um, "getBitRate"));
        Mp4Option opt = new Mp4Option(
                um, w, h, rate, 0L, size, codec, tag, false, false, null, tag + "_" + w + "x" + h);
        addDeduplicatedOption(dedup, opt);
    }

    private static void addDeduplicatedOption(Map<String, Mp4Option> dedup, Mp4Option candidate) {
        int band = candidate.shortSide > 0 ? candidate.shortSide : Math.max(candidate.width, candidate.height);
        String key = band + "|" + candidate.codec;
        String urlSig = primaryUrlSignature(candidate.urlModel);
        if (urlSig != null) {
            for (Mp4Option existing : dedup.values()) {
                if (urlSig.equals(primaryUrlSignature(existing.urlModel))) {
                    return;
                }
            }
        }
        Mp4Option prev = dedup.get(key);
        if (prev == null || candidate.bitRate > prev.bitRate || candidate.sizeBytes > prev.sizeBytes) {
            dedup.put(key, candidate);
        }
    }

    private static boolean isMp4FormatString(String fmt) {
        if (fmt == null || fmt.trim().isEmpty()) {
            return true;
        }
        String low = fmt.trim().toLowerCase(Locale.ROOT);
        if (low.contains("mp4")) {
            return true;
        }
        return !low.contains("dash")
                && !low.contains("mp3")
                && !low.contains("m4a")
                && !low.contains("aac")
                && !low.contains("hls")
                && !low.contains("m3u8")
                && !low.contains("webm");
    }

    private static boolean hasUsableMp4Urls(UrlModel model) {
        if (!hasDeliverableUrls(model)) {
            return false;
        }
        try {
            List<?> links = model.getUrlList();
            for (Object linkObj : links) {
                if (!(linkObj instanceof String)) continue;
                String s = ((String) linkObj).trim();
                if (s.isEmpty() || !s.startsWith("http")) continue;
                String low = s.toLowerCase(Locale.ROOT);
                if (low.contains(".m3u8")
                        || low.contains(".mpd")
                        || low.contains(".mp3")
                        || low.contains(".m4a")
                        || low.contains("video_dash")
                        || low.contains("is_dash=1")
                        || low.contains("audio_only")
                        || low.contains("mime_type=audio")) {
                    continue;
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String primaryUrlSignature(UrlModel model) {
        if (model == null) return null;
        try {
            List<?> links = model.getUrlList();
            if (links == null) return null;
            for (Object o : links) {
                if (o instanceof String && !((String) o).isEmpty()) {
                    String s = (String) o;
                    int q = s.indexOf('?');
                    return q > 0 ? s.substring(0, q) : s;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static UrlModel resolveBitRateUrlModel(Object br) {
        UrlModel um = invokeUrlModel(br, "getPlayAddr");
        if (hasDeliverableUrls(um)) {
            return um;
        }
        List<?> urls = invokeList(br, "urlList");
        if (urls != null && !urls.isEmpty()) {
            UrlModel synthetic = new UrlModel();
            synthetic.setUrlList(urls);
            return synthetic;
        }
        return null;
    }

    private static int parseResolutionHint(String text) {
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("2160")) return 2160;
        if (low.contains("1440")) return 1440;
        if (low.contains("1080")) return 1080;
        if (low.contains("720")) return 720;
        if (low.contains("540")) return 540;
        if (low.contains("480")) return 480;
        if (low.contains("360")) return 360;
        return 0;
    }

    private static Aweme extractAwemeFromStruct(Object struct) {
        if (struct instanceof Aweme) {
            return (Aweme) struct;
        }
        for (Class<?> c = struct.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Aweme.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(struct);
                        if (v instanceof Aweme) {
                            return (Aweme) v;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static boolean isPhotoPost(Aweme aweme) {
        try {
            if (aweme.getAwemeType() == 150) return true;
            if (aweme.getPhotoModeImageInfo() != null) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Field findUrlModelField(Class<?> cls) {
        try {
            Field f = cls.getDeclaredField("LIZ");
            if (UrlModel.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        for (Field f : cls.getDeclaredFields()) {
            if (UrlModel.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static Field findCacheKeyStringField(Object holder) {
        Class<?> cls = holder.getClass();
        try {
            Field f = cls.getDeclaredField("LIZIZ");
            if (f.getType() == String.class) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        for (Field f : cls.getDeclaredFields()) {
            if (f.getType() == String.class) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(holder);
                    if (v instanceof String) {
                        String s = (String) v;
                        if (s.length() == 32 && !"download".equals(s)) {
                            return f;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static String safeAid(Aweme aweme) {
        try {
            return aweme.getAid();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int safeWidth(UrlModel um) {
        try {
            return um != null ? Math.max(0, um.getWidth()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int safeHeight(UrlModel um) {
        try {
            return um != null ? Math.max(0, um.getHeight()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String md5Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bytes = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void dismissSafely(Dialog d) {
        if (d == null) return;
        try {
            if (d.isShowing()) {
                d.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int invokeInt(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return res instanceof Number ? ((Number) res).intValue() : 0;
    }

    private static long invokeLong(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return res instanceof Number ? ((Number) res).longValue() : 0L;
    }

    private static boolean invokeBool(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return Boolean.TRUE.equals(res);
    }

    private static String invokeString(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return res instanceof String ? (String) res : null;
    }

    private static List<?> invokeList(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return res instanceof List ? (List<?>) res : null;
    }

    private static UrlModel invokeUrlModel(Object target, String name) {
        Object res = invokeNoArg(target, name);
        return res instanceof UrlModel ? (UrlModel) res : null;
    }

    // ------------------- Выбор адреса без водяного знака

    public static UrlModel getDownloadAddr(Video video) {
        if (video == null) {
            return null;
        }
        SelectedQuality picked = SELECTED_BY_VIDEO.get(video);
        if (picked != null && picked.isFresh()) {
            if (!picked.noWatermark) {
                return video.getDownloadAddr();
            }
            if (hasDeliverableUrls(picked.urlModel)) {
                return picked.urlModel;
            }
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
