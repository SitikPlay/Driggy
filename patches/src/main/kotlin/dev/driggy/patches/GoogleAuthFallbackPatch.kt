/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Приём отключения нативного GoogleAuth (возврат к web-входу на переподписанном APK)
 * заимствован из MargyT (https://git.narez.xyz/narezany/MargyT, @narezany)
 * и реализован через отпечаток dexlib2.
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
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome

/**
 * Патч 3A: совместимость входа через Google (AppAuth fallback) на переподписанном APK.
 *
 * Обычный вход TikTok (логин, почта или телефон + пароль) не затрагивается.
 * Перехватывается метод проверки доступности Google Play Services провайдера:
 * когда настройка включена (по умолчанию), возвращает false для штатного браузерного OAuth;
 * при выключении переключателя в настройках Driggy вызывает оригинальную проверку.
 */
object GoogleAuthFallbackPatch : BytecodePatch {

    private const val ORIG_METHOD_NAME = "driggyOrigIsAvailable"
    private const val HOOK_CONFIG_CLASS = "Ldev/driggy/tiktok/DriggyConfig;"

    private val googleAuthFingerprint = Fingerprint(
        name = "GoogleAuth.isAvailable",
        description = "Метод проверки доступности Google Play Services Auth (переключает на AppAuth fallback)",
        required = true,
        classDescriptorPredicate = { descriptor ->
            descriptor == "Lcom/bytedance/lobby/google/GoogleAuth;" || descriptor.endsWith("/GoogleAuth;")
        },
        methodName = "isAvailable",
        parameters = emptyList(),
        returnType = "Z",
    )

    override val id: String = "google_auth"
    override val name: String = "Вход через Google (AppAuth fallback)"
    override val description: String =
        "Всегда включён: переводит GoogleAuth.isAvailable() в false, чтобы работал вход через Google на переподписанном APK."
    override val fingerprints: List<Fingerprint> = listOf(googleAuthFingerprint)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        var classesScanned = 0
        var methodsScanned = 0
        var count = 0
        var firstMatchSummary: String? = null

        context.forEachDex(quickByteMarkers = listOf("GoogleAuth")) { entry ->
            val dex = entry.dexFile()
            val hasGoogleAuthType = dex.typeSection.any { type ->
                type == "Lcom/bytedance/lobby/google/GoogleAuth;" || type.endsWith("/GoogleAuth;")
            }
            if (!hasGoogleAuthType) {
                return@forEachDex true
            }

            for (cls in entry.classes()) {
                classesScanned++
                if (!googleAuthFingerprint.evaluateClass(cls)) continue
                for (method in cls.methods) {
                    methodsScanned++
                    val hit = googleAuthFingerprint.matchMethod(entry.name, cls, method) ?: continue
                    patchClassWithToggleableAuth(entry, hit.classDef, hit.method)
                    if (firstMatchSummary == null) {
                        firstMatchSummary = "${cls.type} в ${entry.name}"
                    }
                    count++
                }
            }
            count == 0
        }

        if (count == 0) {
            val lobbyFallbackExists = context.anyDexContainsAscii("google_web")
            val extraHint = if (lobbyFallbackExists) {
                " Строка 'google_web' найдена, но реализация класса GoogleAuth отсутствует в загруженных DEX (возможно, неполный split APK без feature-модуля или класс изменён в новой версии)."
            } else {
                ""
            }
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = googleAuthFingerprint.explainFailure(classesScanned, methodsScanned) + extraHint,
                missingFingerprints = listOf(googleAuthFingerprint.name),
            )
        }

        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = count,
            details = "Отпечаток '${googleAuthFingerprint.name}' применён ($firstMatchSummary).",
        )
    }

    private fun patchClassWithToggleableAuth(
        entry: dev.driggy.core.DexEntry,
        cls: ClassDef,
        method: Method,
    ) {
        val isStatic = AccessFlags.STATIC.isSet(method.accessFlags)
        val origImpl = method.implementation
        if (origImpl == null) {
            val impl = MutableMethodImplementation(1)
            impl.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 0))
            impl.addInstruction(BuilderInstruction11x(Opcode.RETURN, 0))
            entry.replaceMethod(cls, method, impl)
            return
        }

        if (cls.methods.none { it.name == ORIG_METHOD_NAME && it.parameters.isEmpty() && it.returnType == "Z" }) {
            val origFlags = (method.accessFlags and (AccessFlags.STATIC.value or AccessFlags.SYNCHRONIZED.value)) or
                AccessFlags.PRIVATE.value
            val cloned = ImmutableMethod(
                cls.type,
                ORIG_METHOD_NAME,
                emptyList(),
                "Z",
                origFlags,
                method.annotations,
                method.hiddenApiRestrictions,
                origImpl,
            )
            entry.addMethod(cls, cloned)
        }

        val totalRegs = if (isStatic) 1 else 2 // v0 = результат/флаг, v1 = p0 (this) при !isStatic
        val impl = MutableMethodImplementation(totalRegs)
        val origRef = ImmutableMethodReference(cls.type, ORIG_METHOD_NAME, emptyList(), "Z")
        if (isStatic) {
            impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, origRef))
        } else {
            val thisReg = totalRegs - 1
            impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_DIRECT, 1, thisReg, 0, 0, 0, 0, origRef))
        }
        impl.addInstruction(BuilderInstruction11x(Opcode.MOVE_RESULT, 0))
        impl.addInstruction(BuilderInstruction11x(Opcode.RETURN, 0))

        // Ставим метку на оригинальный вызов (индекс 0) и вставляем пролог перед ним.
        val callOrigLabel = impl.newLabelForIndex(0)
        val prologue = listOf(
            BuilderInstruction35c(
                Opcode.INVOKE_STATIC,
                0,
                0,
                0,
                0,
                0,
                0,
                ImmutableMethodReference(HOOK_CONFIG_CLASS, "googleAuthFallback", emptyList(), "Z"),
            ),
            BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
            BuilderInstruction21t(Opcode.IF_EQZ, 0, callOrigLabel),
            BuilderInstruction11n(Opcode.CONST_4, 0, 0),
            BuilderInstruction11x(Opcode.RETURN, 0),
        )
        for (i in prologue.indices) {
            impl.addInstruction(i, prologue[i])
        }

        entry.replaceMethod(cls, method, impl)
    }
}
