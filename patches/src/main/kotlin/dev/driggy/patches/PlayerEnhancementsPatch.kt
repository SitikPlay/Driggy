/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Перехваты SeekBarShowType и SettingsManager опираются на MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany); блокировка двойного лайка
 * (IDiggComponentAbility) и часть флагов паузы/магазина добавлены независимо в Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Улучшения плеера, защита от случайного лайка и локальные флаги:
 * - Постоянная полоса перемотки (`setSeekBarShowType(int)V` -> [PlayerHook])
 * - Блокировка случайного лайка двойным тапом (`IDiggComponentAbility.handleDoubleClick` -> [PlayerHook])
 * - Перехват читателя параметров (`long_press_speed_up_lock`, `enable_normal_splash_ad`, витрины) + `SettingsManager`.
 */
object PlayerEnhancementsPatch : BytecodePatch {

    private const val PLAYER_HOOK = "Ldev/driggy/tiktok/PlayerHook;"
    private const val FLAGS_HOOK = "Ldev/driggy/tiktok/FlagsHook;"
    private const val SETTINGS_MANAGER = "Lcom/bytedance/ies/abmock/SettingsManager;"
    private const val DIGG_ABILITY = "Lcom/ss/android/ugc/feed/platform/panel/digg/IDiggComponentAbility;"
    private const val VIDEO_VIEW_CELL = "Lcom/ss/android/ugc/aweme/feed/adapter/VideoViewCell;"
    private const val VISUAL_TAG_TRIGGER = "Lcom/ss/android/ugc/aweme/search/entry/visualsearch/ui/SearchVisualTagComponentTrigger;"
    private const val VISUAL_SEARCH_ENTRY_IMPL = "Lcom/ss/android/ugc/aweme/search/common/communicate/SearchVisualSearchEntryServiceImpl;"
    private const val VIDEO_ITEM_PARAMS = "Lcom/ss/android/ugc/aweme/feed/model/VideoItemParams;"

    private val seekbarRules = listOf(
        PatchHelpers.CallRedirect(
            owner = "",
            methodName = "setSeekBarShowType",
            origParams = listOf("I"),
            returnType = "V",
            targetOwner = PLAYER_HOOK,
            targetName = "setSeekBarShowType",
            targetParams = listOf("Ljava/lang/Object;", "I"),
            ownerMustMatchExactly = false,
            required = true,
        ),
        PatchHelpers.CallRedirect(
            owner = DIGG_ABILITY,
            methodName = "handleDoubleClick",
            origParams = listOf("Landroid/view/MotionEvent;"),
            returnType = "V",
            targetOwner = PLAYER_HOOK,
            targetName = "handleDoubleClick",
            targetParams = listOf("Ljava/lang/Object;", "Landroid/view/MotionEvent;"),
            ownerMustMatchExactly = true,
            required = false,
        ),
    )

    private val flagProbeKeys = setOf(
        "long_press_speed_up_lock",
        "enable_normal_splash_ad",
        "show_visual_search_entrance",
    )
    private val validReturnTypes = setOf("Z", "I", "J", "F", "D")

    private val fpSeekbar = Fingerprint(
        name = "PlayerSetSeekBarShowType",
        description = "Вызовы setSeekBarShowType(int)V и handleDoubleClick(MotionEvent)V",
        required = true,
    )

    private val fpFlags = Fingerprint(
        name = "ExperimentFlagReader",
        description = "Читатель экспериментов (long_press_speed_up_lock / show_visual_search_entrance / SettingsManager)",
        required = false,
    )

    private val fpPauseSearch = Fingerprint(
        name = "PauseVisualSearchTrigger",
        description = "Виджет и сервис поиска по изображению при паузе видео",
        required = false,
    )

    override val id: String = "player-enhancements"
    override val name: String = "Плеер, защита от тапов и поиск при паузе"
    override val description: String =
        "Управляет шкалой перемотки, скоростью 2x, защитой от случайного лайка, поиском на паузе и флагами."
    override val fingerprints: List<Fingerprint> = listOf(fpSeekbar, fpFlags, fpPauseSearch)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val seekbarHits = AtomicInteger(0)
        val doubleTapHits = AtomicInteger(0)
        val pauseSearchHits = AtomicInteger(0)
        val discoveredReaders = ConcurrentHashMap.newKeySet<String>()
        discoveredReaders.add(SETTINGS_MANAGER)

        val pass1Markers = listOf(
            "setSeekBarShowType",
            "handleDoubleClick",
            "VideoViewCell",
            "long_press_speed_up_lock",
            "enable_normal_splash_ad",
            "show_visual_search_entrance",
            "SearchVisualTagComponentTrigger",
            "SearchVisualSearchEntryServiceImpl",
        )

