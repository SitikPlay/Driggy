/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * Результат проверки одного отпечатка (fingerprint) в DEX-файлах.
 */
data class FingerprintMatch(
    val dexName: String,
    val classDef: ClassDef,
    val method: Method,
    val instructionIndices: List<Int>,
)

/**
 * Описание отпечатка для поиска целевого класса/метода без жёстких обфусцированных имён.
 *
 * Позволяет искать как точные реализации методов (по строкам, опкодам, параметрам,
 * возвращаемому типу и вызываемым API), так и все места вызова системных API.
 */
data class Fingerprint(
    val name: String,
    val description: String,
    val required: Boolean = true,
    val classDescriptorPredicate: ((String) -> Boolean)? = null,
    val methodName: String? = null,
    val returnType: String? = null,
    val parameters: List<String>? = null,
    val requiredStrings: List<String> = emptyList(),
    val requiredMethodRefs: List<String> = emptyList(),
    val opcodeSequence: List<Opcode> = emptyList(),
    val instructionMatcher: ((Instruction) -> Boolean)? = null,
) {
    fun evaluateClass(classDef: ClassDef): Boolean {
        return classDescriptorPredicate?.invoke(classDef.type) ?: true
    }

    fun matchMethod(dexName: String, classDef: ClassDef, method: Method): FingerprintMatch? {
        if (methodName != null && method.name != methodName) return null
        if (returnType != null && method.returnType != returnType) return null
        if (parameters != null && !paramsEqual(method.parameterTypes, parameters)) return null

        val impl = method.implementation ?: return null

        val needsList = requiredStrings.isNotEmpty() || requiredMethodRefs.isNotEmpty() || opcodeSequence.isNotEmpty()
        if (!needsList) {
            val matcher = instructionMatcher
                ?: return FingerprintMatch(dexName, classDef, method, emptyList())
            var matchedIndices: MutableList<Int>? = null
            var idx = 0
            for (insn in impl.instructions) {
                if (matcher.invoke(insn)) {
                    if (matchedIndices == null) matchedIndices = ArrayList(4)
                    matchedIndices.add(idx)
                }
                idx++
            }
            val hit = matchedIndices ?: return null
            return FingerprintMatch(dexName, classDef, method, hit)
        }

        val instructions = impl.instructions.toList()

        if (requiredStrings.isNotEmpty()) {
            val foundStrings = HashSet<String>()
            for (insn in instructions) {
                if (insn is ReferenceInstruction) {
                    val ref = insn.reference
                    if (ref is StringReference) {
                        foundStrings.add(ref.string)
                    }
                }
            }
            if (!requiredStrings.all { it in foundStrings }) return null
        }

        if (requiredMethodRefs.isNotEmpty()) {
            val foundRefs = HashSet<String>()
            for (insn in instructions) {
                if (insn is ReferenceInstruction) {
                    val ref = insn.reference
                    if (ref is MethodReference) {
                        foundRefs.add(formatMethodRef(ref))
                    }
                }
            }
            if (!requiredMethodRefs.all { req -> foundRefs.any { it.contains(req) } }) {
                return null
            }
        }

        if (opcodeSequence.isNotEmpty() && !containsOpcodeSubsequence(instructions, opcodeSequence)) {
            return null
        }

        val matchedIndices = if (instructionMatcher != null) {
            instructions.mapIndexedNotNull { idx, insn ->
                if (instructionMatcher.invoke(insn)) idx else null
            }
        } else {
            emptyList()
        }

        if (instructionMatcher != null && matchedIndices.isEmpty()) {
            return null
        }

        return FingerprintMatch(
            dexName = dexName,
            classDef = classDef,
            method = method,
            instructionIndices = matchedIndices,
        )
    }

    fun explainFailure(scannedClasses: Int, scannedMethods: Int): String {
        val parts = mutableListOf<String>()
        if (methodName != null) parts += "метод=$methodName"
        if (returnType != null) parts += "возврат=$returnType"
        if (parameters != null) parts += "параметры=${parameters.joinToString(",")}"
        if (requiredStrings.isNotEmpty()) parts += "строки=${requiredStrings.joinToString(",")}"
        if (requiredMethodRefs.isNotEmpty()) parts += "вызовы=${requiredMethodRefs.joinToString(",")}"
        if (opcodeSequence.isNotEmpty()) parts += "опкоды=${opcodeSequence.joinToString("->") { it.name }}"
        val criteria = if (parts.isEmpty()) "критерий инструкций" else parts.joinToString("; ")
        return "Отпечаток '$name' не найден ($criteria; проверено классов: $scannedClasses, методов: $scannedMethods)."
    }

    companion object {
        fun paramsEqual(actual: List<CharSequence>, expected: List<String>): Boolean {
            if (actual.size != expected.size) return false
            for (i in actual.indices) {
                if (actual[i].toString() != expected[i]) return false
            }
            return true
        }

        fun formatMethodRef(ref: MethodReference): String {
            val params = ref.parameterTypes.joinToString("")
            return "${ref.definingClass}->${ref.name}($params)${ref.returnType}"
        }

        private fun containsOpcodeSubsequence(
            instructions: List<Instruction>,
            pattern: List<Opcode>,
        ): Boolean {
            if (pattern.size > instructions.size) return false
            for (start in 0..(instructions.size - pattern.size)) {
                var ok = true
                for (offset in pattern.indices) {
                    if (instructions[start + offset].opcode != pattern[offset]) {
                        ok = false
                        break
                    }
                }
                if (ok) return true
            }
            return false
        }
    }
}
