/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Реализация на Kotlin/dexlib2; набор целевых сигнатур никнеймов/TextView соответствует
 * методам перехвата из проекта MargyT (https://git.narez.xyz/narezany/MargyT, @narezany).
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Локальные значки рядом с никнеймами пользователей в ленте, поиске, профиле, комментариях и чатах.
 * Значки намеренно добавляются только к отображаемым именам (никнеймам), но не к @юзернеймам.
 */
object BadgesPatch : BytecodePatch {

    private const val USER = "Lcom/ss/android/ugc/aweme/profile/model/User;"
    private const val PROFILE_USER = "Lcom/ss/android/ugc/profile/platform/base/data/UserProfileInfo;"
    private const val DESCRIBE = "Lcom/ss/android/ugc/profile/platform/base/data/Describe;"
    private const val COMMENT = "Lcom/ss/android/ugc/aweme/comment/model/Comment;"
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
    private const val TUX_TAG = "Lcom/bytedance/tux/tag/TuxTag;"
    private const val APP_COMPAT_TEXT = "Landroidx/appcompat/widget/AppCompatTextView;"
    private const val SIMPLE_LIVE_TEXT = "Lcom/bytedance/android/live/design/widget/SimpleLiveTextView;"
    private const val EDIT_TEXT = "Landroid/widget/EditText;"
    private const val BUTTON = "Landroid/widget/Button;"
    private const val BUFFER_TYPE = "Landroid/widget/TextView\$BufferType;"
    private const val CHAR_SEQ = "Ljava/lang/CharSequence;"
    private const val STRING = "Ljava/lang/String;"
    private const val OBJECT = "Ljava/lang/Object;"
    private const val HOOK = "Ldev/driggy/tiktok/BadgeHook;"

    private val profileProtocolClasses = setOf(
        "Lcom/ss/android/ugc/profile/business/ur/nickname/ProfileInfoNicknameProtocol;",
        "Lcom/ss/android/ugc/profile/business/ur/nickname/ProfileInfoOtherNicknameProtocol;",
        "Lcom/ss/android/ugc/profile/business/ur/ProfileNavbarNickNameProtocol;",
        "Lcom/ss/android/ugc/profile/business/ur/ProfileNavbarOtherNicknameProtocol;",
    )
    private val profileProtocolMethods = setOf("LJJLL", "LJJZ", "LJLJLJ")

    private val protocolBindRef = ImmutableMethodReference(
        HOOK,
        "bindProfileProtocol",
        listOf(OBJECT),
        "V",
    )

    private val textViewBaseSeeds = setOf(
        TEXT_VIEW,
        APP_COMPAT_TEXT,
        EDIT_TEXT,
        BUTTON,
        TUX_TEXT,
        TUX_TAG,
        SIMPLE_LIVE_TEXT,
    )

    private val baseModelRedirects = listOf(
        PatchHelpers.CallRedirect(USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(USER), required = true),
        PatchHelpers.CallRedirect(USER, "getSearchUserDesc", emptyList(), STRING, HOOK, "getSearchUserDesc", listOf(USER)),
        PatchHelpers.CallRedirect(USER, "getUserDisplayName", emptyList(), STRING, HOOK, "getUserDisplayName", listOf(USER)),
        PatchHelpers.CallRedirect(USER, "getRemarkName", emptyList(), STRING, HOOK, "getRemarkName", listOf(USER)),
        PatchHelpers.CallRedirect(PROFILE_USER, "getNickname", emptyList(), STRING, HOOK, "getNickname", listOf(PROFILE_USER)),
        PatchHelpers.CallRedirect(COMMENT, "getReplyToNickName", emptyList(), STRING, HOOK, "getReplyToNickName", listOf(COMMENT)),
        PatchHelpers.CallRedirect(MUTUAL_USER, "getNickname", emptyList(), STRING, HOOK, "getGenericNickname", listOf(OBJECT)),
        PatchHelpers.CallRedirect(LIVE_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getContactName", emptyList(), STRING, HOOK, "getContactName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getRemarkName", emptyList(), STRING, HOOK, "getObjectRemarkName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER, "getRawNickNameForDisplay", emptyList(), STRING, HOOK, "getRawNickNameForDisplay", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER_BASE_INFO, "getContactNickName", emptyList(), STRING, HOOK, "getContactNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER_BASE_INFO, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_USER_BASE_INFO, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(IM_CONTACT, "getDisplayName", emptyList(), STRING, HOOK, "getDisplayName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(BASE_CONTACT, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_DYN_LABEL, "getNickname", emptyList(), STRING, HOOK, "getGenericNickname", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_LABEL_USER, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(REL_LABEL_USER, "getRemarkName", emptyList(), STRING, HOOK, "getObjectRemarkName", listOf(OBJECT)),
        PatchHelpers.CallRedirect(CUR_USER_IFACE, "getNickName", emptyList(), STRING, HOOK, "getNickName", listOf(OBJECT)),
    )

    private val profileProtocolRedirects = listOf(
        PatchHelpers.CallRedirect(DESCRIBE, "getText", emptyList(), STRING, HOOK, "getProtocolDescribeText", listOf(DESCRIBE)),
    )

    private val fieldRules = listOf(
        PatchHelpers.FieldReadRedirect(USER, "nickname", STRING, HOOK, "nicknameField"),
    )

    private val markers = listOf(
        "getNickname",
        "getSearchUserDesc",
        "getUserDisplayName",
        "getRemarkName",
        "getDisplayName",
        "getNickName",
        "getContactName",
        "getContactNickName",
        "getRawNickNameForDisplay",
        "getReplyToNickName",
        "Describe",
        "nickname",
        "setText",
        "append",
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

    private fun collectTextViewOwners(context: PatchExecutionContext): Set<String> {
        val superMap = ConcurrentHashMap<String, String>()
        val candidatesWithMethods = ConcurrentHashMap.newKeySet<String>()

        context.forEachDex(quickByteMarkers = emptyList(), parallelism = 4) { entry ->
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val sup = cls.superclass
                if (sup != null) {
                    superMap[cls.type] = sup
                }
                if (cls.methods.any { m ->
                        (m.name == "setText" || m.name == "append") &&
                            m.parameterTypes.isNotEmpty() &&
                            m.parameterTypes[0].toString() == CHAR_SEQ
                    }
                ) {
                    candidatesWithMethods.add(cls.type)
                }
            }
            true
        }

        val owners = HashSet<String>(textViewBaseSeeds)
        for (clsType in candidatesWithMethods) {
            var cur: String? = clsType
            var depth = 0
            while (cur != null && depth++ < 28) {
                if (cur in textViewBaseSeeds) {
                    owners.add(clsType)
                    break
                }
                cur = superMap[cur]
            }
        }
        return owners
    }

    private fun buildTextViewRedirects(owners: Set<String>): List<PatchHelpers.CallRedirect> {
        val out = ArrayList<PatchHelpers.CallRedirect>(owners.size * 4)
        for (owner in owners) {
            val isReq = owner == TEXT_VIEW
            out += PatchHelpers.CallRedirect(owner, "setText", listOf(CHAR_SEQ), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ), required = isReq)
            out += PatchHelpers.CallRedirect(owner, "setText", listOf(CHAR_SEQ, BUFFER_TYPE), "V", HOOK, "setText", listOf(TEXT_VIEW, CHAR_SEQ, BUFFER_TYPE))
            out += PatchHelpers.CallRedirect(owner, "append", listOf(CHAR_SEQ), "V", HOOK, "append", listOf(TEXT_VIEW, CHAR_SEQ))
            out += PatchHelpers.CallRedirect(owner, "append", listOf(CHAR_SEQ, "I", "I"), "V", HOOK, "append", listOf(TEXT_VIEW, CHAR_SEQ, "I", "I"))
        }
        return out
    }

    private fun computeP0Register(method: Method, registerCount: Int): Int? {
        if (AccessFlags.STATIC.isSet(method.accessFlags)) return null
        var paramRegs = 1 // this
        for (pt in method.parameterTypes) {
            val t = pt.toString()
            paramRegs += if (t == "J" || t == "D") 2 else 1
        }
        val p0 = registerCount - paramRegs
        return if (p0 >= 0) p0 else null
    }

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val textOwners = collectTextViewOwners(context)
        val textRedirects = buildTextViewRedirects(textOwners)
        val allRedirects = baseModelRedirects + profileProtocolRedirects + textRedirects
        val exactOwners = allRedirects.map { it.owner }.toSet()

        val total = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()

        context.forEachDex(quickByteMarkers = markers, parallelism = 4) { entry ->
            val dex = entry.dexFile()
            val callMask = PatchHelpers.buildTargetMethodMask(dex, allRedirects)
            val fieldMask = PatchHelpers.buildTargetFieldMask(dex, fieldRules)
            if (callMask == null && fieldMask == null) return@forEachDex false

            val localMap = HashMap<String, Int>()
            var rep = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val allowFieldRewrite = fieldMask != null && cls.type != USER
                val isProfileProtocol = cls.type in profileProtocolClasses

                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val shouldInjectProtocolBind = isProfileProtocol &&
                        method.name in profileProtocolMethods &&
                        !AccessFlags.STATIC.isSet(method.accessFlags)

                    val mightCall = callMask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, callMask)
                    val mightField = allowFieldRewrite && FastDexMethodScanner.mightContainFieldRead(impl, fieldMask)
                    if (!mightCall && !mightField && !shouldInjectProtocolBind) continue

                    val callHits = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                    val fieldHits = mutableListOf<Pair<Int, PatchHelpers.FieldReadRedirect>>()
                    var idx = 0
                    for (insn in impl.instructions) {
                        if (mightCall) {
                            val rule = PatchHelpers.matchCallRule(insn, allRedirects, exactOwners)
                            if (rule != null && (rule !in profileProtocolRedirects || isProfileProtocol)) {
                                callHits.add(idx to rule)
                            }
                        }
                        if (mightField) {
                            val fRule = PatchHelpers.matchFieldReadRule(insn, fieldRules)
                            if (fRule != null) fieldHits.add(idx to fRule)
                        }
                        idx++
                    }
                    if (callHits.isEmpty() && fieldHits.isEmpty() && !shouldInjectProtocolBind) continue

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
                    if (shouldInjectProtocolBind) {
                        val p0 = computeP0Register(method, impl.registerCount)
                        if (p0 != null) {
                            mutable.addInstruction(
                                0,
                                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, p0, 1, protocolBindRef),
                            )
                            val key = "ProfileProtocol->bind"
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
            (hitCounts["$USER->getSearchUserDesc"] ?: 0) +
            (hitCounts["$USER->getUserDisplayName"] ?: 0) +
            (hitCounts["$USER->nickname"] ?: 0) +
            (hitCounts["$PROFILE_USER->getNickname"] ?: 0)
        val textHits = hitCounts.entries
            .filter { it.key.endsWith("->setText") || it.key.endsWith("->append") }
            .sumOf { it.value }
        val protoHits = (hitCounts["ProfileProtocol->bind"] ?: 0) +
            (hitCounts["$DESCRIBE->getText"] ?: 0)
        val all = total.get()

        if ((hitCounts["$USER->getNickname"] ?: 0) == 0 || textHits == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = if (all > 0) PatchOutcome.Status.WARNING_PARTIAL else PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = all,
                details = "getNickname=$nickHits, setText/append=$textHits, proto=$protoHits (всего $all)",
                missingFingerprints = listOf(fpBadges.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = all,
            details = "getNickname=$nickHits, setText/append=$textHits, proto=$protoHits, tvTypes=${textOwners.size}, всего замен: $all",
        )
    }
}
