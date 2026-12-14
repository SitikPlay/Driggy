/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.DexEntry

/**
 * Общие переиспользуемые хелперы для перенаправления вызовов, чтения полей и констант в dexlib2.
 */
internal object PatchHelpers {

    data class CallRedirect(
        val owner: String,
        val methodName: String,
        val origParams: List<String>,
        val returnType: String,
        val targetOwner: String,
        val targetName: String,
        val targetParams: List<String>,
        val isStatic: Boolean = false,
        val required: Boolean = false,
        val ownerMustMatchExactly: Boolean = true,
        val classAnchorString: String? = null,
        val definingClassFilter: String? = null,
    )

    data class FieldReadRedirect(
        val owner: String,
        val fieldName: String,
        val fieldType: String,
        val targetOwner: String,
        val targetName: String,
        val required: Boolean = false,
    )

    fun buildTargetMethodMask(dex: DexBackedDexFile, rules: List<CallRedirect>): BooleanArray? {
        val methodSection = dex.methodSection
        val count = methodSection.size
        if (count <= 0) return null

        val names = HashSet<String>(rules.size * 2)
        val exactOwners = HashSet<String>(rules.size)
        var anyWildcardOwner = false
        for (rule in rules) {
            names.add(rule.methodName)
            if (rule.ownerMustMatchExactly) {
                exactOwners.add(rule.owner)
            } else {
                anyWildcardOwner = true
            }
        }

        val mask = BooleanArray(count)
        var any = false
        for (idx in 0 until count) {
            val ref = methodSection[idx]
            if (ref.name in names && (anyWildcardOwner || ref.definingClass in exactOwners)) {
                mask[idx] = true
                any = true
            }
        }
        return if (any) mask else null
    }

    fun buildTargetFieldMask(dex: DexBackedDexFile, rules: List<FieldReadRedirect>): BooleanArray? {
        val fieldSection = dex.fieldSection
        val count = fieldSection.size
        if (count <= 0) return null

        val mask = BooleanArray(count)
        var any = false
        for (idx in 0 until count) {
            val ref = fieldSection[idx]
            if (rules.any { it.owner == ref.definingClass && it.fieldName == ref.name }) {
                mask[idx] = true
                any = true
            }
        }
        return if (any) mask else null
    }

    fun matchCallRule(
        insn: Instruction,
        rules: List<CallRedirect>,
        exactOwners: Set<String>?,
    ): CallRedirect? {
        val op = insn.opcode
        val isVirtualLike = op == Opcode.INVOKE_VIRTUAL || op == Opcode.INVOKE_VIRTUAL_RANGE ||
            op == Opcode.INVOKE_INTERFACE || op == Opcode.INVOKE_INTERFACE_RANGE
        val isStaticLike = op == Opcode.INVOKE_STATIC || op == Opcode.INVOKE_STATIC_RANGE
        if (!isVirtualLike && !isStaticLike) return null

        val ri = insn as? ReferenceInstruction ?: return null
        val mr = ri.reference as? MethodReference ?: return null
        if (exactOwners != null && mr.definingClass !in exactOwners) return null
        if (mr.definingClass.startsWith("Ldev/driggy/tiktok/")) return null

        val params = mr.parameterTypes
        for (rule in rules) {
            if (rule.isStatic != isStaticLike) continue
            if (rule.ownerMustMatchExactly && rule.owner != mr.definingClass) continue
            if (rule.methodName != mr.name) continue
            if (rule.returnType != mr.returnType) continue
            if (paramsEqual(params, rule.origParams)) return rule
        }
        return null
    }

    fun matchFieldReadRule(insn: Instruction, rules: List<FieldReadRedirect>): FieldReadRedirect? {
        val op = insn.opcode
        if (op != Opcode.IGET_OBJECT && op != Opcode.IGET) return null
        val ri = insn as? ReferenceInstruction ?: return null
        val fr = ri.reference as? FieldReference ?: return null
        return rules.firstOrNull {
            it.owner == fr.definingClass && it.fieldName == fr.name && it.fieldType == fr.type
        }
    }

