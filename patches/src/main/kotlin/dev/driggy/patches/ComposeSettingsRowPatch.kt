/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Архитектура встраивания строки настроек в Compose-экран TikTok адаптирована из MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany, @ttcuz) и реализована через
 * динамические отпечатки байткода на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11n
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21s
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.DexEntry
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * Встраивает пункт «Driggy» как нативную Compose-строку в первую карточку меню настроек TikTok
 * («Активность» -> прямо над «Управление публикациями») на основе отпечатков `DisplayVM` и `ManagePostsVM`.
 *
 * Если на новой версии TikTok структура Compose-строк изменится, патч возвращает мягкое предупреждение,
 * и расширение автоматически переходит на тематическую кнопку в верхней панели экрана настроек.
 */
object ComposeSettingsRowPatch : BytecodePatch {

    private const val DISPLAY_VM =
        "Lcom/ss/android/ugc/aweme/setting/ui/rvmpcompose/group/content/cell/DisplayVM;"
    private const val MANAGE_POSTS_VM =
        "Lcom/ss/android/ugc/aweme/setting/ui/rvmpcompose/group/top/cell/ManagePostsVM;"
    private const val HELPER = "Ldev/driggy/tiktok/DriggyComposeRow;"
    private const val CLONED_METHOD_NAME = "driggyCell"

    private val titleRef = ImmutableMethodReference(HELPER, "title", emptyList(), "Ljava/lang/String;")
    private val iconPainterRef = ImmutableMethodReference(HELPER, "iconPainter", emptyList(), "Ljava/lang/Object;")
    private val againRef = ImmutableMethodReference(
        HELPER, "again", listOf("Ljava/lang/Object;", "Z", "Z", "I"), "Ljava/lang/Object;",
    )
    private val drawRef = ImmutableMethodReference(
        HELPER, "draw", listOf("Z", "Ljava/lang/Object;"), "Z",
    )
    private val function2Type = ImmutableTypeReference("Lkotlin/jvm/functions/Function2;")

    private val fpDisplayCell = Fingerprint(
        name = "ComposeDisplayCell",
        description = "Compose-компонент строки настроек (DisplayVM)",
        required = false,
    )

    private val fpManagePosts = Fingerprint(
        name = "ComposeTopGroupManagePosts",
        description = "Группа настроек с ManagePostsVM",
        required = false,
    )

    override val id: String = "compose-settings-row"
    override val name: String = "Нативная строка Driggy в меню настроек"
    override val description: String =
        "Клонирует Compose-строку настроек TikTok и добавляет пункт Driggy прямо в первую группу меню."
    override val fingerprints: List<Fingerprint> = listOf(fpDisplayCell, fpManagePosts)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val cellCloned = AtomicInteger(0)
        val groupHooked = AtomicInteger(0)
        val missing = mutableListOf<String>()

        // Шаг 1: ищем и клонируем Compose-строку настроек рядом с DisplayVM.
        context.forEachDex(quickByteMarkers = listOf("group/content/cell/DisplayVM;"), parallelism = 4) { entry ->
            val dex = entry.dexFile()
            for (cls in entry.classes()) {
                val vmMethod = cls.methods.firstOrNull { m ->
                    val p = m.parameterTypes
                    p.size >= 4 && p[0].toString() == "Z" && p[1].toString() == "Z" &&
                        p[2].toString() == DISPLAY_VM && m.returnType == "V"
                } ?: continue

                val composerType = vmMethod.parameterTypes[3].toString()
                val cellMethod = cls.methods.firstOrNull { m ->
                    val p = m.parameterTypes
                    (m.accessFlags and AccessFlags.STATIC.value) != 0 &&
                        p.size == 5 &&
                        p[1].toString() == "Z" &&
                        p[2].toString() == "Z" &&
                        p[3].toString() == composerType &&
                        p[4].toString() == "I" &&
                        m.returnType == "V"
                } ?: continue

                val stateType = cellMethod.parameterTypes[0].toString()
                if (cls.methods.any { it.name == CLONED_METHOD_NAME }) {
                    cellCloned.incrementAndGet()
                    recordMeta(context, cls.type, stateType)
                    continue
                }

                val cloned = buildDriggyCellMethod(context, cellMethod, stateType, composerType) ?: continue
                entry.addMethod(cls, cloned)
                recordMeta(context, cls.type, stateType)
                cellCloned.incrementAndGet()
            }
            true
        }

        if (cellCloned.get() == 0) {
            missing.add(fpDisplayCell.name)
        }

