/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Клиент взаимодействия с Neon Function API для обучения ИИ-разметки рекламных вставок.
 * Ключ Gemini (AI_API_KEY) и строка подключения к Neon хранятся строго на сервере.
 */
final class AdAiClient {

    private static final String TAG = "DriggyAdAI";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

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
        String baseUrl = DriggyConfig.backendBaseUrl();
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            return Collections.emptyList();
        }
        List<AdSegment> out = new ArrayList<AdSegment>();
        HttpURLConnection conn = null;
        try {
            String q = URLEncoder.encode(awemeId.trim(), "UTF-8");
            conn = BadgeSyncClient.openDirectConnection(
                    AppContext.get(),
                    baseUrl + "/v1/ads/segments?aweme_id=" + q
            );
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                JSONObject json = new JSONObject(readUtf8(conn.getInputStream()));
                parseSegmentsInto(json.optJSONArray("segments"), out);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось получить сегменты рекламы", t);
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
    }

    static List<AdSegment> autoAnalyzeFramesSync(
            String awemeId,
            String authorUid,
            long durationMs,
            String caption,
            List<FrameSample> frames
    ) {
        if (awemeId == null || awemeId.trim().isEmpty() || frames == null || frames.isEmpty()) {
            return Collections.emptyList();
        }
        String baseUrl = DriggyConfig.backendBaseUrl();
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            return Collections.emptyList();
        }
        List<AdSegment> out = new ArrayList<AdSegment>();
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("aweme_id", awemeId.trim());
            body.put("author_uid", authorUid != null ? authorUid.trim() : "");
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
            if (frameArr.length() == 0) return Collections.emptyList();
            body.put("frames", frameArr);

            byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn = BadgeSyncClient.openDirectConnection(
                    AppContext.get(),
                    baseUrl + "/v1/ads/auto-analyze"
            );
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setFixedLengthStreamingMode(payloadBytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payloadBytes);
                os.flush();
            }

            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                JSONObject json = new JSONObject(readUtf8(conn.getInputStream()));
                parseSegmentsInto(json.optJSONArray("segments"), out);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось выполнить авто-ИИ анализ рекламы", t);
        } finally {
            if (conn != null) conn.disconnect();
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
            String authorUid,
            long startMs,
            long endMs,
            long durationMs,
            byte[] clipBytes,
            String mimeType
    ) {
        String baseUrl = DriggyConfig.backendBaseUrl();
        if (baseUrl.isEmpty() || !baseUrl.startsWith("https://")) {
            return new ReportResult(false, "", false, null, "", "", "", null, "",
                    "Сервер разметки рекламы не настроен.");
        }
        if (awemeId == null || awemeId.trim().isEmpty()) {
            return new ReportResult(false, "", false, null, "", "", "", null, "",
                    "Не удалось определить ID видео (aweme_id).");
        }

        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("aweme_id", awemeId.trim());
            body.put("author_uid", authorUid != null ? authorUid.trim() : "");
            body.put("start_ms", startMs);
            body.put("end_ms", endMs);
            body.put("duration_ms", Math.max(0L, durationMs));
            body.put("mime_type", (mimeType != null && !mimeType.isEmpty()) ? mimeType : "video/mp4");
            String b64 = (clipBytes != null && clipBytes.length > 0)
                    ? Base64.encodeToString(clipBytes, Base64.NO_WRAP)
                    : "";
            body.put("video_base64", b64);

            byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn = BadgeSyncClient.openDirectConnection(
                    AppContext.get(),
                    baseUrl + "/v1/ads/report"
            );
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(70000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setFixedLengthStreamingMode(payloadBytes.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payloadBytes);
                os.flush();
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String respText = readUtf8(stream);
            if (code < 200 || code >= 300) {
                String msg = "Сервер ответил ошибкой HTTP " + code;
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
                    "Ошибка сети при отправке: " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readUtf8(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