    fun rewriteCallInstruction(
        mutable: MutableMethodImplementation,
        hitIdx: Int,
        rule: CallRedirect,
    ): Boolean {
        val insn = mutable.instructions[hitIdx]
        val newRef = ImmutableMethodReference(
            rule.targetOwner,
            rule.targetName,
            rule.targetParams,
            rule.returnType,
        )
        val replacement = when (insn) {
            is FiveRegisterInstruction -> BuilderInstruction35c(
                Opcode.INVOKE_STATIC,
                insn.registerCount,
                insn.registerC,
                insn.registerD,
                insn.registerE,
                insn.registerF,
                insn.registerG,
                newRef,
            )
            is RegisterRangeInstruction -> BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE,
                insn.startRegister,
                insn.registerCount,
                newRef,
            )
            else -> return false
        }
        mutable.replaceInstruction(hitIdx, replacement)
        return true
    }

    /**
     * Заменяет {@code iget / iget-object vA, vB, field} двумя инструкциями:
     * {@code invoke-static {vB}, target(Owner)FieldType} + {@code move-result(-object) vA}.
     * Вызовы должны применяться в убывающем порядке индексов!
     */
    fun rewriteFieldReadDescending(
        mutable: MutableMethodImplementation,
        hitIdx: Int,
        rule: FieldReadRedirect,
    ): Boolean {
        val insn = mutable.instructions[hitIdx] as? TwoRegisterInstruction ?: return false
        val newRef = ImmutableMethodReference(
            rule.targetOwner,
            rule.targetName,
            listOf(rule.owner),
            rule.fieldType,
        )
        val invokeInsn = BuilderInstruction35c(
            Opcode.INVOKE_STATIC,
            1,
            insn.registerB,
            0, 0, 0, 0,
            newRef,
        )
        val moveOp = if (rule.fieldType.startsWith("L") || rule.fieldType.startsWith("[")) {
            Opcode.MOVE_RESULT_OBJECT
        } else {
            Opcode.MOVE_RESULT
        }
        mutable.replaceInstruction(hitIdx, invokeInsn)
        mutable.addInstruction(hitIdx + 1, BuilderInstruction11x(moveOp, insn.registerA))
        return true
    }

    fun classContainsStringLiteral(cls: ClassDef, needle: String): Boolean {
        for (method in cls.methods) {
            val impl = method.implementation ?: continue
            for (insn in impl.instructions) {
                if (insn is ReferenceInstruction) {
                    val ref = insn.reference
                    if (ref is StringReference && ref.string == needle) return true
                }
            }
        }
        return false
    }

    fun rewriteSimpleCallRedirects(
        entry: DexEntry,
        rules: List<CallRedirect>,
        exactOwners: Set<String>?,
        localHits: MutableMap<String, Int>,
        skipClassPredicate: (ClassDef) -> Boolean = { it.type.startsWith("Ldev/driggy/tiktok/") },
    ): Pair<Pair<Int, Int>, Int> {
        val dexFile = entry.dexFile()
        val mask = buildTargetMethodMask(dexFile, rules) ?: return (0 to 0) to 0

        var classes = 0
        var methods = 0
        var replacements = 0

        for (cls in entry.classes()) {
            classes++
            if (skipClassPredicate(cls)) continue

            // Фильтр по строкам-якорям или точному классу, если правила требуют этого
            var classMatchesAnyRule = true
            if (rules.all { it.definingClassFilter != null || it.classAnchorString != null }) {
                val filtered = rules.filter { r ->
                    (r.definingClassFilter == null || r.definingClassFilter == cls.type) &&
                        (r.classAnchorString == null || classContainsStringLiteral(cls, r.classAnchorString))
                }
                if (filtered.isEmpty()) classMatchesAnyRule = false
            }
            if (!classMatchesAnyRule) continue

            val applicableRules = rules.filter { r ->
                (r.definingClassFilter == null || r.definingClassFilter == cls.type) &&
                    (r.classAnchorString == null || classContainsStringLiteral(cls, r.classAnchorString))
            }
            if (applicableRules.isEmpty()) continue

            for (method: Method in cls.methods) {
                methods++
                val impl = method.implementation ?: continue
                if (!FastDexMethodScanner.mightContainInvokeTarget(impl, mask)) continue

                var matched: MutableList<Pair<Int, CallRedirect>>? = null
                var idx = 0
                for (insn in impl.instructions) {
                    val rule = matchCallRule(insn, applicableRules, exactOwners)
                    if (rule != null) {
                        if (matched == null) matched = ArrayList(4)
                        matched.add(idx to rule)
                    }
                    idx++
                }
                val hits = matched ?: continue
                val mutable = MutableMethodImplementation(impl)
                var changed = false
                for ((hitIdx, rule) in hits) {
                    if (rewriteCallInstruction(mutable, hitIdx, rule)) {
                        val key = "${rule.owner}->${rule.methodName}"
                        localHits[key] = (localHits[key] ?: 0) + 1
                        replacements++
                        changed = true
                    }
                }
                if (changed) {
                    entry.replaceMethod(cls, method, mutable)
                }
            }
        }
        return (classes to methods) to replacements
    }

    fun paramsEqual(actual: List<CharSequence>, expected: List<String>): Boolean {
        if (actual.size != expected.size) return false
        for (i in actual.indices) {
            if (actual[i].toString() != expected[i]) return false
        }
        return true
    }
}
