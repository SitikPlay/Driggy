/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Реестр патчей написан независимо в рамках проекта Driggy (GPL-3.0-or-later).
 * Ряд входящих патчей использует точки перехвата из MargyT (см. NOTICE.md).
 */
package dev.driggy.patches

import dev.driggy.core.BytecodePatch

/**
 * Реестр всех байткод-патчей Driggy.
 */
object DriggyPatches {

    val all: List<BytecodePatch> = listOf(
        SpoofRegionPatch,
        GoogleAuthFallbackPatch,
        AccentColorPatch,
        DownloadNoWatermarkPatch,
        FeedFilterPatch,
        PlayerEnhancementsPatch,
        PrivacyAndCommentsPatch,
        BadgesPatch,
        ShareAdPatch,
        ComposeSettingsRowPatch,
        LoadingShapesPatch,
        VoiceSearchPatch,
        StreaksPatch,
    )

    fun byIds(disabledIds: Set<String> = emptySet()): List<BytecodePatch> =
        all.filter { it.id !in disabledIds }
}
