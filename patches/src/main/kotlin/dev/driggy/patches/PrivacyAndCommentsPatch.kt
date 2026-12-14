/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Точки перехвата буфера обмена и BaseCommentCell опираются на MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany); переписано на Kotlin/dexlib2
 * без обращения к сети и без сторонних серверов.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Приватность и удобство работы с комментариями:
 * - Очистка длинных ссылок TikTok в буфере обмена (`ClipboardManager.setPrimaryClip`)
 * - Длинное нажатие на ячейку комментария (`BaseCommentCell`) для копирования текста.
 */
object PrivacyAndCommentsPatch : BytecodePatch {

    private const val CLIPBOARD = "Landroid/content/ClipboardManager;"
    private const val CLIP_DATA = "Landroid/content/ClipData;"
    private const val VIEW = "Landroid/view/View;"
    private const val LONG_CLICK = "Landroid/view/View\$OnLongClickListener;"
    private const val BASE_COMMENT_CELL = "Lcom/ss/android/ugc/aweme/commentv2/commentlist/powercell/BaseCommentCell;"
    private const val HOOK = "Ldev/driggy/tiktok/PrivacyHook;"

    private val clipRules = listOf(
        PatchHelpers.CallRedirect(
            owner = CLIPBOARD,
            methodName = "setPrimaryClip",
            origParams = listOf(CLIP_DATA),
            returnType = "V",
            targetOwner = HOOK,
            targetName = "setPrimaryClip",
            targetParams = listOf(CLIPBOARD, CLIP_DATA),
            required = true,
        ),
    )

    private val commentRules = listOf(
        PatchHelpers.CallRedirect(
            owner = VIEW,
            methodName = "setOnLongClickListener",
            origParams = listOf(LONG_CLICK),
            returnType = "V",
            targetOwner = HOOK,
            targetName = "setCommentLongClickListener",
            targetParams = listOf(VIEW, LONG_CLICK),
            definingClassFilter = BASE_COMMENT_CELL,
        ),
    )

    private val clipOwners = setOf(CLIPBOARD)
    private val commentOwners = setOf(VIEW)

    private val fpClipboard = Fingerprint(
        name = "ClipboardSetPrimaryClip",
        description = "Вызовы ClipboardManager.setPrimaryClip(ClipData)",
        required = true,
    )

    override val id: String = "privacy-and-comments"
    override val name: String = "Очистка ссылок и копирование комментариев"
    override val description: String =
        "Удаляет параметры слежения из копируемых ссылок TikTok локально и добавляет окно копирования текста комментариев."
    override val fingerprints: List<Fingerprint> = listOf(fpClipboard)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val clipHits = AtomicInteger(0)
        val commentHits = AtomicInteger(0)

        context.forEachDex(parallelism = 4) { entry ->
            val hasClip = entry.containsAnyAscii(listOf("ClipboardManager", "setPrimaryClip"))
            val hasComment = entry.containsAnyAscii(listOf("BaseCommentCell"))
            if (!hasClip && !hasComment) return@forEachDex true

            if (hasClip) {
                val localMap = HashMap<String, Int>()
                val (_, rep) = PatchHelpers.rewriteSimpleCallRedirects(
                    entry = entry,
                    rules = clipRules,
                    exactOwners = clipOwners,
                    localHits = localMap,
                )
                clipHits.addAndGet(rep)
            }
            if (hasComment) {
                val localMap = HashMap<String, Int>()
                val (_, rep) = PatchHelpers.rewriteSimpleCallRedirects(
                    entry = entry,
                    rules = commentRules,
                    exactOwners = commentOwners,
                    localHits = localMap,
                )
                commentHits.addAndGet(rep)
            }
            true
        }

        val clips = clipHits.get()
        val comments = commentHits.get()
        if (clips == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = comments,
                details = "Не найдены вызовы ClipboardManager.setPrimaryClip",
                missingFingerprints = listOf(fpClipboard.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = clips + comments,
            details = "Буфер обмена=$clips, комментарии=$comments",
        )
    }
}
