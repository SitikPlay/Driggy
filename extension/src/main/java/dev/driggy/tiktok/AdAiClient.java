/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
 * Клиент взаимодействия с серверным API для однократной проверки рекламы,
 * голосового поиска на русском и оглавления видео.
 * Секретные ключи и доступ к БД хранятся строго на сервере.
 */
final class AdAiClient {

    private static final String TAG = "DriggyAdAI";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final String CHAPTERS_CATALOG_FILE = "driggy_chapters_catalog.json";
    private static final String KEY_CHAPTERS_CAT_ETAG = "chapters_catalog_etag";
    private static final String KEY_CHAPTERS_CAT_LAST_MS = "chapters_catalog_last_ms";
    private static final long CHAPTERS_SYNC_MIN_INTERVAL_MS = 30L * 60_000L;

    private static final Object CATALOG_LOCK = new Object();
    private static volatile boolean catalogDiskLoaded;
    private static volatile String catalogMode = "full";
    private static volatile int catalogPrefixLen = 4;
    private static volatile Set<String> catalogHashes = Collections.emptySet();

    private static final class PrefixBucket {
        final String etag;
        final long fetchedAtMs;
        final Set<String> hashes;

        PrefixBucket(String etag, long fetchedAtMs, Set<String> hashes) {
            this.etag = etag;
            this.fetchedAtMs = fetchedAtMs;
            this.hashes = hashes;
        }
    }

