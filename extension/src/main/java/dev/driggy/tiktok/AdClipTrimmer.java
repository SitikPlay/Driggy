/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Скачивает исходный ролик в кэш и нарезает точный MP4-фрагмент [startMs, endMs]
 * средствами Android SDK MediaExtractor + MediaMuxer (без сторонних нативных библиотек).
 */
final class AdClipTrimmer {

    private static final String TAG = "DriggyAdTrim";
    private static final int MAX_DOWNLOAD_BYTES = 56 * 1024 * 1024;
    private static final int MAX_CLIP_BYTES = 3 * 1024 * 1024; // с запасом под Base64 < 4.5 МБ (лимит serverless-прокси)
    private static volatile String cachedUserAgent;

    static final class TrimmedClip {
        final boolean ok;
        final byte[] bytes;
        final String mimeType;
        final String error;

        TrimmedClip(boolean ok, byte[] bytes, String mimeType, String error) {
            this.ok = ok;
            this.bytes = bytes;
            this.mimeType = mimeType;
            this.error = error;
        }
    }

    private AdClipTrimmer() {}

    static TrimmedClip downloadAndTrim(Context context, List<String> videoUrls, long startMs, long endMs) {
        if (context == null || videoUrls == null || videoUrls.isEmpty()) {
            return new TrimmedClip(false, null, "", "Не удалось получить прямую ссылку на видеопоток.");
        }
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) {
            return new TrimmedClip(false, null, "", "Кэш-директория недоступна.");
        }

