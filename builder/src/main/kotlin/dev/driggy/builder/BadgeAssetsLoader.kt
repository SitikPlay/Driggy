/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.builder

import org.json.JSONObject
import java.io.File

/**
 * Упаковывает локальную конфигурацию значков (`config/badges.json` и PNG-иконки)
 * внутрь APK в каталог `assets/` без обращения в сеть.
 */
object BadgeAssetsLoader {

    fun loadExtraAssets(
        badgesJsonFile: File?,
        iconsDir: File?,
    ): Pair<Map<String, ByteArray>, Int> {
        if (badgesJsonFile == null || !badgesJsonFile.isFile) {
            return emptyMap<String, ByteArray>() to 0
        }
        val jsonText = badgesJsonFile.readText(Charsets.UTF_8)
        val root = JSONObject(jsonText)
        val badges = root.optJSONArray("badges")
        val badgeCount = badges?.length() ?: 0

        val out = LinkedHashMap<String, ByteArray>()
        out["assets/driggy_badges.json"] = jsonText.toByteArray(Charsets.UTF_8)

        if (iconsDir != null && iconsDir.isDirectory) {
            iconsDir.listFiles { f -> f.isFile && f.name.endsWith(".png", ignoreCase = true) }
                ?.sortedBy { it.name }
                ?.forEach { png ->
                    out["assets/driggy_badges/${png.name}"] = png.readBytes()
                }
        }
        return out to badgeCount
    }
}
