/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Реализация на Kotlin/dexlib2; набор целевых сигнатур никнеймов/TextView соответствует
 * методам перехвата из проекта MargyT (https://git.narez.xyz/narezany/MargyT, @narezany).
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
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
    private const val MUTUAL_USER = "Lcom/ss/android/ugc/aweme/friends/model/MutualUser;"
    private const val LIVE_USER = "Lcom/bytedance/android/live/base/model/user/User;"
    private const val IM_USER = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;"
    private const val IM_USER_BASE_INFO = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUserBaseInfo;"
    private const val IM_CONTACT = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMContact;"
    private const val BASE_CONTACT = "Lcom/ss/android/ugc/aweme/im/common/model/BaseContact;"
    private const val REL_DYN_LABEL = "Lcom/ss/android/ugc/aweme/feed/model/RelationDynamicLabel;"
    private const val REL_LABEL_USER = "Lcom/ss/android/ugc/aweme/feed/model/RelationLabelUser;"
    private const val CUR_USER_IFACE = "LX/097d;"
    private const val TEXT_VIEW = "Landroid/widget/TextView;"
    private const val TUX_TEXT = "Lcom/bytedance/tux/input/TuxTextView;"
    private const val APP_COMPAT_TEXT = "Landroidx/appcompat/widget/AppCompatTextView;"
    private const val SIMPLE_LIVE_TEXT = "Lcom/bytedance/android/live/design/widget/SimpleLiveTextView;"
    private const val EDIT_TEXT = "Landroid/widget/EditText;"
    private const val BUFFER_TYPE = "Landroid/widget/TextView\$BufferType;"
    private const val CHAR_SEQ = "Ljava/lang/CharSequence;"
    private const val STRING = "Ljava/lang/String;"
    private const val OBJECT = "Ljava/lang/Object;"
    private const val HOOK = "Ldev/driggy/tiktok/BadgeHook;"

    private val redirects = listOf(
        PatchHelpers.CallRedirect(USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(USER), required = true),
        PatchHelpers.CallRedirect(USER, "getUserDisplayName", emptyList(), STRING, HOOK, "getUserDisplayName", listOf(USER)),
        PatchHelpers.CallRedirect(USER, "getRemarkName", emptyList(), STRING, HOOK, "getRemarkName", listOf(USER)),
        PatchHelpers.CallRedirect(PROFILE_USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(PROFILE_USER)),
        PatchHelpers.CallRedirect(MUTUAL_USER, "getNickname", emptyList(), STRING, HOOK, "getGenericNickname", listOf(OBJECT)),
        PatchHelpers.CallRedirect(LIVE_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getContactName", emptyList(), STRING, HOOK, "getContactName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getRemarkName", emptyList(), STRING, HOOK, "getObjectRemarkName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getRawNickNameForDisplay", emptyList(), STRING, HOOK, "getRawNickNameForDisplay", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER_BASE_INFO, "getContactNickName", emptyList(), STRING, HOOK, "getContactNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_CONTACT, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(BASE_CONTACT, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_DYN_LABEL, "getNickname", emptyList(), STRING, HOOK, "getGenericNickname", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_LABEL_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_LABEL_USER, "getRemarkName", emptyList(), STRING, HOOK, "getObjectRemarkName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(CUR_USER_IFACE, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ), required = true),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
        PatchHelpers.CallRedirect(APP_COMPAT_TEXT, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ)),
        PatchHelpers.CallRedirect(APP_COMPAT_TEXT, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
        PatchHelpers.CallRedirect(SIMPLE_LIVE_TEXT, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ)),
        PatchHelpers.CallRedirect(SIMPLE_LIVE_TEXT, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
        PatchHelpers.CallRedirect(EDIT_TEXT, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ)),
        PatchHelpers.CallRedirect(EDIT_TEXT, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE)),
    )

    private val fieldRules = listOf(
        PatchHelpers.FieldReadRedirect(USER, "nickname", STRING, HOOK, "nicknameField"),
    )

    private val exactOwners = setOf(
        USER,
        PROFILE_USER,
        MUTUAL_USER,
        LIVE_USER,
        IM_USER,
        IM_USER_BASE_INFO,
        IM_CONTACT,
        BASE_CONTACT,
        REL_DYN_LABEL,
        REL_LABEL_USER,
        CUR_USER_IFACE,
        TEXT_VIEW,
        TUX_TEXT,
        APP_COMPAT_TEXT,
        SIMPLE_LIVE_TEXT,
        EDIT_TEXT,
    )

    private val markers = listOf(
        "getNickname",
        "getUserDisplayName",
        "getRemarkName",
        "getDisplayName",
        "getNickName",
        "getContactName",
        "getContactNickName",
        "getRawNickNameForDisplay",
        "nickname",
        "TextView",
        "TuxTextView",
        "AppCompatTextView",
        "SimpleLiveTextView",
        "EditText",
    )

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
            val dex = entry.dexFile()
            val callMask = PatchHelpers.buildTargetMethodMask(dex, redirects)
            val fieldMask = PatchHelpers.buildTargetFieldMask(dex, fieldRules)
            if (callMask == null && fieldMask == null) return@forEachDex false

            val localMap = HashMap<String, Int>()
            var rep = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val allowFieldRewrite = fieldMask != null && cls.type != USER
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val mightCall = callMask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, callMask)
                    val mightField = allowFieldRewrite && FastDexMethodScanner.mightContainFieldRead(impl, fieldMask)
                    if (!mightCall && !mightField) continue

                    val callHits = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                    val fieldHits = mutableListOf<Pair<Int, PatchHelpers.FieldReadRedirect>>()
                    var idx = 0
                    for (insn in impl.instructions) {
                        if (mightCall) {
                            val rule = PatchHelpers.matchCallRule(insn, redirects, exactOwners)
                            if (rule != null) callHits.add(idx to rule)
                        }
                        if (mightField) {
                            val fRule = PatchHelpers.matchFieldReadRule(insn, fieldRules)
                            if (fRule != null) fieldHits.add(idx to fRule)
                        }
                        idx++
                    }
                    if (callHits.isEmpty() && fieldHits.isEmpty()) continue

                    val mutable = MutableMethodImplementation(impl)
                    var changed = false
                    for ((hitIdx, rule) in callHits) {
                        if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                            val key = "${rule.owner}->${rule.methodName}"
                            localMap[key] = (localMap[key] ?: 0) + 1
                            rep++
                            changed = true
                        }
                    }
                    for ((hitIdx, fRule) in fieldHits.sortedByDescending { it.first }) {
                        if (PatchHelpers.rewriteFieldReadDescending(mutable, hitIdx, fRule)) {
                            val key = "${fRule.owner}->${fRule.fieldName}"
                            localMap[key] = (localMap[key] ?: 0) + 1
                            rep++
                            changed = true
                        }
                    }
                    if (changed) {
                        entry.replaceMethod(cls, method, mutable)
                    }
                }
            }
            total.addAndGet(rep)
            for ((k, v) in localMap) {
                hitCounts.merge(k, v) { a, b -> a + b }
            }
            true
        }

        val nickHits = (hitCounts["$USER->getNickname"] ?: 0) +
            (hitCounts["$USER->getUserDisplayName"] ?: 0) +
            (hitCounts["$USER->nickname"] ?: 0) +
            (hitCounts["$PROFILE_USER->getNickname"] ?: 0)
        val textHits = (hitCounts["$TEXT_VIEW->setText"] ?: 0) +
            (hitCounts["$TUX_TEXT->setText"] ?: 0) +
            (hitCounts["$APP_COMPAT_TEXT->setText"] ?: 0) +
            (hitCounts["$SIMPLE_LIVE_TEXT->setText"] ?: 0) +
            (hitCounts["$EDIT_TEXT->setText"] ?: 0)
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
