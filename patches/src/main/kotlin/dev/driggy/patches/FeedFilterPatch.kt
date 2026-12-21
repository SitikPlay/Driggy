/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Фильтрация FeedItemList / SearchMixFeedList опирается на идеи MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany); правила отбора и скрытие
 * кнопки LIVE расширены независимо для Driggy на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11n
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * Фильтрует рекламные посты, трансляции LIVE, фото, короткие клипы, репосты
 * и скрывает верхнюю кнопку LIVE на главном экране.
 */
object FeedFilterPatch : BytecodePatch {

    private const val FEED_ITEM_LIST = "Lcom/ss/android/ugc/aweme/feed/model/FeedItemList;"
    private const val SEARCH_LIST = "Lcom/ss/android/ugc/aweme/search/pages/result/topsearch/core/model/SearchMixFeedList;"
    private const val LIVE_ICON_GENERATOR = "Lcom/bytedance/tiktok/homepage/mainfragment/toolbar/LiveIconGenerator;"
    private const val TOOLBAR_ABILITY = "Lcom/bytedance/tiktok/homepage/mainfragment/ability/IMFToolBarAbility;"
    private const val LIVE_SHOW_OBSERVER = "Lcom/bytedance/tiktok/homepage/mainfragment/toolbar/LiveIconGenerator\$show\$1;"
    private const val LIVE_OUTER_SERVICE = "Lcom/ss/android/ugc/aweme/live/ILiveOuterService;"
    private const val LIST = "Ljava/util/List;"
    private const val HOOK = "Ldev/driggy/tiktok/FeedHook;"

    private val callRules = listOf(
        PatchHelpers.CallRedirect(FEED_ITEM_LIST, "getItems", emptyList(), LIST,
            HOOK, "getItems", listOf(FEED_ITEM_LIST), required = true),
    )

    private val fieldRules = listOf(
        PatchHelpers.FieldReadRedirect(FEED_ITEM_LIST, "items", LIST, HOOK, "rawItems"),
        PatchHelpers.FieldReadRedirect(SEARCH_LIST, "mItems", LIST, HOOK, "searchItems"),
    )

    private val exactOwners = setOf(FEED_ITEM_LIST)
    private val markers = listOf("FeedItemList", "SearchMixFeedList", "LiveIconGenerator")

    private val fpFeed = Fingerprint(
        name = "FeedItemListGetItems",
        description = "Вызовы FeedItemList.getItems(), чтение FeedItemList.items и SearchMixFeedList.mItems",
        required = true,
    )

    private val fpTopLive = Fingerprint(
        name = "TopLiveIconGenerator",
        description = "Методы отображения верхней кнопки LIVE в LiveIconGenerator",
        required = false,
    )

    override val id: String = "feed-filter"
    override val name: String = "Удаление рекламы, фильтр ленты и кнопка LIVE"
    override val description: String =
        "Удаляет рекламные посты и позволяет скрывать LIVE-эфиры, верхнюю кнопку LIVE, репосты и фото."
    override val fingerprints: List<Fingerprint> = listOf(fpFeed, fpTopLive)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val getterHits = AtomicInteger(0)
        val fieldHits = AtomicInteger(0)
        val topLiveHits = AtomicInteger(0)

        context.forEachDex(quickByteMarkers = markers, parallelism = 4) { entry ->
            val dexFile = entry.dexFile()
            val callMask = PatchHelpers.buildTargetMethodMask(dexFile, callRules)
            val fieldMask = PatchHelpers.buildTargetFieldMask(dexFile, fieldRules)

            var gLocal = 0
            var fLocal = 0
            var tLocal = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue

                if (cls.type == LIVE_ICON_GENERATOR) {
                    val enableMethodNames = findTopLiveEnableCheckers(cls)
                    for (method in cls.methods) {
                        val impl = method.implementation ?: continue
                        val params = method.parameterTypes.map { it.toString() }
                        val isEnableGate = (method.accessFlags and AccessFlags.STATIC.value) == 0 &&
                            params.isEmpty() && method.returnType == "Z" &&
                            (method.name == "LJIIJ" || method.name in enableMethodNames)
                        val isVisibilitySetter = (method.accessFlags and AccessFlags.STATIC.value) == 0 &&
                            params == listOf("Z") && method.returnType == "V" &&
                            isTopLiveVisibilitySetter(impl)

                        if (isEnableGate) {
                            injectHideTopLivePrologue(impl)?.let {
                                entry.replaceMethod(cls, method, it)
                                tLocal++
                            }
                        } else if (isVisibilitySetter) {
                            injectTopLiveVisibilityOverride(method, impl)?.let {
                                entry.replaceMethod(cls, method, it)
                                tLocal++
                            }
                        }
                    }
                    continue
                }

                if (callMask == null && fieldMask == null) continue
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val mightCall = callMask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, callMask)
                    val mightField = fieldMask != null && FastDexMethodScanner.mightContainFieldRead(impl, fieldMask)
                    if (!mightCall && !mightField) continue

