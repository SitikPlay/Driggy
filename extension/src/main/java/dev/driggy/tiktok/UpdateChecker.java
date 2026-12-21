/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Необязательная ручная проверка обновлений патчей Driggy через GitHub Releases.
 * Обращается к GitHub API только тогда, когда {@link DriggyConfig#GITHUB_REPO}
 * изменён с заглушки {@code YOUR_USER/Driggy} на реальный репозиторий.
 */
final class UpdateChecker {

    private static final String TAG = "DriggyUpdates";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    static final class Result {
        final boolean configured;
        final boolean ok;
        final String latestTag;
        final String releaseUrl;
        final String message;

        Result(boolean configured, boolean ok, String latestTag, String releaseUrl, String message) {
            this.configured = configured;
            this.ok = ok;
            this.latestTag = latestTag;
            this.releaseUrl = releaseUrl;
            this.message = message;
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

    static void checkLatestAsync(final Callback callback) {
        if (!isRepoConfigured()) {
            if (callback != null) {
                callback.onResult(new Result(
                        false,
                        false,
                        "",
                        "",
                        "Репозиторий обновлений не настроен (GITHUB_REPO = YOUR_USER/Driggy)."
                ));
            }
            return;
        }
        final String repo = DriggyConfig.GITHUB_REPO.trim();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                Result res;
                try {
                    String apiUrl = "https://api.github.com/repos/" + repo + "/releases/latest";
                    HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                    int code = conn.getResponseCode();
                    if (code >= 200 && code < 300) {
                        String body = readUtf8(conn.getInputStream());
                        JSONObject json = new JSONObject(body);
                        String tag = json.optString("tag_name", "").trim();
                        String htmlUrl = json.optString("html_url", repositoryHtmlUrl()).trim();
                        res = new Result(
                                true,
                                true,
                                tag,
                                htmlUrl,
                                tag.isEmpty() ? "Релизов пока нет" : "Актуальный релиз: " + tag
                        );
                    } else if (code == 404) {
                        res = new Result(true, true, "", repositoryHtmlUrl(), "Релизы в репозитории ещё не опубликованы.");
                    } else {
                        res = new Result(true, false, "", repositoryHtmlUrl(), "Сервер обновлений вернул ошибку " + code);
                    }
                    conn.disconnect();
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка проверки обновлений", t);
                    res = new Result(true, false, "", repositoryHtmlUrl(), "Нет связи с GitHub Releases.");
                }
                if (callback != null) callback.onResult(res);
            }
        });
    }

    private static String readUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
