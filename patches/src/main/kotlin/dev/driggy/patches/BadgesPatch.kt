/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Реализация на Kotlin/dexlib2; набор целевых сигнатур никнеймов/TextView соответствует
 * методам перехвата из проекта MargyT (https://git.narez.xyz/narezany/MargyT, @narezany).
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
 * Локальные значки рядом с никами пользователей в ленте, профиле, комментариях и чатах.
 */
object BadgesPatch : BytecodePatch {

    private const val USER = "Lcom/ss/android/ugc/aweme/profile/model/User;"
    private const val PROFILE_USER = "Lcom/ss/android/ugc/profile/platform/base/data/UserProfileInfo;"
    private const val IM_USER = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;"
    private const val IM_CONTACT = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMContact;"
    private const val BASE_CONTACT = "Lcom/ss/android/ugc/aweme/im/common/model/BaseContact;"
    private const val TEXT_VIEW = "Landroid/widget/TextView;"
    private const val TUX_TEXT = "Lcom/bytedance/tux/input/TuxTextView;"
    private const val BUFFER_TYPE = "Landroid/widget/TextView\$BufferType;"
    private const val CHAR_SEQ = "Ljava/lang/CharSequence;"
    private const val STRING = "Ljava/lang/String;"
    private const val OBJECT = "Ljava/lang/Object;"
    private const val HOOK = "Ldev/driggy/tiktok/BadgeHook;"

    private val redirects = listOf(
        PatchHelpers.CallRedirect(USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(USER), required = true),
        PatchHelpers.CallRedirect(PROFILE_USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(PROFILE_USER)),
        PatchHelpers.CallRedirect(IM_USER, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_CONTACT, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(BASE_CONTACT, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ), required = true),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
    )

    private val exactOwners = setOf(USER, PROFILE_USER, IM_USER, IM_CONTACT, BASE_CONTACT, TEXT_VIEW, TUX_TEXT)
    private val markers = listOf("getNickname", "getDisplayName", "getNickName", "TextView", "TuxTextView")

    private val fpBadges = Fingerprint(
        name = "UserNicknameAndTextViewSetText",
        description = "Вызовы User.getNickname и TextView/TuxTextView.setText",
        required = true,
    )

    override val id: String = "badges"
    override val name: String = "Локальные значки профилей"
    override val description: String =
        "Отображает настраиваемые значки из assets/driggy_badges.json рядом с никами пользователей."
    override val fingerprints: List<Fingerprint> = listOf(fpBadges)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val total = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()

        context.forEachDex(quickByteMarkers = markers, parallelism = 4) { entry ->
            val localMap = HashMap<String, Int>()
            val (_, rep) = PatchHelpers.rewriteSimpleCallRedirects(
                entry = entry,
                rules = redirects,
                exactOwners = exactOwners,
                localHits = localMap,
            )
            total.addAndGet(rep)
            for ((k, v) in localMap) {
                hitCounts.merge(k, v) { a, b -> a + b }
            }
            true
        }

        val nickHits = (hitCounts["$USER->getNickname"] ?: 0) + (hitCounts["$PROFILE_USER->getNickname"] ?: 0)
        val textHits = (hitCounts["$TEXT_VIEW->setText"] ?: 0) + (hitCounts["$TUX_TEXT->setText"] ?: 0)
        val all = total.get()

        if ((hitCounts["$USER->getNickname"] ?: 0) == 0 || textHits == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = if (all > 0) PatchOutcome.Status.WARNING_PARTIAL else PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = all,
                details = "getNickname=$nickHits, setText=$textHits (всего $all)",
                missingFingerprints = listOf(fpBadges.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = all,
            details = "getNickname=$nickHits, setText=$textHits, всего замен: $all",
        )
    }
}