                    val matchedCalls = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                    val matchedFields = mutableListOf<Pair<Int, PatchHelpers.FieldReadRedirect>>()

                    var idx = 0
                    for (insn in impl.instructions) {
                        if (mightCall) {
                            val r = PatchHelpers.matchCallRule(insn, callRules, exactOwners)
                            if (r != null) matchedCalls.add(idx to r)
                        }
                        if (mightField) {
                            val f = PatchHelpers.matchFieldReadRule(insn, fieldRules)
                            if (f != null) matchedFields.add(idx to f)
                        }
                        idx++
                    }
                    if (matchedCalls.isEmpty() && matchedFields.isEmpty()) continue

                    val mutable = MutableMethodImplementation(impl)
                    for ((hitIdx, rule) in matchedCalls) {
                        if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) gLocal++
                    }
                    for ((hitIdx, fRule) in matchedFields.sortedByDescending { it.first }) {
                        if (PatchHelpers.rewriteFieldReadDescending(mutable, hitIdx, fRule)) fLocal++
                    }
                    entry.replaceMethod(cls, method, mutable)
                }
            }
            getterHits.addAndGet(gLocal)
            fieldHits.addAndGet(fLocal)
            topLiveHits.addAndGet(tLocal)
            true
        }

        val g = getterHits.get()
        val f = fieldHits.get()
        val tl = topLiveHits.get()
        if (g + f == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = tl,
                details = "Не найдены вызовы FeedItemList.getItems()",
                missingFingerprints = listOf(fpFeed.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = if (tl > 0) PatchOutcome.Status.APPLIED else PatchOutcome.Status.WARNING_PARTIAL,
            replacements = g + f + tl,
            details = "FeedItemList.getItems=$g, прямых чтений полей=$f, TopLIVE-хуков=$tl",
            missingFingerprints = if (tl > 0) emptyList() else listOf(fpTopLive.name),
        )
    }

    private fun findTopLiveEnableCheckers(cls: com.android.tools.smali.dexlib2.iface.ClassDef): Set<String> {
        val names = mutableSetOf<String>()
        for (m in cls.methods) {
            if (m.name != "onCreate" && m.name != "onResume" && m.name != "onLiveIconEntranceEnable") continue
            val impl = m.implementation ?: continue
            for (insn in impl.instructions) {
                val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (mr.definingClass == LIVE_ICON_GENERATOR && mr.parameterTypes.isEmpty() && mr.returnType == "Z") {
                    names.add(mr.name)
                }
            }
        }
        return names
    }

    private fun isTopLiveVisibilitySetter(impl: MethodImplementation): Boolean {
        // В 48.3.3 show(boolean) больше не вызывает IMFToolBarAbility.
        // Отличаем его от других методов (Z)V по наблюдателю show и вызову сервиса LIVE.
        var createsShowObserver = false
        var callsLiveService = false
        for (insn in impl.instructions) {
            val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
            when (mr.definingClass) {
                TOOLBAR_ABILITY -> return true
                LIVE_SHOW_OBSERVER -> if (mr.name == "<init>") createsShowObserver = true
                LIVE_OUTER_SERVICE -> callsLiveService = true
            }
        }
        return createsShowObserver && callsLiveService
    }

    private fun injectHideTopLivePrologue(impl: MethodImplementation): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val localCount = impl.registerCount - 1
        if (localCount < 1) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        if (insns.take(2).any { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == HOOK }) {
            return null
        }

        val mutable = MutableMethodImplementation(impl)
        val continueLabel = mutable.newLabelForIndex(0)
        val checkRef = ImmutableMethodReference(HOOK, "shouldHideTopLiveButton", emptyList(), "Z")
        val prologue = listOf(
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, checkRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
            BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
            BuilderInstruction11n(Opcode.CONST_4, 0, 0),
            BuilderInstruction11x(Opcode.RETURN, 0),
        )
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }

    private fun injectTopLiveVisibilityOverride(method: Method, impl: MethodImplementation): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val paramRegCount = 1 + method.parameterTypes.size // this + boolean
        val localCount = impl.registerCount - paramRegCount
        if (localCount < 0) return null
        val boolReg = localCount + 1
        if (boolReg > 255) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        if (insns.take(2).any { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == HOOK }) {
            return null
        }

        val mutable = MutableMethodImplementation(impl)
        val resolveRef = ImmutableMethodReference(HOOK, "resolveTopLiveVisible", listOf("Z"), "Z")
        val invokeInsn = if (boolReg < 16) {
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, boolReg, 0, 0, 0, 0, resolveRef)
        } else {
            BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, boolReg, 1, resolveRef)
        }
        mutable.addInstruction(0, invokeInsn)
        mutable.addInstruction(1, BuilderInstruction11x(Opcode.MOVE_RESULT, boolReg))
        return mutable
    }
}
