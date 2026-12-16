/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * Перехватывает голосовой поиск TikTok (`ISearchDynamicService` delegate) и заменяет
 * запуск встроенного ASR на окно распознавания русской речи через Gemini Audio (`VoiceSearchHook`).
 */
object VoiceSearchPatch : BytecodePatch {

    private const val SEARCH_DYNAMIC_IFACE = "Lcom/ss/android/ugc/aweme/search/ISearchDynamicService;"
    private const val SEARCH_DYNAMIC_IMPL_NAME =
        "com.ss.android.ugc.aweme.search.core.communicate.SearchDynamicServiceImpl"
    private const val VOICE_HOOK = "Ldev/driggy/tiktok/VoiceSearchHook;"

    private val fpDynamicDelegate = Fingerprint(
        name = "ISearchDynamicServiceDelegate",
        description = "Делегат ISearchDynamicService, запускающий голосовой поиск в поиске TikTok",
        required = false,
        classDescriptorPredicate = { true },
    )

    override val id: String = "voice-search-ru"
    override val name: String = "Русский голосовой поиск (Gemini Audio)"
    override val description: String =
        "Заменяет сломанный голосовой ввод TikTok на распознавание русской речи через серверный ИИ."
    override val fingerprints: List<Fingerprint> = listOf(fpDynamicDelegate)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val hits = AtomicInteger(0)

        context.forEachDex(
            quickByteMarkers = listOf("ISearchDynamicService", "SearchDynamicServiceImpl"),
            parallelism = 4,
        ) { entry ->
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                if (SEARCH_DYNAMIC_IFACE !in cls.interfaces) continue
                if (!containsStringConstant(cls, SEARCH_DYNAMIC_IMPL_NAME)) continue

                var modified = 0
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val params = method.parameterTypes.map { it.toString() }
                    if (method.returnType == "V"
                        && params.size == 7
                        && params[1] == "Landroidx/fragment/app/Fragment;"
                        && params[2] == "Ljava/util/HashMap;"
                        && params[3] == "Z"
                        && params[5] == "Ljava/lang/String;"
                        && params[6] == "I"
                    ) {
                        injectLaunchPrologue(method, impl)?.let {
                            entry.replaceMethod(cls, method, it)
                            modified++
                        }
                    } else if (method.returnType == "Z" && params.isEmpty()) {
                        injectEnabledPrologue(impl)?.let {
                            entry.replaceMethod(cls, method, it)
                            modified++
                        }
                    }
                }
                if (modified > 0) {
                    hits.addAndGet(modified)
                }
            }
            hits.get() == 0
        }

        val count = hits.get()
        if (count == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = "Не найден делегат голосового поиска ISearchDynamicService.",
                missingFingerprints = listOf(fpDynamicDelegate.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = count,
            details = "Перехвачен голосовой поиск TikTok (точек: $count -> VoiceSearchHook)",
        )
    }

    private fun containsStringConstant(cls: com.android.tools.smali.dexlib2.iface.ClassDef, target: String): Boolean {
        for (method in cls.methods) {
            val impl = method.implementation ?: continue
            for (insn in impl.instructions) {
                val ref = (insn as? ReferenceInstruction)?.reference as? StringReference ?: continue
                if (ref.string == target) return true
            }
        }
        return false
    }

    private fun injectLaunchPrologue(
        method: Method,
        impl: MethodImplementation,
    ): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        val already = insns.take(5).any {
            ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == VOICE_HOOK
        }
        if (already) return null

        val isStatic = (method.accessFlags and AccessFlags.STATIC.value) != 0
        val paramSlots = (if (isStatic) 0 else 1) + method.parameterTypes.size
        val localCount = impl.registerCount - paramSlots
        if (localCount < 4) return null

        val pBase = localCount + (if (isStatic) 0 else 1)
        val regActivity = pBase + 0
        val regFragment = pBase + 1
        val regCallback = pBase + 4
        val regSource = pBase + 5

        val mutable = MutableMethodImplementation(impl)
        val continueLabel = mutable.newLabelForIndex(0)
        val hookRef = ImmutableMethodReference(
            VOICE_HOOK,
            "onStartVoiceSearch",
            listOf("Ljava/lang/Object;", "Ljava/lang/Object;", "Ljava/lang/Object;", "Ljava/lang/String;"),
            "Z",
        )

        val prologue = listOf(
            BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 0, regActivity),
            BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 1, regFragment),
            BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 2, regCallback),
            BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 3, regSource),
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 4, 0, 1, 2, 3, 0, hookRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
            BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
            BuilderInstruction10x(Opcode.RETURN_VOID),
        )
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }

    private fun injectEnabledPrologue(impl: MethodImplementation): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        val insns = impl.instructions.toList()
        if (insns.isEmpty()) return null
        val already = insns.take(4).any {
            ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == VOICE_HOOK
        }
        if (already) return null
        if (impl.registerCount < 2) return null

        val mutable = MutableMethodImplementation(impl)
        val continueLabel = mutable.newLabelForIndex(0)
        val hookRef = ImmutableMethodReference(
            VOICE_HOOK,
            "forcedIsVoiceEnabled",
            emptyList(),
            "Ljava/lang/Boolean;",
        )
        val boolValRef = ImmutableMethodReference(
            "Ljava/lang/Boolean;",
            "booleanValue",
            emptyList(),
            "Z",
        )
        val prologue = listOf(
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, hookRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
            BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
            BuilderInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 0, 0, 0, 0, 0, boolValRef),
            BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
            BuilderInstruction11x(Opcode.RETURN, 0),
        )
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }
}