        long stamp = System.currentTimeMillis();
        File srcFile = new File(cacheDir, "driggy_ad_src_" + stamp + ".mp4");
        try {
            StringBuilder lastErr = new StringBuilder();
            if (!downloadFirstPlayable(videoUrls, srcFile, lastErr) || srcFile.length() == 0L) {
                return new TrimmedClip(false, null, "",
                        "Не удалось скачать видеопоток для вырезки"
                                + (lastErr.length() == 0 ? "." : ": " + lastErr));
            }
            return trimLocalFile(srcFile, startMs, endMs);
        } finally {
            try { srcFile.delete(); } catch (Throwable ignored) {}
        }
    }

    static boolean downloadFirstPlayable(List<String> videoUrls, File target, StringBuilder outError) {
        if (videoUrls == null || videoUrls.isEmpty() || target == null) {
            if (outError != null) outError.append("нет ссылок на видеопоток");
            return false;
        }
        String lastErr = "";
        for (String url : videoUrls) {
            if (url == null || !url.startsWith("http")) continue;
            try {
                if (downloadUrlToFile(url, target) && target.length() > 2048L) {
                    return true;
                }
            } catch (Throwable t) {
                lastErr = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            }
        }
        if (outError != null && !lastErr.isEmpty()) {
            outError.append(lastErr);
        }
        return false;
    }

    static TrimmedClip trimLocalFile(File srcFile, long startMs, long endMs) {
        if (srcFile == null || !srcFile.isFile() || srcFile.length() == 0L) {
            return new TrimmedClip(false, null, "", "Локальный видеофайл недоступен.");
        }
        File outFile = new File(srcFile.getParentFile(), "driggy_ad_cut_" + System.currentTimeMillis() + ".mp4");
        try {
            long clipDurationMs = Math.max(1000L, endMs - startMs);
            if (trimMp4WithMuxer(srcFile, outFile, startMs, startMs + clipDurationMs)
                    && outFile.length() > 1024L
                    && outFile.length() <= MAX_CLIP_BYTES) {
                return new TrimmedClip(true, readFileBytes(outFile), "video/mp4", "");
            }

            // Запасной вариант: если контейнер/кодек не допускает быструю перепаковку без перекодирования
            // либо фрагмент превышает 3 МБ, извлекаем ключевой кадр из середины отрезка в JPEG.
            byte[] frameJpg = extractFallbackFrame(srcFile, startMs + (clipDurationMs / 2L));
            if (frameJpg != null && frameJpg.length > 0) {
                return new TrimmedClip(true, frameJpg, "image/jpeg", "");
            }

            return new TrimmedClip(false, null, "", "Не удалось вырезать указанный отрезок видео.");
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка вырезки клипа", t);
            return new TrimmedClip(false, null, "", "Ошибка обработки видео: " + t.getMessage());
        } finally {
            try { outFile.delete(); } catch (Throwable ignored) {}
        }
    }

    static boolean downloadUrlToFile(String rawUrl, File target) throws Exception {
        String current = rawUrl;
        for (int hops = 0; hops < 4; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", resolveUserAgent());
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) return false;
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                return false;
            }
            try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(target)) {
                byte[] buf = new byte[16384];
                int total = 0;
                int n;
                while ((n = is.read(buf)) >= 0) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) {
                        break;
                    }
                    fos.write(buf, 0, n);
                }
                fos.flush();
                return total > 2048;
            } finally {
                conn.disconnect();
            }
        }
        return false;
    }

    static boolean extractAudioTrack(File src, File dst) {
        return remuxTracks(src, dst, false, true, 0L, 600_000L);
    }

    private static boolean trimMp4WithMuxer(File src, File dst, long startMs, long endMs) {
        return remuxTracks(src, dst, true, true, startMs, endMs);
    }

    private static boolean remuxTracks(
            File src,
            File dst,
            boolean includeVideo,
            boolean includeAudio,
            long startMs,
            long endMs
    ) {
        MediaExtractor extractor = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(src.getAbsolutePath());
            int trackCount = extractor.getTrackCount();
            if (trackCount <= 0) return false;

            muxer = new MediaMuxer(dst.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] dstTrackMap = new int[trackCount];
            int maxBufSize = 256 * 1024;
            int selectedTracks = 0;

            for (int i = 0; i < trackCount; i++) {
                dstTrackMap[i] = -1;
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                boolean take = (includeVideo && mime.startsWith("video/"))
                        || (includeAudio && mime.startsWith("audio/"));
                if (!take) {
                    continue;
                }
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    int s = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
                    if (s > maxBufSize && s <= 2 * 1024 * 1024) maxBufSize = s;
                }
                dstTrackMap[i] = muxer.addTrack(format);
                extractor.selectTrack(i);
                selectedTracks++;
            }
            if (selectedTracks == 0) return false;

            muxer.start();
            muxerStarted = true;

            long startUs = Math.max(0L, startMs) * 1000L;
            long endUs = Math.max(startUs + 500_000L, endMs * 1000L);
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }

            ByteBuffer buffer = ByteBuffer.allocate(maxBufSize);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long firstSampleUs = -1L;
            int samplesWritten = 0;

            while (true) {
                int trackIdx = extractor.getSampleTrackIndex();
                if (trackIdx < 0) break;
                long sampleUs = extractor.getSampleTime();
                if (sampleUs > endUs) break;

                int outTrack = trackIdx < dstTrackMap.length ? dstTrackMap[trackIdx] : -1;
                if (outTrack < 0) {
                    extractor.advance();
                    continue;
                }

                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;

                if (firstSampleUs < 0L) {
                    firstSampleUs = sampleUs;
                }
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = Math.max(0L, sampleUs - firstSampleUs);
                info.flags = extractor.getSampleFlags();
                muxer.writeSampleData(outTrack, buffer, info);
                samplesWritten++;
                extractor.advance();
            }
            return samplesWritten > 0;
        } catch (Throwable t) {
            Log.w(TAG, "MediaMuxer remux fallback", t);
            return false;
        } finally {
            if (muxer != null) {
                try {
                    if (muxerStarted) muxer.stop();
                } catch (Throwable ignored) {}
                try {
                    muxer.release();
                } catch (Throwable ignored) {}
            }
            if (extractor != null) {
                try { extractor.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private static byte[] extractFallbackFrame(File src, long midpointMs) {
        MediaMetadataRetriever mmr = null;
        try {
            mmr = new MediaMetadataRetriever();
            mmr.setDataSource(src.getAbsolutePath());
            Bitmap bmp = mmr.getFrameAtTime(Math.max(0L, midpointMs) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (bmp == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 86, out);
            bmp.recycle();
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (mmr != null) {
                try { mmr.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private static byte[] readFileBytes(File file) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static String resolveUserAgent() {
        String existing = cachedUserAgent;
        if (existing != null) return existing;
        long verCode = 2024802040L;
        try {
            Context ctx = AppContext.get();
            if (ctx != null) {
                android.content.pm.PackageInfo info = ctx.getPackageManager()
                        .getPackageInfo(ctx.getPackageName(), 0);
                if (info != null && info.versionCode > 0) {
                    verCode = info.versionCode;
                }
            }
        } catch (Throwable ignored) {
        }
        String ua = "com.zhiliaoapp.musically/" + verCode + " (Android)";
        cachedUserAgent = ua;
        return ua;
    }
}