        // Проход 1: перехватываем setSeekBarShowType, handleDoubleClick, VideoViewCell и находим читатель экспериментов.
        context.forEachDex(quickByteMarkers = pass1Markers, parallelism = 4) { entry ->
            val dexFile = entry.dexFile()
            val seekMask = PatchHelpers.buildTargetMethodMask(dexFile, seekbarRules)
            val checkSeek = seekMask != null
            val checkFlags = entry.containsAnyAscii(flagProbeKeys.toList())

            var localSeek = 0
            var localDoubleTap = 0
            var localPauseSearch = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue

                if (cls.type == VIDEO_VIEW_CELL) {
                    for (method in cls.methods) {
                        val impl = method.implementation ?: continue
                        val params = method.parameterTypes.map { it.toString() }
                        if (method.name == "onRenderFirstFrame" && params.size == 1 && method.returnType == "V") {
                            tryInjectVideoFirstFramePrologue(method, impl)?.let {
                                entry.replaceMethod(cls, method, it)
                                localSeek++
                            }
                        } else if (method.name == "onPlayProgressChange"
                            && params == listOf("Ljava/lang/String;", "J", "J")
                            && method.returnType == "V"
                        ) {
                            tryInjectVideoProgressPrologue(method, impl)?.let {
                                entry.replaceMethod(cls, method, it)
                                localSeek++
                            }
                        }
                    }
                }

                if (cls.type == VISUAL_TAG_TRIGGER || cls.type == VISUAL_SEARCH_ENTRY_IMPL) {
                    for (method in cls.methods) {
                        val impl = method.implementation ?: continue
                        val params = method.parameterTypes.map { it.toString() }
                        val matchTrigger = cls.type == VISUAL_TAG_TRIGGER &&
                            params == listOf(VIDEO_ITEM_PARAMS) && method.returnType == "Z"
                        val matchEntryService = cls.type == VISUAL_SEARCH_ENTRY_IMPL &&
                            method.returnType == "Z" &&
                            ((params.isEmpty() && method.name != "LIZIZ") || params == listOf("Ljava/lang/String;"))
                        if (matchTrigger || matchEntryService) {
                            tryInjectHidePauseSearchPrologue(impl)?.let {
                                entry.replaceMethod(cls, method, it)
                                localPauseSearch++
                            }
                        }
                    }
                }

                for (method in cls.methods) {
                    val impl = method.implementation ?: continue

                    if (checkFlags) {
                        var hasProbeString = false
                        for (insn in impl.instructions) {
                            val ref = (insn as? ReferenceInstruction)?.reference
                            if (ref is StringReference && ref.string in flagProbeKeys) {
                                hasProbeString = true
                                break
                            }
                        }
                        if (hasProbeString) {
                            for (insn in impl.instructions) {
                                val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                                val owner = mr.definingClass
                                if (owner.startsWith("Ljava/") ||
                                    owner.startsWith("Landroid/") ||
                                    owner.startsWith("Lkotlin/") ||
                                    owner.startsWith("Ldev/driggy/")
                                ) continue
                                if (mr.returnType in validReturnTypes &&
                                    mr.parameterTypes.any { it.toString() == "Ljava/lang/String;" }
                                ) {
                                    discoveredReaders.add(owner)
                                }
                            }
                        }
                    }

                    if (checkSeek && FastDexMethodScanner.mightContainInvokeTarget(impl, seekMask!!)) {
                        val hits = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                        var idx = 0
                        for (insn in impl.instructions) {
                            val r = PatchHelpers.matchCallRule(insn, seekbarRules, null)
                            if (r != null) hits.add(idx to r)
                            idx++
                        }
                        if (hits.isNotEmpty()) {
                            val mutable = MutableMethodImplementation(impl)
                            for ((hitIdx, rule) in hits) {
                                if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                                    if (rule.targetName == "handleDoubleClick") {
                                        localDoubleTap++
                                    } else {
                                        localSeek++
                                    }
                                }
                            }
                            entry.replaceMethod(cls, method, mutable)
                        }
                    }
                }
            }
            seekbarHits.addAndGet(localSeek)
            doubleTapHits.addAndGet(localDoubleTap)
            pauseSearchHits.addAndGet(localPauseSearch)
            true
        }

        // Проход 2: внедряем раннюю проверку FlagsHook в найденные методы чтения экспериментов.
        val hookedFlagMethods = AtomicInteger(0)
        val readerMarkers = discoveredReaders.map { it.removePrefix("L") }
        context.forEachDex(quickByteMarkers = readerMarkers, parallelism = 4) { entry ->
            var localHooks = 0

            for (cls in entry.classes()) {
                if (cls.type !in discoveredReaders) continue
                // Пропускаем любые нативные benchmark/strategy-обёртки, чтобы не задевать системные вызовы.
                if (cls.fields.any { it.type.contains("/nativePort/") || it.type.contains("benchmark") }) continue
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val modified = tryInjectFlagPrologue(method, impl) ?: continue
                    entry.replaceMethod(cls, method, modified)
                    localHooks++
                }
            }
            hookedFlagMethods.addAndGet(localHooks)
            true
        }

        val seek = seekbarHits.get()
        val dbl = doubleTapHits.get()
        val pauseS = pauseSearchHits.get()
        val flags = hookedFlagMethods.get()

        if (seek == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = flags + dbl + pauseS,
                details = "Не найдены вызовы setSeekBarShowType(int)V (doubleTap=$dbl, пауза=$pauseS, флагов: $flags)",
                missingFingerprints = listOf(fpSeekbar.name),
            )
        }
        if (flags == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.WARNING_PARTIAL,
                replacements = seek + dbl + pauseS,
                details = "Полоса перемотки=$seek, анти-лайк=$dbl, пауза-поиск=$pauseS, но читатель экспериментов не найден (${discoveredReaders.joinToString()})",
                missingFingerprints = listOf(fpFlags.name),
            )
        }

        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = seek + dbl + pauseS + flags,
            details = "Шкала=$seek, анти-лайк=$dbl, пауза-поиск=$pauseS, флаги=$flags (${discoveredReaders.joinToString()})",
        )
    }

    private fun tryInjectHidePauseSearchPrologue(
        impl: com.android.tools.smali.dexlib2.iface.MethodImplementation,
    ): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val localCount = impl.registerCount - 2 // макс. 2 регистра (this + param)
        if (localCount < 1) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        if (insns.take(2).any { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == PLAYER_HOOK }) {
            return null
        }

        val mutable = MutableMethodImplementation(impl)
        val continueLabel = mutable.newLabelForIndex(0)
        val checkRef = ImmutableMethodReference(PLAYER_HOOK, "shouldHidePauseSearch", emptyList(), "Z")
        val prologue = listOf(
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, checkRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11n(Opcode.CONST_4, 0, 0),
            BuilderInstruction11x(Opcode.RETURN, 0),
        )
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }

    private data class FlagSpec(
        val hookMethod: String,
        val boxedType: String,
        val unboxMethod: String,
        val isWide: Boolean,
    )

    private val returnTypeSpecs = mapOf(
        "Z" to FlagSpec("forcedBoolean", "Ljava/lang/Boolean;", "booleanValue", false),
        "I" to FlagSpec("forcedInt", "Ljava/lang/Integer;", "intValue", false),
        "F" to FlagSpec("forcedFloat", "Ljava/lang/Float;", "floatValue", false),
        "J" to FlagSpec("forcedLong", "Ljava/lang/Long;", "longValue", true),
        "D" to FlagSpec("forcedDouble", "Ljava/lang/Double;", "doubleValue", true),
    )

    private fun tryInjectFlagPrologue(
        method: com.android.tools.smali.dexlib2.iface.Method,
        impl: com.android.tools.smali.dexlib2.iface.MethodImplementation,
    ): MutableMethodImplementation? {
        val ret = method.returnType
        val spec = returnTypeSpecs[ret]
        val isObjectGetter = ret == "Ljava/lang/Object;"
        if (spec == null && !isObjectGetter) return null
        val params = method.parameterTypes.map { it.toString() }
        val strIdx = params.indexOf("Ljava/lang/String;")
        if (strIdx < 0 || params.lastIndexOf("Ljava/lang/String;") != strIdx) return null
        val clsIdx = if (isObjectGetter) params.indexOf("Ljava/lang/Class;") else -1
        if (isObjectGetter && (clsIdx < 0 || params.lastIndexOf("Ljava/lang/Class;") != clsIdx)) return null
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null

        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        val alreadyHooked = insns.take(5).any {
            ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == FLAGS_HOOK
        }
        if (alreadyHooked) return null

        val isStatic = (method.accessFlags and AccessFlags.STATIC.value) != 0
        val paramRegCount = (if (isStatic) 0 else 1) +
            params.fold(0) { acc, t -> acc + if (t == "J" || t == "D") 2 else 1 }
        val localCount = impl.registerCount - paramRegCount
        val paramBase = localCount + (if (isStatic) 0 else 1)
        fun paramRegAt(index: Int): Int {
            var reg = paramBase
            for (i in 0 until index) {
                reg += if (params[i] == "J" || params[i] == "D") 2 else 1
            }
            return reg
        }

        val keyReg = paramRegAt(strIdx)
        val mutable = MutableMethodImplementation(impl)
        // Создаём метку на текущей первой инструкции (индекс 0) до вставки пролога:
        // вставка пролога в индекс 0 оставит метку привязанной к оригинальной первой инструкции!
        val continueLabel = mutable.newLabelForIndex(0)

        if (isObjectGetter) {
            val clsReg = paramRegAt(clsIdx)
            val needMoveToLow = clsReg >= 16 || keyReg >= 16
            if (localCount < (if (needMoveToLow) 2 else 1)) return null
            val forcedObjRef = ImmutableMethodReference(
                FLAGS_HOOK,
                "forcedObject",
                listOf("Ljava/lang/Class;", "Ljava/lang/String;"),
                "Ljava/lang/Object;",
            )
            val prologue = buildList {
                val (argCls, argKey) = if (needMoveToLow) {
                    add(BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 0, clsReg))
                    add(BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 1, keyReg))
                    0 to 1
                } else {
                    clsReg to keyReg
                }
                add(BuilderInstruction35c(Opcode.INVOKE_STATIC, 2, argCls, argKey, 0, 0, 0, forcedObjRef))
                add(BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0))
                add(BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel))
                add(BuilderInstruction11x(Opcode.RETURN_OBJECT, 0))
            }
            for (i in prologue.indices) {
                mutable.addInstruction(i, prologue[i])
            }
            return mutable
        }

        val minLocalsNeeded = if (spec!!.isWide) 2 else 1
        if (localCount < minLocalsNeeded) return null

        val forcedRef = ImmutableMethodReference(
            FLAGS_HOOK,
            spec.hookMethod,
            listOf("Ljava/lang/String;"),
            spec.boxedType,
        )
        val unboxRef = ImmutableMethodReference(
            spec.boxedType,
            spec.unboxMethod,
            emptyList(),
            ret,
        )

        val prologue = listOf(
            BuilderInstruction35c_or_3rc(keyReg, forcedRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
            BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
            BuilderInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 0, 0, 0, 0, 0, unboxRef),
            BuilderInstruction11x(if (spec.isWide) Opcode.MOVE_RESULT_WIDE else Opcode.MOVE_RESULT, 0),
            BuilderInstruction11x(if (spec.isWide) Opcode.RETURN_WIDE else Opcode.RETURN, 0),
        )
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }

    @Suppress("FunctionName")
    private fun BuilderInstruction35c_or_3rc(
        keyReg: Int,
        ref: ImmutableMethodReference,
    ): com.android.tools.smali.dexlib2.builder.BuilderInstruction =
        if (keyReg < 16) {
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, keyReg, 0, 0, 0, 0, ref)
        } else {
            BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, keyReg, 1, ref)
        }

    private fun tryInjectVideoFirstFramePrologue(
        method: com.android.tools.smali.dexlib2.iface.Method,
        impl: com.android.tools.smali.dexlib2.iface.MethodImplementation,
    ): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        if (insns.take(2).any { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == PLAYER_HOOK }) {
            return null
        }
        val params = method.parameterTypes.map { it.toString() }
        val paramSlots = 1 + params.fold(0) { acc, t -> acc + if (t == "J" || t == "D") 2 else 1 }
        val p0Reg = impl.registerCount - paramSlots
        if (p0Reg < 0) return null

        val mutable = MutableMethodImplementation(impl)
        val hookRef = ImmutableMethodReference(
            PLAYER_HOOK,
            "onVideoFirstFrame",
            listOf("Ljava/lang/Object;"),
            "V",
        )
        mutable.addInstruction(0, BuilderInstruction35c_or_3rc(p0Reg, hookRef))
        return mutable
    }

    private fun tryInjectVideoProgressPrologue(
        method: com.android.tools.smali.dexlib2.iface.Method,
        impl: com.android.tools.smali.dexlib2.iface.MethodImplementation,
    ): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        if (insns.take(2).any { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == PLAYER_HOOK }) {
            return null
        }
        val params = method.parameterTypes.map { it.toString() }
        val paramSlots = 1 + params.fold(0) { acc, t -> acc + if (t == "J" || t == "D") 2 else 1 } // 6 регистров (this, String, long, long)
        val firstParamReg = impl.registerCount - paramSlots
        if (firstParamReg < 0) return null

        val mutable = MutableMethodImplementation(impl)
        val hookRef = ImmutableMethodReference(
            PLAYER_HOOK,
            "onVideoProgress",
            listOf("Ljava/lang/Object;", "Ljava/lang/String;", "J", "J"),
            "V",
        )
        mutable.addInstruction(
            0,
            BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, firstParamReg, paramSlots, hookRef),
        )
        return mutable
    }
}
