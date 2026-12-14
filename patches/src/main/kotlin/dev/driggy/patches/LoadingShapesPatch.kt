/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Критерий поиска целевого индикатора загрузки (PorterDuffXfermode + setProgressBarInfo)
 * опирается на MargyT (https://git.narez.xyz/narezany/MargyT, @narezany); реализация
 * отпечатка и самого перехватчика написана для Driggy на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * Заменяет двойные индикаторы загрузки TikTok (два шарика на базе `PorterDuffXfermode` + `setProgressBarInfo`)
 * на морфящиеся фигуры Material 3 Expressive ([dev.driggy.tiktok.LoadingHook]).
 */
object LoadingShapesPatch : BytecodePatch {

    private const val VIEW_TYPE = "Landroid/view/View;"
    private const val XFERMODE_TYPE = "Landroid/graphics/PorterDuffXfermode;"
    private const val CANVAS_TYPE = "Landroid/graphics/Canvas;"
    private const val LOADING_HOOK = "Ldev/driggy/tiktok/LoadingHook;"

    private val drawRef = ImmutableMethodReference(
        LOADING_HOOK,
        "draw",
        listOf(VIEW_TYPE, CANVAS_TYPE),
        "Z",
    )

    private val fpLoaderViews = Fingerprint(
        name = "DualBallLoadingViews",
        description = "View с полем PorterDuffXfermode и методом setProgressBarInfo(I)V",
        required = false,
    )

    override val id: String = "loading-shapes"
    override val name: String = "Загрузка с фигурами Material You"
    override val description: String =
        "Перехватывает onDraw(Canvas) индикаторов загрузки TikTok для отрисовки морфящихся фигур."
    override val fingerprints: List<Fingerprint> = listOf(fpLoaderViews)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val hooked = AtomicInteger(0)

        context.forEachDex(quickByteMarkers = listOf("setProgressBarInfo"), parallelism = 4) { entry ->
            for (cls in entry.classes()) {
                if (cls.superclass != VIEW_TYPE) continue
                val hasXfermode = cls.fields.any { it.type == XFERMODE_TYPE }
                if (!hasXfermode) continue
                val hasProgressSetter = cls.methods.any { m ->
                    m.name == "setProgressBarInfo" &&
                        m.parameterTypes.size == 1 &&
                        m.parameterTypes[0].toString() == "I" &&
                        m.returnType == "V"
                }
                if (!hasProgressSetter) continue

                val onDraw = cls.methods.firstOrNull { m ->
                    m.name == "onDraw" &&
                        m.parameterTypes.size == 1 &&
                        m.parameterTypes[0].toString() == CANVAS_TYPE &&
                        m.returnType == "V"
                } ?: continue

                val impl = onDraw.implementation ?: continue
                // Требуем хотя бы 1 локальный регистр (v0 < 16) для результата LoadingHook.draw.
                if (impl.registerCount < 3) continue
                if (impl.tryBlocks.any { it.startCodeAddress == 0 }) continue

                val alreadyHooked = impl.instructions.take(4).any { ins ->
                    ((ins as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == LOADING_HOOK
                }
                if (alreadyHooked) {
                    hooked.incrementAndGet()
                    continue
                }

                val thisReg = impl.registerCount - 2
                val mutable = MutableMethodImplementation(impl)
                val continueLabel = mutable.newLabelForIndex(0)

                val prologue = listOf(
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, thisReg, 2, drawRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
                    BuilderInstruction21t(Opcode.IF_EQZ, 0, continueLabel),
                    BuilderInstruction10x(Opcode.RETURN_VOID),
                )
                for (i in prologue.indices) {
                    mutable.addInstruction(i, prologue[i])
                }
                entry.replaceMethod(cls, onDraw, mutable)
                hooked.incrementAndGet()
            }
            true
        }

        val count = hooked.get()
        if (count == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.WARNING_PARTIAL,
                replacements = 0,
                details = "Индикаторы загрузки с PorterDuffXfermode не найдены",
                missingFingerprints = listOf(fpLoaderViews.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = count,
            details = "Фигуры Material You подключены к $count индикаторам загрузки TikTok",
        )
    }
}
