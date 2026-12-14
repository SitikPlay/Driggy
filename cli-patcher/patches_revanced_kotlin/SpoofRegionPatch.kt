/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 * Опирается на концепцию смены региона MargyT (https://git.narez.xyz/narezany/MargyT, @narezany)
 * и API ReVanced Patcher. Лицензия: GNU General Public License v3.0 or later.
 */
@file:Suppress("unused")

package dev.driggy.revanced.patches.region

import app.revanced.patcher.extensions.InstructionExtensions.replaceInstruction
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/**
 * Пример ReVanced-патча (Kotlin): Смена региона приложения TikTok в Driggy.
 *
 * Заменяет системные вызовы TelephonyManager и SubscriptionManager на статические
 * методы `dev.driggy.tiktok.RegionInterceptor`. Конкретная страна берётся локально
 * на телефоне из файла `driggy.properties` без пересборки APK и без сетевых запросов.
 */
private const val TELEPHONY = "Landroid/telephony/TelephonyManager;"
private const val SUBSCRIPTION = "Landroid/telephony/SubscriptionManager;"
private const val INTERCEPTOR = "Ldev/driggy/tiktok/RegionInterceptor;"

private data class CallRedirect(
    val owner: String,
    val name: String,
    val origProto: String,
    val targetProto: String,
)

private val REGION_REDIRECTS = listOf(
    CallRedirect(TELEPHONY, "getSimCountryIso", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getNetworkCountryIso", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getSimOperator", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getNetworkOperator", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getSimOperatorName", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getNetworkOperatorName", "()Ljava/lang/String;", "($TELEPHONY)Ljava/lang/String;"),
    CallRedirect(TELEPHONY, "getSimState", "()I", "($TELEPHONY)I"),
    CallRedirect(TELEPHONY, "getSimState", "(I)I", "(${TELEPHONY}I)I"),
    CallRedirect(TELEPHONY, "hasIccCard", "()Z", "($TELEPHONY)Z"),
    CallRedirect(TELEPHONY, "isNetworkRoaming", "()Z", "($TELEPHONY)Z"),
    CallRedirect(TELEPHONY, "getPhoneCount", "()I", "($TELEPHONY)I"),
    CallRedirect(TELEPHONY, "getActiveModemCount", "()I", "($TELEPHONY)I"),
    CallRedirect(TELEPHONY, "getPhoneType", "()I", "($TELEPHONY)I"),
    CallRedirect(TELEPHONY, "getSimCarrierId", "()I", "($TELEPHONY)I"),
    CallRedirect(SUBSCRIPTION, "getActiveSubscriptionInfoCount", "()I", "($SUBSCRIPTION)I"),
    CallRedirect(SUBSCRIPTION, "getDefaultDataSubscriptionId", "()I", "()I"),
    CallRedirect(SUBSCRIPTION, "getDefaultVoiceSubscriptionId", "()I", "()I"),
    CallRedirect(SUBSCRIPTION, "getDefaultSmsSubscriptionId", "()I", "()I"),
    CallRedirect(SUBSCRIPTION, "getActiveDataSubscriptionId", "()I", "()I"),
)

val spoofRegionPatch = bytecodePatch(
    name = "Spoof region (Driggy)",
    description = "Локально подменяет страну SIM и оператора (MCC/MNC) через driggy.properties.",
) {
    execute {
        classes.forEach { classDef ->
            classDef.methods.forEach { method ->
                val instructions = method.implementation?.instructions ?: return@forEach
                val mutableMethod by lazy { proxy(classDef).mutableClass.findMutableMethodOf(method) }

                instructions.forEachIndexed { index, insn ->
                    if (insn.opcode != Opcode.INVOKE_VIRTUAL && insn.opcode != Opcode.INVOKE_STATIC) {
                        return@forEachIndexed
                    }
                    val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@forEachIndexed
                    val match = REGION_REDIRECTS.firstOrNull {
                        it.owner == ref.definingClass &&
                            it.name == ref.name &&
                            it.origProto == "(${ref.parameterTypes.joinToString("")})${ref.returnType}"
                    } ?: return@forEachIndexed

                    val regs = insn as FiveRegisterInstruction
                    val regList = (0 until regs.registerCount).joinToString(", ") { i ->
                        val regNum = when (i) {
                            0 -> regs.registerC
                            1 -> regs.registerD
                            2 -> regs.registerE
                            3 -> regs.registerF
                            else -> regs.registerG
                        }
                        "v$regNum"
                    }
                    mutableMethod.replaceInstruction(
                        index,
                        "invoke-static {$regList}, $INTERCEPTOR->${match.name}${match.targetProto}",
                    )
                }
            }
        }
    }
}