        // Шаг 2: только если клон ячейки создан, вставляем её отрисовку перед ManagePostsVM.
        if (cellCloned.get() > 0) {
            context.forEachDex(quickByteMarkers = listOf("group/top/cell/ManagePostsVM;"), parallelism = 4) { entry ->
                for (cls in entry.classes()) {
                    for (method in cls.methods) {
                        val impl = method.implementation ?: continue
                        var hookIdx = -1
                        var firstReg = -1
                        var composerReg = -1

                        var idx = 0
                        for (insn in impl.instructions) {
                            if (insn.opcode == Opcode.INVOKE_STATIC || insn.opcode == Opcode.INVOKE_STATIC_RANGE) {
                                val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference
                                if (mr != null && mr.parameterTypes.size >= 4 &&
                                    mr.parameterTypes[0].toString() == "Z" &&
                                    mr.parameterTypes[1].toString() == "Z" &&
                                    mr.parameterTypes[2].toString() == MANAGE_POSTS_VM
                                ) {
                                    when (insn) {
                                        is RegisterRangeInstruction -> {
                                            hookIdx = idx
                                            firstReg = insn.startRegister
                                            composerReg = insn.startRegister + 3
                                        }
                                        is FiveRegisterInstruction -> {
                                            hookIdx = idx
                                            firstReg = insn.registerC
                                            composerReg = insn.registerF
                                        }
                                    }
                                    break
                                }
                            }
                            idx++
                        }

                        if (hookIdx < 0 || firstReg < 0 || firstReg >= 16 || composerReg < 0 || composerReg >= 16) {
                            continue
                        }

                        val alreadyHooked = impl.instructions.any { ins ->
                            ((ins as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == HELPER
                        }
                        if (alreadyHooked) {
                            groupHooked.incrementAndGet()
                            continue
                        }

                        val mutable = MutableMethodImplementation(impl)
                        mutable.addInstruction(
                            hookIdx,
                            BuilderInstruction35c(Opcode.INVOKE_STATIC, 2, firstReg, composerReg, 0, 0, 0, drawRef),
                        )
                        mutable.addInstruction(
                            hookIdx + 1,
                            BuilderInstruction11x(Opcode.MOVE_RESULT, firstReg),
                        )
                        entry.replaceMethod(cls, method, mutable)
                        groupHooked.incrementAndGet()
                    }
                }
                true
            }
        }

        if (groupHooked.get() == 0) {
            missing.add(fpManagePosts.name)
        }

        val cells = cellCloned.get()
        val groups = groupHooked.get()
        if (cells == 0 || groups == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.WARNING_PARTIAL,
                replacements = cells + groups,
                details = "Compose-строка не найдена (cell=$cells, group=$groups) — активна резервная кнопка настроек",
                missingFingerprints = missing,
            )
        }

        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = cells + groups,
            details = "Строка Driggy встроена в первую карточку меню TikTok (cell=$cells, group=$groups)",
        )
    }

    private fun buildDriggyCellMethod(
        context: PatchExecutionContext,
        orig: Method,
        stateType: String,
        composerType: String,
    ): ImmutableMethod? {
        val impl = orig.implementation ?: return null
        val insns = impl.instructions.toList()

        // 1) Ищем чтение строки заголовка: invoke-static(I, Composer)String
        val titleCallIdx = insns.indexOfFirst { ins ->
            (ins.opcode == Opcode.INVOKE_STATIC || ins.opcode == Opcode.INVOKE_STATIC_RANGE) &&
                ((ins as? ReferenceInstruction)?.reference as? MethodReference)?.let { mr ->
                    mr.returnType == "Ljava/lang/String;" &&
                        mr.parameterTypes.size == 2 &&
                        mr.parameterTypes[0].toString() == "I" &&
                        mr.parameterTypes[1].toString() == composerType
                } == true
        }
        if (titleCallIdx < 0) return null

        // 2) Ищем создание recompose lambda: invoke-direct*(AwS*, state, Z, Z, I, I)
        val lambdaInitIdx = insns.indexOfFirst { ins ->
            (ins.opcode == Opcode.INVOKE_DIRECT || ins.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                ((ins as? ReferenceInstruction)?.reference as? MethodReference)?.let { mr ->
                    mr.definingClass.startsWith("Lkotlin/jvm/internal/AwS") &&
                        mr.name == "<init>" &&
                        mr.parameterTypes.size == 5 &&
                        mr.parameterTypes[0].toString() == stateType &&
                        mr.parameterTypes[1].toString() == "Z" &&
                        mr.parameterTypes[2].toString() == "Z" &&
                        mr.parameterTypes[3].toString() == "I" &&
                        mr.parameterTypes[4].toString() == "I"
                } == true
        }
        if (lambdaInitIdx < 0) return null

        val iputIdx = (lambdaInitIdx + 1 until insns.size).firstOrNull { idx ->
            insns[idx].opcode == Opcode.IPUT_OBJECT
        } ?: return null
        val destReg = (insns[iputIdx] as TwoRegisterInstruction).registerA

        val lambdaType = ((insns[lambdaInitIdx] as ReferenceInstruction).reference as MethodReference).definingClass
        val newInstanceIdx = (lambdaInitIdx downTo 0).firstOrNull { idx ->
            insns[idx].opcode == Opcode.NEW_INSTANCE &&
                ((insns[idx] as ReferenceInstruction).reference.toString() == lambdaType)
        } ?: return null

        val initInsn = insns[lambdaInitIdx]
        val stateArgRangeStart = when (initInsn) {
            is RegisterRangeInstruction -> initInsn.startRegister + 1
            else -> return null
        }

        // 3) Меняем левую иконку строки (♫) на векторную аватарку Driggy (LX/0old; обертка над Drawable).
        var iconSgetIdx = -1
        var iconInvokeIdx = -1
        var iconMoveIdx = -1
        var iconDestReg = -1
        var painterReturnType = ""
        for (i in 1 until insns.size - 1) {
            val inv = insns[i]
            val mv = insns[i + 1]
            if ((inv.opcode == Opcode.INVOKE_STATIC || inv.opcode == Opcode.INVOKE_STATIC_RANGE) &&
                mv.opcode == Opcode.MOVE_RESULT_OBJECT &&
                mv is OneRegisterInstruction
            ) {
                val mr = (inv as ReferenceInstruction).reference as? MethodReference ?: continue
                if (mr.parameterTypes.size != 2 || mr.parameterTypes[1].toString() != composerType) continue
                val enumType = mr.parameterTypes[0].toString()
                if (!enumType.startsWith("L") || !mr.returnType.startsWith("L")) continue
                val backMatch = ((i - 1) downTo maxOf(0, i - 4)).firstOrNull { j ->
                    insns[j].opcode == Opcode.SGET_OBJECT &&
                        ((insns[j] as? ReferenceInstruction)?.reference as? FieldReference)?.type == enumType
                } ?: continue
                iconSgetIdx = backMatch
                iconInvokeIdx = i
                iconMoveIdx = i + 1
                iconDestReg = mv.registerA
                painterReturnType = mr.returnType
                break
            }
        }

        val mutable = MutableMethodImplementation(impl)

        // Замены 1:1 (без сдвига индексов)
        mutable.replaceInstruction(
            titleCallIdx,
            BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, titleRef),
        )

        val painterTypeRef = if (painterReturnType.isNotEmpty()) {
            ImmutableTypeReference(painterReturnType)
        } else {
            null
        }
        val canReplaceIconAdjacent = iconInvokeIdx >= 0 &&
            iconSgetIdx == iconInvokeIdx - 1 &&
            iconMoveIdx == iconInvokeIdx + 1 &&
            iconDestReg >= 0 &&
            painterTypeRef != null

        if (canReplaceIconAdjacent) {
            mutable.replaceInstruction(
                iconSgetIdx,
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, iconPainterRef),
            )
            mutable.replaceInstruction(iconInvokeIdx, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, iconDestReg))
            mutable.replaceInstruction(iconMoveIdx, BuilderInstruction21c(Opcode.CHECK_CAST, iconDestReg, painterTypeRef!!))
            context.runtimeProps["compose.painter"] = descToJavaName(painterReturnType)
        } else if (iconInvokeIdx >= 0 && iconDestReg >= 0 && painterTypeRef != null && lambdaInitIdx < iconSgetIdx) {
            mutable.replaceInstruction(iconSgetIdx, BuilderInstruction10x(Opcode.NOP))
            mutable.replaceInstruction(
                iconInvokeIdx,
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, iconPainterRef),
            )
            mutable.replaceInstruction(iconMoveIdx, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, iconDestReg))
            mutable.addInstruction(iconMoveIdx + 1, BuilderInstruction21c(Opcode.CHECK_CAST, iconDestReg, painterTypeRef))
            context.runtimeProps["compose.painter"] = descToJavaName(painterReturnType)
        }

        // Убираем new-instance -> const/4 (или const/16) vDest, 0, затем заменяем invoke-direct/range
        val zeroInsn = if (destReg < 16) {
            BuilderInstruction11n(Opcode.CONST_4, destReg, 0)
        } else {
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21s(Opcode.CONST_16, destReg, 0)
        }
        mutable.replaceInstruction(newInstanceIdx, zeroInsn)
        mutable.replaceInstruction(
            lambdaInitIdx,
            BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, stateArgRangeStart, 4, againRef),
        )
        mutable.addInstruction(lambdaInitIdx + 1, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, destReg))
        mutable.addInstruction(lambdaInitIdx + 2, BuilderInstruction21c(Opcode.CHECK_CAST, destReg, function2Type))

        return ImmutableMethod(
            orig.definingClass,
            CLONED_METHOD_NAME,
            orig.parameters,
            orig.returnType,
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            orig.annotations,
            orig.hiddenApiRestrictions,
            ImmutableMethodImplementation.of(mutable),
        )
    }

    private fun recordMeta(context: PatchExecutionContext, cellDesc: String, stateDesc: String) {
        context.runtimeProps["compose.cell"] = descToJavaName(cellDesc)
        context.runtimeProps["compose.state"] = descToJavaName(stateDesc)
        context.runtimeProps["compose.method"] = CLONED_METHOD_NAME
    }

    private fun descToJavaName(desc: String): String =
        desc.removePrefix("L").removeSuffix(";").replace('/', '.')
}
