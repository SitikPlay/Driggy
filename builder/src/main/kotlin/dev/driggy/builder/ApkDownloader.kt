/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Загрузчик использует каталог APK проекта MargyT (https://git.narez.xyz/narezany/MargyT)
 * только при явном выборе пользователем этого источника.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.builder

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * Загрузчик официального APK TikTok из каталога проекта MargyT (с кэшем и докачкой на ПК).
 */
object ApkDownloader {

    const val MARGYT_CATALOG_URL =
        "https://git.narez.xyz/narezany/MargyT/raw/branch/main/patcher/catalog.json"

    const val APKMIRROR_TIKTOK_URL =
        "https://www.apkmirror.com/apk/tiktok-pte-ltd/tik-tok-including-musical-ly/"

    private const val USER_AGENT = "MargyPatcher"

    data class CatalogApkEntry(
        val versionName: String,
        val sourceUrl: String,
        val expectedSize: Long,
    )

    class BlockedByServerException(message: String) : IOException(message)

    fun fetchLatestFromMargyT(
        destDir: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long, status: String) -> Unit = { _, _, _ -> },
    ): File {
        onProgress(0L, 0L, "Запрос каталога с сервера MargyT...")
        val catalogJson = downloadTextOrThrow(MARGYT_CATALOG_URL)
        val entry = parseLatestTikTokSource(catalogJson)

        val outFile = File(destDir, "downloaded-tiktok.apk")
        val partFile = File(destDir, "downloaded-tiktok.apk.part")
        val metaFile = File(destDir, "downloaded-tiktok.meta")
        destDir.mkdirs()

        if (outFile.isFile && entry.expectedSize > 0L && outFile.length() == entry.expectedSize &&
            (!metaFile.isFile || metaFile.readText().trim() == entry.sourceUrl)
        ) {
            if (partFile.exists()) partFile.delete()
            if (!metaFile.isFile) metaFile.writeText(entry.sourceUrl)
            onProgress(entry.expectedSize, entry.expectedSize, "Найден кэшированный ${entry.versionName}")
            return outFile
        }

        if (metaFile.isFile && metaFile.readText().trim() != entry.sourceUrl) {
            partFile.delete()
        }

        onProgress(0L, entry.expectedSize, "Скачивание ${entry.versionName}...")
        downloadFileWithResume(
            url = entry.sourceUrl,
            partFile = partFile,
            destFile = outFile,
            expectedSize = entry.expectedSize,
        ) { done, total ->
            onProgress(done, total, "Скачивание ${entry.versionName}...")
        }
        metaFile.writeText(entry.sourceUrl)
        return outFile
    }

    internal fun parseLatestTikTokSource(rawJson: String): CatalogApkEntry {
        val trimmed = rawJson.trimStart()
        if (looksLikeCloudflareOrHtml(trimmed)) {
            throw BlockedByServerException(
                "Сервер MargyT вернул HTML вместо JSON (вероятно, Cloudflare). " +
                    "Скачайте официальный APK вручную с APKMirror и передайте через --input <путь>.",
            )
        }

        val root = JSONObject(rawJson)
        val mods = root.optJSONArray("mods")
            ?: throw IOException("Некорректный формат catalog.json (отсутствует mods).")

        for (i in 0 until mods.length()) {
            val mod = mods.getJSONObject(i)
            if (mod.optString("id") == "margyt") {
                val releases = mod.optJSONArray("releases") ?: continue
                for (r in 0 until releases.length()) {
                    val rel = releases.getJSONObject(r)
                    if (rel.optBoolean("beta", false)) continue
                    val base = rel.optJSONObject("base") ?: continue
                    val sources = base.optJSONArray("sources") ?: continue
                    if (sources.length() == 0) continue
                    val url = sources.getJSONObject(0).optString("url")
                    if (url.isNotEmpty()) {
                        return CatalogApkEntry(
                            versionName = base.optString("name", "TikTok"),
                            sourceUrl = url,
                            expectedSize = base.optLong("size", 0L),
                        )
                    }
                }
            }
        }
        throw IOException("В каталоге MargyT не найдена ссылка на официальный APK TikTok.")
    }

    private fun downloadTextOrThrow(address: String): String {
        val conn = openConnection(address)
        return try {
            val code = conn.responseCode
            checkHttpResponse(code, conn)
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (looksLikeCloudflareOrHtml(body)) {
                throw BlockedByServerException(
                    "Сервер закрыт защитой Cloudflare или требует авторизацию. Скачайте APK вручную через --input.",
                )
            }
            body
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFileWithResume(
        url: String,
        partFile: File,
        destFile: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        var have = if (partFile.isFile) partFile.length() else 0L
        if (expectedSize > 0 && have > expectedSize) {
            partFile.delete()
            have = 0L
        }
        var target = expectedSize
        var tries = 0

        while (true) {
            if (target > 0 && have == target) break
            var conn: HttpURLConnection? = null
            try {
                conn = openConnection(url, have)
                val code = conn.responseCode
                if (code == 416 && have > 0) break
                checkHttpResponse(code, conn)

                val contentType = conn.contentType.orEmpty()
                if (contentType.contains("text/html", ignoreCase = true)) {
                    throw BlockedByServerException(
                        "Вместо APK сервер вернул HTML (HTTP $code). Передайте локальный APK через --input.",
                    )
                }

                if (code == 200 && have > 0) {
                    partFile.delete()
                    have = 0L
                }
                val contentLength = conn.contentLengthLong
                if (target <= 0 && contentLength > 0) {
                    target = have + contentLength
                }

                RandomAccessFile(partFile, "rw").use { out ->
                    out.seek(have)
                    val buffer = ByteArray(1 shl 16)
                    var lastReport = have
                    conn.inputStream.use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            have += read
                            if (have - lastReport >= 4 * 1024 * 1024) {
                                lastReport = have
                                onProgress(have, target)
                            }
                        }
                    }
                }
                onProgress(have, target)
                if (target <= 0 || have >= target) break
                throw IOException("Соединение оборвалось раньше конца файла.")
            } catch (blocked: BlockedByServerException) {
                throw blocked
            } catch (err: IOException) {
                if (++tries > 4) throw err
                Thread.sleep(1500L * tries)
            } finally {
                conn?.disconnect()
            }
        }

        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            throw IOException("Не удалось сохранить скачанный APK на диск.")
        }
    }

    private fun openConnection(address: String, rangeStart: Long = 0L): HttpURLConnection {
        val conn = URL(address).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (rangeStart > 0L) {
            conn.setRequestProperty("Range", "bytes=$rangeStart-")
        }
        return conn
    }

    private fun checkHttpResponse(code: Int, conn: HttpURLConnection) {
        if (code == 403 || code == 401 || code == 503 || code == 429) {
            val serverHeader = conn.getHeaderField("Server").orEmpty()
            val cfMitigated = conn.getHeaderField("cf-mitigated").orEmpty()
            val reason = if (serverHeader.contains("cloudflare", ignoreCase = true) || cfMitigated.isNotEmpty()) {
                "Cloudflare (HTTP $code)"
            } else {
                "HTTP $code"
            }
            throw BlockedByServerException(
                "Сервер MargyT отказал в доступе ($reason). Скачайте APK с APKMirror и передайте через --input.",
            )
        }
        if (code !in 200..299) {
            throw IOException("Сервер вернул код HTTP $code.")
        }
    }

    private fun looksLikeCloudflareOrHtml(text: String): Boolean {
        val lower = text.take(512).lowercase()
        return lower.startsWith("<!doctype html") ||
            lower.startsWith("<html") ||
            lower.contains("just a moment") ||
            lower.contains("cf-browser-verification") ||
            lower.contains("attention required")
    }
}
