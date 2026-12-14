/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Перехват TelephonyManager/SubscriptionManager/SystemProperties/Locale опирается
 * на концепцию смены региона из MargyT (https://git.narez.xyz/narezany/MargyT, @narezany)
 * и переписан с нуля на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Патч смены региона на базе отпечатков dexlib2.
 *
 * Перехватывает:
 * - TelephonyManager (ISO страны, MCC+MNC, оператор, статус SIM, количество модемов)
 * - SubscriptionManager и SubscriptionInfo (подписки, MCC/MNC, ISO)
 * - android.os.SystemProperties.get для ключей gsm.*
 * - java.util.Locale.getCountry() (без изменения языка интерфейса!)
 */
object SpoofRegionPatch : BytecodePatch {

    private const val TELEPHONY = "Landroid/telephony/TelephonyManager;"
    private const val SUBSCRIPTIONS = "Landroid/telephony/SubscriptionManager;"
    private const val SUB_INFO = "Landroid/telephony/SubscriptionInfo;"
    private const val SYS_PROPS = "Landroid/os/SystemProperties;"
    private const val LOCALE = "Ljava/util/Locale;"
    private const val INTERCEPTOR = "Ldev/driggy/tiktok/RegionInterceptor;"

    private val redirects = listOf(
        PatchHelpers.CallRedirect(TELEPHONY, "getSimCountryIso", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSimCountryIso", listOf(TELEPHONY), required = true),
        PatchHelpers.CallRedirect(TELEPHONY, "getNetworkCountryIso", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getNetworkCountryIso", listOf(TELEPHONY), required = true),
        PatchHelpers.CallRedirect(TELEPHONY, "getSimOperator", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSimOperator", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getNetworkOperator", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getNetworkOperator", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getSimOperatorName", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSimOperatorName", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getNetworkOperatorName", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getNetworkOperatorName", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getSimState", emptyList(), "I",
            INTERCEPTOR, "getSimState", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getSimState", listOf("I"), "I",
            INTERCEPTOR, "getSimState", listOf(TELEPHONY, "I")),
        PatchHelpers.CallRedirect(TELEPHONY, "hasIccCard", emptyList(), "Z",
            INTERCEPTOR, "hasIccCard", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "isNetworkRoaming", emptyList(), "Z",
            INTERCEPTOR, "isNetworkRoaming", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getPhoneCount", emptyList(), "I",
            INTERCEPTOR, "getPhoneCount", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getActiveModemCount", emptyList(), "I",
            INTERCEPTOR, "getActiveModemCount", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getPhoneType", emptyList(), "I",
            INTERCEPTOR, "getPhoneType", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(TELEPHONY, "getSimCarrierId", emptyList(), "I",
            INTERCEPTOR, "getSimCarrierId", listOf(TELEPHONY)),
        PatchHelpers.CallRedirect(SUBSCRIPTIONS, "getActiveSubscriptionInfoCount", emptyList(), "I",
            INTERCEPTOR, "getActiveSubscriptionInfoCount", listOf(SUBSCRIPTIONS)),
        PatchHelpers.CallRedirect(SUBSCRIPTIONS, "getDefaultDataSubscriptionId", emptyList(), "I",
            INTERCEPTOR, "getDefaultDataSubscriptionId", emptyList(), isStatic = true),
        PatchHelpers.CallRedirect(SUBSCRIPTIONS, "getDefaultVoiceSubscriptionId", emptyList(), "I",
            INTERCEPTOR, "getDefaultVoiceSubscriptionId", emptyList(), isStatic = true),
        PatchHelpers.CallRedirect(SUBSCRIPTIONS, "getDefaultSmsSubscriptionId", emptyList(), "I",
            INTERCEPTOR, "getDefaultSmsSubscriptionId", emptyList(), isStatic = true),
        PatchHelpers.CallRedirect(SUBSCRIPTIONS, "getActiveDataSubscriptionId", emptyList(), "I",
            INTERCEPTOR, "getActiveDataSubscriptionId", emptyList(), isStatic = true),
        PatchHelpers.CallRedirect(SUB_INFO, "getCountryIso", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSubscriptionCountryIso", listOf(SUB_INFO)),
        PatchHelpers.CallRedirect(SUB_INFO, "getMcc", emptyList(), "I",
            INTERCEPTOR, "getSubscriptionMcc", listOf(SUB_INFO)),
        PatchHelpers.CallRedirect(SUB_INFO, "getMnc", emptyList(), "I",
            INTERCEPTOR, "getSubscriptionMnc", listOf(SUB_INFO)),
        PatchHelpers.CallRedirect(SUB_INFO, "getMccString", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSubscriptionMccString", listOf(SUB_INFO)),
        PatchHelpers.CallRedirect(SUB_INFO, "getMncString", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getSubscriptionMncString", listOf(SUB_INFO)),
        PatchHelpers.CallRedirect(SYS_PROPS, "get", listOf("Ljava/lang/String;"), "Ljava/lang/String;",
            INTERCEPTOR, "getSystemProperty", listOf("Ljava/lang/String;"), isStatic = true),
        PatchHelpers.CallRedirect(SYS_PROPS, "get", listOf("Ljava/lang/String;", "Ljava/lang/String;"), "Ljava/lang/String;",
            INTERCEPTOR, "getSystemProperty", listOf("Ljava/lang/String;", "Ljava/lang/String;"), isStatic = true),
        PatchHelpers.CallRedirect(LOCALE, "getCountry", emptyList(), "Ljava/lang/String;",
            INTERCEPTOR, "getLocaleCountry", listOf(LOCALE)),
    )

    private val targetOwners = setOf(TELEPHONY, SUBSCRIPTIONS, SUB_INFO, SYS_PROPS, LOCALE)
    private val prefilterMarkers = listOf("TelephonyManager", "SubscriptionManager", "SubscriptionInfo", "SystemProperties", "Ljava/util/Locale;")

    private val callSiteFingerprint = Fingerprint(
        name = "RegionApiCallSites",
        description = "Вызовы TelephonyManager, SubscriptionManager, SubscriptionInfo, SystemProperties и Locale.getCountry",
        required = true,
        instructionMatcher = { insn ->
            PatchHelpers.matchCallRule(insn, redirects, targetOwners) != null
        },
    )

    override val id: String = "spoof-region"
    override val name: String = "Смена региона (без смены языка)"
    override val description: String =
        "Подменяет ISO страны, MCC/MNC, оператора и свойства gsm.* по локальным настройкам Driggy."
    override val fingerprints: List<Fingerprint> = listOf(callSiteFingerprint)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val classesScanned = AtomicInteger(0)
        val methodsScanned = AtomicInteger(0)
        val totalReplacements = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()

        context.forEachDex(quickByteMarkers = prefilterMarkers, parallelism = 4) { entry ->
            val localHits = HashMap<String, Int>()
            val (counts, rep) = PatchHelpers.rewriteSimpleCallRedirects(
                entry = entry,
                rules = redirects,
                exactOwners = targetOwners,
                localHits = localHits,
            )
            classesScanned.addAndGet(counts.first)
            methodsScanned.addAndGet(counts.second)
            totalReplacements.addAndGet(rep)
            for ((k, v) in localHits) {
                hitCounts.merge(k, v) { a, b -> a + b }
            }
            true
        }

        val total = totalReplacements.get()
        val missingRequired = redirects
            .filter { it.required && (hitCounts["${it.owner}->${it.methodName}"] ?: 0) == 0 }
            .map { "${it.owner}->${it.methodName}" }

        if (total == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = callSiteFingerprint.explainFailure(classesScanned.get(), methodsScanned.get()),
                missingFingerprints = listOf(callSiteFingerprint.name),
            )
        }
        if (missingRequired.isNotEmpty()) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.WARNING_PARTIAL,
                replacements = total,
                details = "Частичное применение ($total замен). Не найдены: ${missingRequired.joinToString(", ")}",
                missingFingerprints = missingRequired,
            )
        }

        val telephonyHits = hitCounts.filterKeys { it.startsWith(TELEPHONY) }.values.sum()
        val subHits = hitCounts.filterKeys { it.startsWith(SUBSCRIPTIONS) || it.startsWith(SUB_INFO) }.values.sum()
        val sysPropHits = hitCounts.filterKeys { it.startsWith(SYS_PROPS) }.values.sum()
        val localeHits = hitCounts.filterKeys { it.startsWith(LOCALE) }.values.sum()

        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = total,
            details = "Успешно: Telephony=$telephonyHits, Subscription=$subHits, SystemProperties=$sysPropHits, Locale=$localeHits",
        )
    }
}
