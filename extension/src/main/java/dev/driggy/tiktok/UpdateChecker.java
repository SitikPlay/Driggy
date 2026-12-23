/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Проверка обновлений Driggy через GitHub Releases (ручная в настройках и фоновая не чаще раза в сутки).
 * Работает только с публичным метаданными релизов без автоматического скачивания или установки APK.
 */
final class UpdateChecker {

    private static final String TAG = "DriggyUpdates";
    static final long AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean AUTO_IN_FLIGHT = new AtomicBoolean(false);
    private static volatile boolean autoCheckedThisSession = false;
    private static volatile String shownBannerTagThisSession = "";

    static final class Result {
        final boolean configured;
        final boolean ok;
        final boolean updateAvailable;
        final boolean skippedPrerelease;
        final String currentVersion;
        final String latestTag;
        final String releaseUrl;
        final String message;

        Result(
                boolean configured,
                boolean ok,
                boolean updateAvailable,
                boolean skippedPrerelease,
                String currentVersion,
                String latestTag,
                String releaseUrl,
                String message
        ) {
            this.configured = configured;
            this.ok = ok;
            this.updateAvailable = updateAvailable;
            this.skippedPrerelease = skippedPrerelease;
            this.currentVersion = currentVersion != null ? currentVersion : "";
            this.latestTag = latestTag != null ? latestTag : "";
            this.releaseUrl = releaseUrl != null ? releaseUrl : "";
            this.message = message != null ? message : "";
        }
    }

    interface Callback {
        void onResult(Result result);
    }

    private UpdateChecker() {}

    static boolean isRepoConfigured() {
        String repo = DriggyConfig.GITHUB_REPO;
        return repo != null
                && !repo.trim().isEmpty()
                && !"YOUR_USER/Driggy".equalsIgnoreCase(repo.trim())
                && repo.contains("/");
    }

    static String repositoryHtmlUrl() {
        if (!isRepoConfigured()) return "";
        return "https://github.com/" + DriggyConfig.GITHUB_REPO.trim();
    }

    static String effectiveCurrentVersion(Context ctx) {
        String built = DriggyConfig.DRIGGY_RELEASE_VERSION;
        String pkgVer = "";
        if (ctx != null) {
            try {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                if (pi != null && pi.versionName != null) {
                    pkgVer = pi.versionName.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        if (pkgVer.isEmpty()) return built;
        return compareVersions(pkgVer, built) > 0 ? pkgVer : built;
    }

    static boolean shouldAutoCheck(long nowMs, long lastAttemptMs) {
        if (lastAttemptMs <= 0L) return true;
        if (nowMs < lastAttemptMs) return false;
        return (nowMs - lastAttemptMs) >= AUTO_CHECK_INTERVAL_MS;
    }

    static boolean shouldNotifyAutoUpdate(String latestTag, String dismissedTag, String shownThisSessionTag) {
        if (latestTag == null || latestTag.trim().isEmpty()) return false;
        String cleanLatest = latestTag.trim();
        if (shownThisSessionTag != null && normalizeTagForMatch(shownThisSessionTag).equals(normalizeTagForMatch(cleanLatest))) {
            return false;
        }
        if (dismissedTag != null && !dismissedTag.trim().isEmpty()) {
            String cleanDismissed = dismissedTag.trim();
            if (normalizeTagForMatch(cleanDismissed).equals(normalizeTagForMatch(cleanLatest))) {
                return false;
            }
            if (compareVersions(cleanLatest, cleanDismissed) <= 0) {
                return false;
            }
        }
        return true;
    }

    static void markBannerShownInSession(String tag) {
        if (tag != null) shownBannerTagThisSession = tag.trim();
    }

    static void dismissUpdateForLater(String tag) {
        if (tag == null || tag.trim().isEmpty()) return;
        shownBannerTagThisSession = tag.trim();
        DriggyConfig.setUpdateDismissedTag(tag.trim());
    }

    static void maybeCheckInBackgroundAsync(final Context ctx, final Callback onNewUpdate) {
        if (ctx == null || !isRepoConfigured()) return;
        if (autoCheckedThisSession) return;
        long now = System.currentTimeMillis();
        if (!shouldAutoCheck(now, DriggyConfig.updateLastCheckMs())) return;
        if (!AUTO_IN_FLIGHT.compareAndSet(false, true)) return;

        autoCheckedThisSession = true;
        final String currentVer = effectiveCurrentVersion(ctx);
        DriggyConfig.setUpdateLastCheckMs(now);

        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Result res = executeReleaseFetch(currentVer);
                    if (res.ok && res.updateAvailable
                            && shouldNotifyAutoUpdate(res.latestTag, DriggyConfig.updateDismissedTag(), shownBannerTagThisSession)) {
                        if (onNewUpdate != null) onNewUpdate.onResult(res);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Фоновая проверка обновлений завершилась ошибкой", t);
                } finally {
                    AUTO_IN_FLIGHT.set(false);
                }
            }
        });
    }