    private static final Map<String, PrefixBucket> PREFIX_BUCKETS =
            Collections.synchronizedMap(new LinkedHashMap<String, PrefixBucket>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, PrefixBucket> eldest) {
                    return size() > 64;
                }
            });

    static final class FrameSample {
        final long tsMs;
        final String jpegBase64;

        FrameSample(long tsMs, String jpegBase64) {
            this.tsMs = tsMs;
            this.jpegBase64 = jpegBase64;
        }
    }

    static final class AdSegment {
        final long startMs;
        final long endMs;
        final String adType;
        final String brand;
        final String summary;

        AdSegment(long startMs, long endMs, String adType, String brand, String summary) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.adType = adType;
            this.brand = brand;
            this.summary = summary;
        }
    }

    static final class VideoChapter {
        final long startMs;
        final long endMs;
        final String title;

        VideoChapter(long startMs, long endMs, String title) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.title = title;
        }
    }

    static final class ChaptersResult {
        final boolean ok;
        final int httpCode;
        final List<VideoChapter> chapters;
        final String model;
        final String errorMessage;

        ChaptersResult(boolean ok, int httpCode, List<VideoChapter> chapters, String model, String errorMessage) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.chapters = chapters != null ? chapters : Collections.<VideoChapter>emptyList();
            this.model = model != null ? model : "";
            this.errorMessage = errorMessage != null ? errorMessage : "";
        }
    }

    static final class VoiceTranscribeResult {
        final boolean ok;
        final String query;
        final String model;
        final String errorMessage;

        VoiceTranscribeResult(boolean ok, String query, String model, String errorMessage) {
            this.ok = ok;
            this.query = query != null ? query : "";
            this.model = model != null ? model : "";
            this.errorMessage = errorMessage != null ? errorMessage : "";
        }
    }

    static final class ReportResult {
        final boolean ok;
        final String sampleId;
        final boolean clipSaved;
        final Boolean isAd;
        final String adType;
        final String brand;
        final String summary;
        final Double confidence;
        final String aiError;
        final String errorMessage;

        ReportResult(
                boolean ok,
                String sampleId,
                boolean clipSaved,
                Boolean isAd,
                String adType,
                String brand,
                String summary,
                Double confidence,
                String aiError,
                String errorMessage
        ) {
            this.ok = ok;
            this.sampleId = sampleId;
            this.clipSaved = clipSaved;
            this.isAd = isAd;
            this.adType = adType;
            this.brand = brand;
            this.summary = summary;
            this.confidence = confidence;
            this.aiError = aiError;
            this.errorMessage = errorMessage;
        }
    }

    interface SegmentsCallback {
        void onLoaded(List<AdSegment> segments);
    }

    private AdAiClient() {}

    static void fetchSegmentsAsync(final String awemeId, final SegmentsCallback callback) {
        if (callback == null) return;
        if (awemeId == null || awemeId.trim().isEmpty()) {
            callback.onLoaded(Collections.<AdSegment>emptyList());
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                callback.onLoaded(fetchSegmentsSync(awemeId));
            }
        });
    }

    static List<AdSegment> fetchSegmentsSync(String awemeId) {
        if (awemeId == null || awemeId.trim().isEmpty()) {
            return Collections.emptyList();
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return Collections.emptyList();
        }
        List<AdSegment> out = new ArrayList<AdSegment>();
        try {
            String q = URLEncoder.encode(awemeId.trim(), "UTF-8");
            BadgeSyncClient.HttpResult res = BadgeSyncClient.executeGetWithFailover(
                    AppContext.get(),
                    "/v1/ads/segments?aweme_id=" + q,
                    null,
                    null,
                    6000,
                    9000
            );
            if (res.is2xx() && !res.body.isEmpty()) {
                JSONObject json = new JSONObject(res.body);
                parseSegmentsInto(json.optJSONArray("segments"), out);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось получить сегменты рекламы", t);
        }
        return out;
    }

    private static void parseSegmentsInto(JSONArray arr, List<AdSegment> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            long start = item.optLong("start_ms", 0L);
            long end = item.optLong("end_ms", 0L);
            if (end <= start) continue;
            out.add(new AdSegment(
                    start,
                    end,
                    item.optString("ad_type", "sponsor"),
                    item.optString("brand", ""),
                    item.optString("summary", "")
            ));
        }
    }

    static ReportResult submitClipSync(
            String awemeId,
            String ignoredAuthorUid,
            long startMs,
            long endMs,
            long durationMs,
            byte[] clipBytes,
            String mimeType
    ) {
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return new ReportResult(false, "", false, null, "", "", "", null, "",
                    "Сервис проверки сейчас недоступен.");
        }
        if (awemeId == null || awemeId.trim().isEmpty()) {
            return new ReportResult(false, "", false, null, "", "", "", null, "",
                    "Не удалось определить номер ролика.");
        }

        try {
            JSONObject body = new JSONObject();
            body.put("aweme_id", awemeId.trim());
            body.put("start_ms", startMs);
            body.put("end_ms", endMs);
            body.put("duration_ms", Math.max(0L, durationMs));
            body.put("mime_type", (mimeType != null && !mimeType.isEmpty()) ? mimeType : "video/mp4");
            body.put("save_to_dataset", DriggyConfig.adDatasetContribute());
            String b64 = (clipBytes != null && clipBytes.length > 0)
                    ? Base64.encodeToString(clipBytes, Base64.NO_WRAP)
                    : "";
            body.put("video_base64", b64);

            byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
            BadgeSyncClient.HttpResult res = BadgeSyncClient.executePostWithFailover(
                    AppContext.get(),
                    "/v1/ads/report",
                    payloadBytes,
                    null,
                    12000,
                    70000
            );
            int code = res.code;
            String respText = res.body;
            if (!res.is2xx()) {
                String msg = "Не удалось выполнить проверку, попробуйте позже";
                try {
                    JSONObject errJson = new JSONObject(respText);
                    if (errJson.has("error")) msg = errJson.optString("error", msg);
                } catch (Throwable ignored) {
                }
                return new ReportResult(false, "", false, null, "", "", "", null, "", msg);
            }

            JSONObject json = new JSONObject(respText);
            JSONObject ai = json.optJSONObject("ai");
            Boolean isAd = null;
            if (ai != null && ai.has("is_ad") && !ai.isNull("is_ad")) {
                isAd = Boolean.valueOf(ai.optBoolean("is_ad"));
            }
            Double conf = null;
            if (ai != null && ai.has("confidence") && !ai.isNull("confidence")) {
                double val = ai.optDouble("confidence", Double.NaN);
                if (!Double.isNaN(val)) conf = Double.valueOf(val);
            }
            return new ReportResult(
                    json.optBoolean("ok", true),
                    json.optString("sample_id", ""),
                    json.optBoolean("clip_saved", false),
                    isAd,
                    ai != null ? ai.optString("ad_type", "") : "",
                    ai != null ? ai.optString("brand", "") : "",
                    ai != null ? ai.optString("summary", "") : "",
                    conf,
                    json.optString("ai_error", ""),
                    ""
            );
        } catch (Throwable t) {
            Log.e(TAG, "Ошибка отправки рекламного фрагмента", t);
            return new ReportResult(false, "", false, null, "", "", "", null, "",
                    "Нет связи с сервером при отправке: " + t.getMessage());
        }
    }

    /**
     * Проверяет наличие оглавления у ролика строго локально по каталогу хешей
     * (обновление каталога не чаще раза в 30 минут с ETag, без отправки каждого открытого номера ролика).
     */
    static boolean isVideoInChaptersCatalogBlocking(Context context, String awemeId) {
        if (awemeId == null || awemeId.trim().isEmpty()) return false;
        String sha = sha256Hex(awemeId.trim());
        if (sha.isEmpty()) return false;

        Context appCtx = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext()
                : AppContext.get();
        ensureCatalogSyncedBlocking(appCtx);

        if ("prefix".equals(catalogMode)) {
            int pLen = Math.max(4, Math.min(5, catalogPrefixLen));
            String prefix = sha.length() >= pLen ? sha.substring(0, pLen) : sha;
            PrefixBucket bucket = PREFIX_BUCKETS.get(prefix);
            long now = System.currentTimeMillis();
            if (bucket == null || (now - bucket.fetchedAtMs) >= CHAPTERS_SYNC_MIN_INTERVAL_MS) {
                bucket = fetchChaptersPrefixBucketBlocking(appCtx, prefix, bucket);
                if (bucket != null) {
                    PREFIX_BUCKETS.put(prefix, bucket);
                }
            }
            return bucket != null && bucket.hashes.contains(sha);
        }
        return catalogHashes.contains(sha);
    }

    static void recordLocalChapterPresence(String awemeId) {
        if (awemeId == null || awemeId.trim().isEmpty()) return;
        String sha = sha256Hex(awemeId.trim());
        if (sha.isEmpty()) return;
        synchronized (CATALOG_LOCK) {
            Set<String> next = new HashSet<String>(catalogHashes);
            next.add(sha);
            catalogHashes = Collections.unmodifiableSet(next);
        }
    }

    private static void ensureCatalogSyncedBlocking(Context appCtx) {
        if (appCtx == null) return;
        synchronized (CATALOG_LOCK) {
            if (!catalogDiskLoaded) {
                catalogDiskLoaded = true;
                loadCatalogFromDiskLocked(appCtx);
            }
            SharedPreferences sp = DriggyConfig.prefs();
            long now = System.currentTimeMillis();
            long lastMs = sp != null ? sp.getLong(KEY_CHAPTERS_CAT_LAST_MS, 0L) : 0L;
            if (lastMs > 0L && (now - lastMs) < CHAPTERS_SYNC_MIN_INTERVAL_MS) {
                return;
            }
            if (DriggyConfig.apiBaseUrls().isEmpty()) {
                return;
            }
            String prevEtag = sp != null ? sp.getString(KEY_CHAPTERS_CAT_ETAG, "") : "";
            try {
                BadgeSyncClient.HttpResult res = BadgeSyncClient.executeGetWithFailover(
                        appCtx,
                        "/v1/videos/chapters/catalog",
                        prevEtag,
                        null,
                        6000,
                        9000
                );
                if (sp != null) {
                    sp.edit().putLong(KEY_CHAPTERS_CAT_LAST_MS, System.currentTimeMillis()).apply();
                }
                if (res.code == 304) {
                    return;
                }
                if (res.is2xx() && !res.body.isEmpty() && res.body.trim().startsWith("{")) {
                    parseAndApplyCatalogJsonLocked(res.body);
                    saveCatalogToDiskLocked(appCtx, res.body);
                    if (sp != null && res.etag != null && !res.etag.trim().isEmpty()) {
                        sp.edit().putString(KEY_CHAPTERS_CAT_ETAG, res.etag.trim()).apply();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Не удалось обновить список оглавлений", t);
            }
        }
    }

    private static PrefixBucket fetchChaptersPrefixBucketBlocking(Context appCtx, String prefix, PrefixBucket existing) {
        if (appCtx == null || DriggyConfig.apiBaseUrls().isEmpty()) return existing;
        try {
            BadgeSyncClient.HttpResult res = BadgeSyncClient.executeGetWithFailover(
                    appCtx,
                    "/v1/videos/chapters/prefix?p=" + URLEncoder.encode(prefix, "UTF-8"),
                    existing != null ? existing.etag : null,
                    null,
                    6000,
                    9000
            );
            long now = System.currentTimeMillis();
            if (res.code == 304 && existing != null) {
                return new PrefixBucket(existing.etag, now, existing.hashes);
            }
            if (res.is2xx() && !res.body.isEmpty()) {
                JSONObject json = new JSONObject(res.body);
                Set<String> hashes = parseHashSet(json.optJSONArray("hashes"));
                return new PrefixBucket(res.etag, now, hashes);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось загрузить префикс оглавлений", t);
        }
        return existing;
    }

    private static void parseAndApplyCatalogJsonLocked(String rawJson) throws Exception {
        JSONObject json = new JSONObject(rawJson);
        String mode = json.optString("mode", "full").trim().toLowerCase(Locale.ROOT);
        int pLen = json.optInt("prefix_len", 4);
        catalogMode = "prefix".equals(mode) ? "prefix" : "full";
        catalogPrefixLen = Math.max(4, Math.min(5, pLen));
        catalogHashes = parseHashSet(json.optJSONArray("hashes"));
    }

    private static Set<String> parseHashSet(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptySet();
        Set<String> set = new HashSet<String>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String h = arr.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!h.isEmpty()) set.add(h);
        }
        return Collections.unmodifiableSet(set);
    }

    private static void loadCatalogFromDiskLocked(Context appCtx) {
        File file = new File(appCtx.getFilesDir(), CHAPTERS_CATALOG_FILE);
        if (!file.isFile()) return;
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) out.write(buf, 0, n);
            parseAndApplyCatalogJsonLocked(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static void saveCatalogToDiskLocked(Context appCtx, String body) {
        File target = new File(appCtx.getFilesDir(), CHAPTERS_CATALOG_FILE);
        File tmp = new File(appCtx.getFilesDir(), CHAPTERS_CATALOG_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(body.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Throwable ignored) {
            return;
        }
        if (target.exists()) target.delete();
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(target);
    }

    private static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static ChaptersResult fetchChaptersSync(String awemeId) {
        if (awemeId == null || awemeId.trim().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Не указан номер ролика");
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Сервис временно недоступен");
        }
        try {
            String q = URLEncoder.encode(awemeId.trim(), "UTF-8");
            BadgeSyncClient.HttpResult res = BadgeSyncClient.executeGetWithFailover(
                    AppContext.get(),
                    "/v1/videos/chapters?aweme_id=" + q,
                    null,
                    null,
                    6000,
                    9000
            );
            int code = res.code;
            if (res.is2xx() && !res.body.isEmpty()) {
                JSONObject json = new JSONObject(res.body);
                List<VideoChapter> chapters = parseChaptersArray(json.optJSONArray("chapters"));
                return new ChaptersResult(true, code, chapters, json.optString("model", ""), "");
            }
            return new ChaptersResult(false, code, Collections.<VideoChapter>emptyList(), "", "Не удалось загрузить части");
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка загрузки частей видео", t);
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Нет связи при загрузке частей");
        }
    }

    static ChaptersResult generateChaptersSync(
            String uid,
            String awemeId,
            long durationMs,
            String caption,
            List<FrameSample> frames
    ) {
        if (uid == null || uid.trim().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Требуется номер аккаунта тестера");
        }
        if (awemeId == null || awemeId.trim().isEmpty() || frames == null || frames.isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Не удалось подготовить кадры ролика");
        }
        try {
            JSONObject body = new JSONObject();
            body.put("uid", uid.trim());
            body.put("aweme_id", awemeId.trim());
            body.put("duration_ms", Math.max(1000L, durationMs));
            body.put("caption", caption != null ? caption.trim() : "");
            JSONArray frameArr = new JSONArray();
            for (FrameSample fs : frames) {
                if (fs == null || fs.jpegBase64 == null || fs.jpegBase64.isEmpty()) continue;
                JSONObject fObj = new JSONObject();
                fObj.put("ts_ms", Math.max(0L, fs.tsMs));
                fObj.put("image_base64", fs.jpegBase64);
                frameArr.put(fObj);
            }
            body.put("frames", frameArr);
            ChaptersResult res = postChaptersJson(body);
            if (res.ok && !res.chapters.isEmpty()) {
                recordLocalChapterPresence(awemeId);
            }
            return res;
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка подготовки кадров для ИИ-глав", t);
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Не удалось подготовить данные");
        }
    }

    static ChaptersResult saveChaptersSync(
            String uid,
            String awemeId,
            long durationMs,
            List<VideoChapter> chapters
    ) {
        if (uid == null || uid.trim().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Требуется номер аккаунта тестера");
        }
        if (awemeId == null || awemeId.trim().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Не указан номер ролика");
        }
        try {
            JSONObject body = new JSONObject();
            body.put("uid", uid.trim());
            body.put("aweme_id", awemeId.trim());
            body.put("duration_ms", Math.max(1000L, durationMs));
            body.put("mode", "save");
            JSONArray arr = new JSONArray();
            if (chapters != null) {
                for (VideoChapter ch : chapters) {
                    if (ch == null || ch.title == null || ch.title.trim().isEmpty()) continue;
                    JSONObject item = new JSONObject();
                    item.put("start_ms", Math.max(0L, ch.startMs));
                    item.put("end_ms", Math.max(ch.startMs + 500L, ch.endMs));
                    item.put("title", ch.title.trim());
                    arr.put(item);
                }
            }
            body.put("chapters", arr);
            ChaptersResult res = postChaptersJson(body);
            if (res.ok && !res.chapters.isEmpty()) {
                recordLocalChapterPresence(awemeId);
            }
            return res;
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка сохранения частей видео", t);
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Не удалось сохранить изменения");
        }
    }

    private static ChaptersResult postChaptersJson(JSONObject body) {
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Сервер недоступен");
        }
        try {
            byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
            BadgeSyncClient.HttpResult res = BadgeSyncClient.executePostWithFailover(
                    AppContext.get(),
                    "/v1/videos/chapters",
                    payloadBytes,
                    null,
                    8000,
                    28000
            );
            int code = res.code;
            String respText = res.body;
            if (res.is2xx()) {
                JSONObject json = new JSONObject(respText);
                List<VideoChapter> chapters = parseChaptersArray(json.optJSONArray("chapters"));
                return new ChaptersResult(true, code, chapters, json.optString("model", ""), "");
            }
            String err = "Сервис временно недоступен";
            try {
                JSONObject errObj = new JSONObject(respText);
                if (errObj.has("error")) err = errObj.optString("error", err);
            } catch (Throwable ignored) {
            }
            return new ChaptersResult(false, code, Collections.<VideoChapter>emptyList(), "", err);
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка запроса ИИ-глав", t);
            return new ChaptersResult(false, 0, Collections.<VideoChapter>emptyList(), "", "Нет связи с сервером — проверьте интернет");
        }
    }

    private static List<VideoChapter> parseChaptersArray(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<VideoChapter> out = new ArrayList<VideoChapter>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            long start = Math.max(0L, obj.optLong("start_ms", 0L));
            long end = Math.max(start + 500L, obj.optLong("end_ms", start + 1000L));
            String title = obj.optString("title", "").trim();
            if (!title.isEmpty()) {
                out.add(new VideoChapter(start, end, title));
            }
        }
        return out;
    }

    static VoiceTranscribeResult transcribeAudioSync(byte[] audioBytes, String mimeType, String lang) {
        if (audioBytes == null || audioBytes.length < 128) {
            return new VoiceTranscribeResult(false, "", "", "Аудиозапись слишком короткая");
        }
        if (DriggyConfig.apiBaseUrls().isEmpty()) {
            return new VoiceTranscribeResult(false, "", "", "Сервер голосового поиска недоступен");
        }
        try {
            JSONObject body = new JSONObject();
            body.put("audio_base64", Base64.encodeToString(audioBytes, Base64.NO_WRAP));
            body.put("mime_type", (mimeType != null && !mimeType.isEmpty()) ? mimeType : "audio/mp4");
            body.put("lang", (lang != null && !lang.isEmpty()) ? lang : "ru-RU");
            byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);

            BadgeSyncClient.HttpResult res = BadgeSyncClient.executePostWithFailover(
                    AppContext.get(),
                    "/v1/voice/transcribe",
                    payloadBytes,
                    null,
                    8000,
                    24000
            );
            int code = res.code;
            String respText = res.body;
            if (res.is2xx()) {
                JSONObject json = new JSONObject(respText);
                return new VoiceTranscribeResult(
                        json.optBoolean("ok", true),
                        json.optString("query", "").trim(),
                        json.optString("model", ""),
                        ""
                );
            }
            String err = "Сервис распознавания временно недоступен";
            try {
                JSONObject errObj = new JSONObject(respText);
                if (errObj.has("error")) err = errObj.optString("error", err);
            } catch (Throwable ignored) {
            }
            return new VoiceTranscribeResult(false, "", "", err);
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка распознавания голосового поиска", t);
            return new VoiceTranscribeResult(false, "", "", "Нет связи с сервером при распознавании речи");
        }
    }
}