    static void checkLatestAsync(final Context ctx, final Callback callback) {
        final String currentVer = effectiveCurrentVersion(ctx);
        checkLatestAsyncWithCurrent(currentVer, callback);
    }

    static void checkLatestAsync(final Callback callback) {
        checkLatestAsyncWithCurrent(DriggyConfig.DRIGGY_RELEASE_VERSION, callback);
    }

    private static void checkLatestAsyncWithCurrent(final String currentVer, final Callback callback) {
        if (!isRepoConfigured()) {
            if (callback != null) {
                callback.onResult(new Result(
                        false,
                        false,
                        false,
                        false,
                        currentVer,
                        "",
                        "",
                        "Репозиторий обновлений не настроен."
                ));
            }
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                Result res = executeReleaseFetch(currentVer);
                if (callback != null) callback.onResult(res);
            }
        });
    }

    private static Result executeReleaseFetch(String currentVer) {
        String repo = DriggyConfig.GITHUB_REPO.trim();
        HttpURLConnection conn = null;
        try {
            String apiUrl = "https://api.github.com/repos/" + repo + "/releases?per_page=10";
            conn = BadgeSyncClient.openDirectConnection(AppContext.get(), apiUrl);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            int code = conn.getResponseCode();
            String body = (code >= 200 && code < 400)
                    ? readUtf8(conn.getInputStream())
                    : readUtf8(conn.getErrorStream());
            return parseReleasesResponse(currentVer, code, body, repositoryHtmlUrl());
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка проверки обновлений", t);
            return new Result(true, false, false, false, currentVer, "", repositoryHtmlUrl(),
                    "Нет связи с GitHub Releases.");
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static Result parseReleasesResponse(String currentVersion, int httpCode, String body, String fallbackUrl) {
        String cur = currentVersion == null ? "" : currentVersion.trim();
        String baseHtml = fallbackUrl != null ? fallbackUrl : repositoryHtmlUrl();
        if (httpCode == 404) {
            return new Result(true, true, false, false, cur, "", baseHtml,
                    "Релизы в репозитории ещё не опубликованы.");
        }
        if (httpCode < 200 || httpCode >= 300) {
            return new Result(true, false, false, false, cur, "", baseHtml,
                    "Сервер обновлений вернул ошибку " + httpCode + ".");
        }
        if (body == null || body.trim().isEmpty()) {
            return new Result(true, false, false, false, cur, "", baseHtml,
                    "Сервер обновлений вернул пустой ответ.");
        }

        String trimmed = body.trim();
        try {
            List<JSONObject> items = new ArrayList<JSONObject>();
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj != null) items.add(obj);
                }
            } else if (trimmed.startsWith("{")) {
                items.add(new JSONObject(trimmed));
            } else {
                return new Result(true, false, false, false, cur, "", baseHtml,
                        "Некорректный ответ сервера обновлений.");
            }

            if (items.isEmpty()) {
                return new Result(true, true, false, false, cur, "", baseHtml,
                        "Релизы в репозитории ещё не опубликованы.");
            }

            boolean sawPrerelease = false;
            String bestTag = "";
            String bestUrl = baseHtml;

            for (JSONObject obj : items) {
                boolean isDraft = obj.optBoolean("draft", false);
                boolean isPre = obj.optBoolean("prerelease", false);
                String tag = obj.optString("tag_name", "").trim();
                if (tag.isEmpty()) {
                    tag = obj.optString("name", "").trim();
                }
                if (tag.isEmpty() || isDraft) continue;
                if (isPre || isPrereleaseTag(tag)) {
                    sawPrerelease = true;
                    continue;
                }
                if (parseVersionParts(tag).numbers.length == 0) {
                    continue;
                }
                if (bestTag.isEmpty() || compareVersions(tag, bestTag) > 0) {
                    bestTag = tag;
                    String u = obj.optString("html_url", "").trim();
                    if (u.startsWith("https://")) bestUrl = u;
                }
            }

            if (bestTag.isEmpty()) {
                String msg = sawPrerelease
                        ? "Доступны только предварительные релизы. Стабильных обновлений нет."
                        : "Стабильные релизы пока не опубликованы.";
                return new Result(true, true, false, sawPrerelease, cur, "", baseHtml, msg);
            }

            boolean newer = cur.isEmpty() || isVersionNewer(bestTag, cur);
            String msg = newer
                    ? ("Доступен релиз " + bestTag + " (у вас " + (cur.isEmpty() ? "неизвестно" : cur) + ").")
                    : ("У вас установлена актуальная версия (" + cur + ").");
            return new Result(true, true, newer, sawPrerelease, cur, bestTag, bestUrl, msg);
        } catch (Throwable t) {
            return new Result(true, false, false, false, cur, "", baseHtml,
                    "Не удалось разобрать список релизов.");
        }
    }

    static boolean isVersionNewer(String candidateTag, String currentVersion) {
        if (candidateTag == null || candidateTag.trim().isEmpty()) return false;
        if (isPrereleaseTag(candidateTag)) return false;
        if (currentVersion == null || currentVersion.trim().isEmpty()) return true;
        return compareVersions(candidateTag, currentVersion) > 0;
    }

    static boolean isPrereleaseTag(String tag) {
        if (tag == null) return false;
        String t = tag.trim().toLowerCase(Locale.ROOT);
        int dash = t.indexOf('-');
        if (dash >= 0 && dash < t.length() - 1) return true;
        return t.contains("alpha") || t.contains("beta") || t.contains("rc")
                || t.contains("pre") || t.contains("preview") || t.contains("dev")
                || t.contains("snapshot");
    }

    static int compareVersions(String a, String b) {
        VersionParts pa = parseVersionParts(a);
        VersionParts pb = parseVersionParts(b);
        int max = Math.max(pa.numbers.length, pb.numbers.length);
        for (int i = 0; i < max; i++) {
            int va = i < pa.numbers.length ? pa.numbers[i] : 0;
            int vb = i < pb.numbers.length ? pb.numbers[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        // Стабильная версия старше любой предрелизной с тем же номером (1.0.0 > 1.0.0-beta.1)
        if (pa.prerelease.isEmpty() && !pb.prerelease.isEmpty()) return 1;
        if (!pa.prerelease.isEmpty() && pb.prerelease.isEmpty()) return -1;
        if (pa.prerelease.isEmpty() && pb.prerelease.isEmpty()) return 0;
        return comparePrereleaseIdentifiers(pa.prerelease, pb.prerelease);
    }

    private static int comparePrereleaseIdentifiers(String a, String b) {
        String[] pa = a.split("[._-]");
        String[] pb = b.split("[._-]");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            if (i >= pa.length) return -1;
            if (i >= pb.length) return 1;
            String sa = pa[i];
            String sb = pb[i];
            Integer ia = tryParseUnsignedInt(sa);
            Integer ib = tryParseUnsignedInt(sb);
            if (ia != null && ib != null) {
                int cmp = Integer.compare(ia.intValue(), ib.intValue());
                if (cmp != 0) return cmp;
            } else if (ia != null) {
                return -1;
            } else if (ib != null) {
                return 1;
            } else {
                int cmp = sa.compareToIgnoreCase(sb);
                if (cmp != 0) return cmp;
            }
        }
        return 0;
    }

    private static final class VersionParts {
        final int[] numbers;
        final String prerelease;

        VersionParts(int[] numbers, String prerelease) {
            this.numbers = numbers;
            this.prerelease = prerelease;
        }
    }

    private static VersionParts parseVersionParts(String raw) {
        if (raw == null) return new VersionParts(new int[0], "");
        String s = raw.trim();
        if ((s.startsWith("v") || s.startsWith("V")) && s.length() > 1 && Character.isDigit(s.charAt(1))) {
            s = s.substring(1);
        }
        int plusIdx = s.indexOf('+');
        if (plusIdx >= 0) s = s.substring(0, plusIdx);

        String core = s;
        String pre = "";
        int dashIdx = s.indexOf('-');
        if (dashIdx >= 0) {
            core = s.substring(0, dashIdx);
            pre = s.substring(dashIdx + 1).trim();
        }
        String[] tokens = core.split("[^0-9]+");
        List<Integer> nums = new ArrayList<Integer>(4);
        for (String tok : tokens) {
            if (tok == null || tok.isEmpty()) continue;
            try {
                nums.add(Integer.valueOf(Integer.parseInt(tok)));
            } catch (NumberFormatException ignored) {
            }
        }
        int[] arr = new int[nums.size()];
        for (int i = 0; i < nums.size(); i++) arr[i] = nums.get(i).intValue();
        return new VersionParts(arr, pre);
    }

    private static Integer tryParseUnsignedInt(String s) {
        if (s == null || s.isEmpty()) return null;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(s));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String normalizeTagForMatch(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("v") && s.length() > 1 && Character.isDigit(s.charAt(1))) {
            s = s.substring(1);
        }
        return s;
    }

    private static String readUtf8(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), "UTF-8");
    }
}
