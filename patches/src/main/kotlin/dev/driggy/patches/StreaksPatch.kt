/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Field
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Разрешает внутренние контракты огоньков, локальных бесед/сообщений и стикеров TikTok
 * по структурным и строковым отпечаткам и сохраняет их в `assets/driggy_runtime.properties`.
 *
 * Патч не модифицирует байткод TikTok и никогда не срывает сборку: если версия TikTok не
 * поддерживается, выставляет `streaks.supported=false` с понятной причиной, чтобы функция
 * «Огоньки» в Driggy аккуратно отключилась без влияния на работу приложения.
 */
object StreaksPatch : BytecodePatch {

    private const val I_STREAK_SERVICE = "Lcom/ss/android/ugc/aweme/im/streak/api/IStreakService;"
    private const val STREAK_DATA = "Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;"
    private const val IM_CONTACT_API = "Lcom/ss/android/ugc/aweme/im/contacts/api/IMContactApi;"
    private const val USER_INTERACTION_RECORD =
        "Lcom/ss/android/ugc/aweme/im/contacts/api/model/UserInteractionRecord;"
    private const val IM_USER = "Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;"
    private const val IM_CORE_PROXY = "Lcom/bytedance/ies/im/core/api/proxy/IIMCoreProxyService;"
    private const val CONVERSATION = "Lcom/bytedance/im/core/conversation/core/model/Conversation;"
    private const val IM_STICKER_API = "Lcom/ss/android/ugc/aweme/im/sticker/api/IMStickerApi;"
    private const val STICKER_ITEM = "Lcom/ss/android/ugc/aweme/im/common/model/StickerItem;"
    private const val SET_STICKER = "Lcom/ss/android/ugc/aweme/im/common/model/SetSticker;"

    private val fpStreakContracts = Fingerprint(
        name = "StreakAndStickerContracts",
        description = "Контракты IStreakService, IMContactApi, IIMCoreProxyService и IMStickerApi",
        required = false,
    )

    override val id: String = "streaks"
    override val name: String = "Автопродление огоньков (метаданные контрактов)"
    override val description: String =
        "Определяет обфусцированные контракты огоньков, локальных сообщений и стикеров TikTok."
    override val fingerprints: List<Fingerprint> = listOf(fpStreakContracts)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val classMap = ConcurrentHashMap<String, ClassDef>()
        val streakImplRef = AtomicReference<ClassDef?>()
        val fastFailCallers = java.util.concurrent.CopyOnWriteArrayList<Method>()
        val storeImpls = java.util.concurrent.CopyOnWriteArrayList<ClassDef>()
        val repoImpls = java.util.concurrent.CopyOnWriteArrayList<ClassDef>()

        // Проход 1: индексируем ключевые классы API/моделей/DAO и находим якоря.
        context.forEachDex(
            quickByteMarkers = listOf(
                "streak/api/",
                "contacts/api/",
                "proxy/IIMCoreProxyService",
                "sticker/api/",
                "ConversationListModel",
                "InternalService",
                "ConvListModelProxy",
                "fast_send_sdk_fail",
                "normal_send_sdk_fail",
                "Success(data=",
            ),
            parallelism = 4,
        ) { entry ->
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val t = cls.type
                if (t == I_STREAK_SERVICE || t == IM_CONTACT_API || t == IM_CORE_PROXY ||
                    t == IM_STICKER_API || t == CONVERSATION || t == USER_INTERACTION_RECORD ||
                    t == STREAK_DATA
                ) {
                    classMap[t] = cls
                }
                if (I_STREAK_SERVICE in cls.interfaces) {
                    streakImplRef.compareAndSet(null, cls)
                }
                if ((containsString(cls, "ConversationListModel getConversation async") ||
                        containsString(cls, "ConversationListModel getConversationFromDBSync")) &&
                    cls.methods.any { m ->
                        m.returnType == CONVERSATION &&
                            m.parameterTypes.size == 1 &&
                            m.parameterTypes[0].toString() == "Ljava/lang/String;"
                    }
                ) {
                    classMap["anchor:CMT"] = cls
                }
                if (containsString(cls, "ConvListModelProxy")) {
                    classMap["anchor:ConvListProxy"] = cls
                }
                if (containsString(cls, "getConversationIdByUid toUid invalid: ")) {
                    classMap["anchor:InternalService"] = cls
                }
                if (containsString(cls, "Success(data=")) {
                    if (containsString(cls, ", hasMore=")) {
                        classMap["anchor:SuccessResource"] = cls
                    } else {
                        classMap.putIfAbsent("anchor:SuccessResource", cls)
                    }
                }
                if (containsString(cls, "insertOrReplaceInteractionRecord")) {
                    classMap["anchor:InteractionSafe"] = cls
                }
                if (containsString(cls, "ONE_TO_ONE_CHAT") && containsString(cls, "GROUP_CHAT")) {
                    if ("Lcom/squareup/wire/WireEnum;" in cls.interfaces || cls.superclass == "Ljava/lang/Enum;") {
                        classMap["anchor:ConvTypeEnum"] = cls
                    }
                }
                for (m in cls.methods) {
                    if (containsString(m, "fast_send_sdk_fail") || containsString(m, "normal_send_sdk_fail")) {
                        fastFailCallers.add(m)
                    }
                }
            }
            true
        }

        // Собираем все упомянутые типы-интерфейсы и компаньоны, чтобы индексировать их во втором проходе.
        val streakIface = classMap[I_STREAK_SERVICE]
        val contactIface = classMap[IM_CONTACT_API]
        val imCoreIface = classMap[IM_CORE_PROXY]
        val stickerIface = classMap[IM_STICKER_API]
        val interactionRecordCls = classMap[USER_INTERACTION_RECORD]
        val convCls = classMap[CONVERSATION]

        val neededTypes = HashSet<String>()
        streakIface?.let { c ->
            companionType(c)?.let { neededTypes.add(it) }
            dayWindowReturnType(c)?.let { neededTypes.add(it) }
        }
        contactIface?.let { c ->
            companionType(c)?.let { neededTypes.add(it) }
            c.methods.forEach { m ->
                if (m.parameterTypes.isEmpty() && m.returnType.startsWith("L")) {
                    neededTypes.add(m.returnType)
                }
            }
        }
        interactionRecordCls?.let { c ->
            c.fields.forEach { f ->
                if (f.name == "targetType" && f.type.startsWith("L")) neededTypes.add(f.type)
            }
        }
        imCoreIface?.let { c ->
            companionType(c)?.let { neededTypes.add(it) }
            c.methods.forEach { m ->
                m.parameterTypes.firstOrNull()?.toString()?.let { if (it.startsWith("L")) neededTypes.add(it) }
                if (m.returnType.startsWith("L")) neededTypes.add(m.returnType)
            }
        }
        classMap["anchor:InternalService"]?.fields?.forEach { f ->
            if (f.type.startsWith("LX/")) neededTypes.add(f.type)
        }
        convCls?.let { c ->
            c.methods.firstOrNull { it.name == "getCoreInfo" }?.returnType?.let { neededTypes.add(it) }
            c.methods.firstOrNull { it.name == "getMember" }?.returnType?.let { neededTypes.add(it) }
            c.methods.firstOrNull { it.name == "getLastShowMessage" }?.returnType?.let { neededTypes.add(it) }
        }
        stickerIface?.let { c ->
            companionType(c)?.let { neededTypes.add(it) }
            c.methods.firstOrNull { it.name == "getImStickerStoreService" }?.returnType?.let { neededTypes.add(it) }
            c.methods.firstOrNull { it.name == "getImStickerMessageService" }?.returnType?.let { neededTypes.add(it) }
        }
        classMap["anchor:SuccessResource"]?.superclass?.let { if (it != "Ljava/lang/Object;") neededTypes.add(it) }

        val storeServiceType = stickerIface?.methods
            ?.firstOrNull { it.name == "getImStickerStoreService" }?.returnType
        if (neededTypes.isNotEmpty() || storeServiceType != null) {
            context.forEachDex(quickByteMarkers = emptyList(), parallelism = 4) { entry ->
                for (cls in entry.classes()) {
                    if (cls.type in neededTypes) {
                        classMap[cls.type] = cls
                    }
                    if (storeServiceType != null && storeServiceType in cls.interfaces) {
                        storeImpls.add(cls)
                    }
                }
                true
            }
        }

        // Проход 3: добираем транзитивно нужные классы (суперкласс Range LX/0IgC, IMStickerRepo LX/0Jbk, BasicStickerRepo, callback LX/0FU2).
        val secondaryTypes = HashSet<String>()
        streakIface?.let { c ->
            dayWindowReturnType(c)?.let { classMap[it]?.superclass }?.let { sup ->
                if (sup != "Ljava/lang/Object;") secondaryTypes.add(sup)
            }
        }
        imCoreIface?.let { c ->
            c.methods.forEach { m ->
                classMap[m.returnType]?.methods?.forEach { inner ->
                    if (inner.parameterTypes.isEmpty() && inner.returnType.startsWith("L")) {
                        secondaryTypes.add(inner.returnType)
                    }
                }
            }
        }
        buildList<ClassDef> {
            stickerIface?.methods?.firstOrNull { it.name == "getImStickerStoreService" }?.returnType
                ?.let { classMap[it] }?.let { add(it) }
            addAll(storeImpls)
        }.forEach { storeCls ->
            storeCls.methods.forEach { m ->
                if (m.parameterTypes.isEmpty() && m.returnType.startsWith("LX/")) {
                    secondaryTypes.add(m.returnType)
                }
            }
        }
        stickerIface?.methods?.firstOrNull { it.name == "getImStickerMessageService" }?.returnType?.let { msgSvcType ->
            classMap[msgSvcType]?.methods?.forEach { m ->
                val p = m.parameterTypes.map { it.toString() }
                if (p.size >= 10 && p[0] == "Landroid/content/Context;" && (STICKER_ITEM in p || SET_STICKER in p)) {
                    secondaryTypes.add(p[1]) // Callback LX/0FU2
                    secondaryTypes.add(p[3]) // EnterMethod LX/0wFk
                }
            }
        }
        if (secondaryTypes.isNotEmpty()) {
            context.forEachDex(
                quickByteMarkers = emptyList(),
                parallelism = 4,
            ) { entry ->
                for (cls in entry.classes()) {
                    if (cls.type in secondaryTypes) {
                        classMap[cls.type] = cls
                    }
                }
                true
            }
        }

        // Также найдём BasicStickerRepository (класс с recent field LX/0gGW, реализующий найденный repo interface).
        var stickerRepoIfaceType: String? = null
        val storeCandidates = buildList<ClassDef> {
            addAll(storeImpls)
            stickerIface?.methods?.firstOrNull { it.name == "getImStickerStoreService" }?.returnType
                ?.let { classMap[it] }?.let { add(it) }
        }
        for (storeCls in storeCandidates) {
            for (m in storeCls.methods) {
                if (m.parameterTypes.isEmpty()) {
                    val candidate = classMap[m.returnType]
                    if (candidate != null && candidate.methods.any { it.name == "getFavouriteStickersFlow" }) {
                        stickerRepoIfaceType = m.returnType
                        classMap["resolved:StickerStoreToRepoMethodHost"] = storeCls
                        classMap["resolved:StickerRepoIface"] = candidate
                        context.runtimeProps["streaks.sticker.storeToRepoMethod"] = m.name
                        break
                    }
                }
            }
            if (stickerRepoIfaceType != null) break
        }
        if (stickerRepoIfaceType != null) {
            context.forEachDex(
                quickByteMarkers = emptyList(),
                parallelism = 4,
            ) { entry ->
                for (cls in entry.classes()) {
                    if (stickerRepoIfaceType in cls.interfaces) {
                        repoImpls.add(cls)
                    }
                }
                true
            }
        }
        val basicRepo = repoImpls.firstOrNull { cls ->
            cls.fields.any { f ->
                f.type.startsWith("LX/") && !AccessFlags.STATIC.isSet(f.accessFlags) &&
                    cls.methods.any { m ->
                        m.parameterTypes.size == 1 &&
                            m.parameterTypes[0].toString() == STICKER_ITEM &&
                            m.returnType == "V" &&
                            m.name != "addFavouriteSticker" &&
                            readsInstanceField(m, f.type)
                    }
            }
        } ?: repoImpls.firstOrNull()
        if (basicRepo != null) {
            classMap["resolved:BasicStickerRepo"] = basicRepo
            basicRepo.fields.firstOrNull { f ->
                f.type.startsWith("LX/") && !AccessFlags.STATIC.isSet(f.accessFlags) &&
                    basicRepo.methods.any { m ->
                        m.parameterTypes.size == 1 &&
                            m.parameterTypes[0].toString() == STICKER_ITEM &&
                            m.returnType == "V" &&
                            m.name != "addFavouriteSticker" &&
                            readsInstanceField(m, f.type)
                    }
            }?.let { holderField ->
                context.runtimeProps["streaks.sticker.recentHolderField"] = holderField.name
                classMap["need:RecentHolderType:" + holderField.type] = basicRepo
            }
        }
        val recentHolderType = classMap["resolved:BasicStickerRepo"]?.fields?.firstOrNull {
            it.name == context.runtimeProps["streaks.sticker.recentHolderField"]
        }?.type
        if (recentHolderType != null) {
            context.forEachDex(quickByteMarkers = emptyList(), parallelism = 4) { entry ->
                for (cls in entry.classes()) {
                    if (cls.type == recentHolderType) {
                        cls.fields.firstOrNull { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type.startsWith("LX/") }
                            ?.let { flowField ->
                                context.runtimeProps["streaks.sticker.recentFlowField"] = flowField.name
                            }
                    }
                }
                true
            }
        }

        // Разрешаем и записываем свойства + фиксируем отсутствующие звенья.
        val missing = mutableListOf<String>()
        resolveStreakService(context, classMap, missing)
        resolveContactsAndInteractions(context, classMap, missing)
        resolveImCoreAndMessages(context, classMap, missing)
        resolveStickers(context, classMap, fastFailCallers, missing)

        val supported = missing.isEmpty()
        context.runtimeProps["streaks.supported"] = if (supported) "true" else "false"
        context.runtimeProps["streaks.reason"] = if (supported) {
            "ok"
        } else {
            "Версия TikTok несовместима для «Огоньков»: не найдено " + missing.joinToString(", ")
        }

        return if (supported) {
            PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.APPLIED,
                replacements = context.runtimeProps.count { (k, _) -> k.startsWith("streaks.") },
                details = "Все контракты огоньков, сообщений и стикеров определены для streaks runtime.",
            )
        } else {
            PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.WARNING_PARTIAL,
                replacements = 0,
                details = "Часть контрактов огоньков не найдена (${missing.joinToString(", ")}) — функция будет безопасно отключена.",
                missingFingerprints = missing,
            )
        }
    }

    private fun resolveStreakService(
        context: PatchExecutionContext,
        classMap: Map<String, ClassDef>,
        missing: MutableList<String>,
    ) {
        val streakIface = classMap[I_STREAK_SERVICE]
        if (streakIface == null) {
            missing += "IStreakService"
            return
        }
        val compField = companionField(streakIface)
        val compCls = compField?.let { classMap[it.type] }
        val compGetter = compCls?.methods?.firstOrNull {
            it.parameterTypes.isEmpty() && it.returnType == I_STREAK_SERVICE
        }
        if (compField != null && compGetter != null) {
            context.runtimeProps["streaks.service.companionField"] = compField.name
            context.runtimeProps["streaks.service.companionGetter"] = compGetter.name
        } else {
            missing += "IStreakService.companion"
        }

        val getData = streakIface.methods.firstOrNull { m ->
            m.returnType == STREAK_DATA &&
                m.parameterTypes.size == 2 &&
                m.parameterTypes[0].toString() == "Ljava/lang/String;" &&
                m.parameterTypes[1].toString() == "Z"
        }
        if (getData != null) {
            context.runtimeProps["streaks.service.getDataMethod"] = getData.name
        } else {
            missing += "IStreakService.getStreakData"
        }

        val dayMethod = streakIface.methods.firstOrNull { m ->
            m.parameterTypes.size == 2 &&
                m.parameterTypes[0].toString() == "I" &&
                m.parameterTypes[1].toString() == "Ljava/lang/String;" &&
                m.returnType.startsWith("LX/")
        }
        val rangeCls = dayMethod?.returnType?.let { classMap[it] }
        val rangeSuper = rangeCls?.superclass?.let { classMap[it] } ?: rangeCls
        val longFields = rangeSuper?.fields
            ?.filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == "J" }
            ?: emptyList()
        var startField = rangeCls?.methods?.firstOrNull { it.name == "getStart" }
            ?.let { firstInstanceFieldReadOfType(it, rangeSuper?.type, "J") }
            ?: longFields.firstOrNull()?.name
        var endField = rangeCls?.methods?.firstOrNull { it.name == "isEmpty" || it.name == "toString" }
            ?.let { allInstanceFieldReadsOfType(it, rangeSuper?.type, "J").firstOrNull { n -> n != startField } }
            ?: longFields.firstOrNull { it.name != startField }?.name
        if (dayMethod != null && !startField.isNullOrBlank() && !endField.isNullOrBlank()) {
            context.runtimeProps["streaks.service.dayWindowMethod"] = dayMethod.name
            context.runtimeProps["streaks.range.startField"] = startField
            context.runtimeProps["streaks.range.endField"] = endField
        } else {
            missing += "IStreakService.dayWindow"
        }
    }

    private fun resolveContactsAndInteractions(
        context: PatchExecutionContext,
        classMap: Map<String, ClassDef>,
        missing: MutableList<String>,
    ) {
        val contactIface = classMap[IM_CONTACT_API]
        if (contactIface == null) {
            missing += "IMContactApi"
            return
        }
        val compField = companionField(contactIface)
        val compCls = compField?.let { classMap[it.type] }
        val compGetter = compCls?.methods?.firstOrNull {
            it.parameterTypes.isEmpty() && it.returnType == IM_CONTACT_API
        }
        if (compField != null && compGetter != null) {
            context.runtimeProps["streaks.contact.companionField"] = compField.name
            context.runtimeProps["streaks.contact.companionGetter"] = compGetter.name
        } else {
            missing += "IMContactApi.companion"
        }

        var foundUserServiceMethod: String? = null
        var foundGetUserMethod: String? = null
        var foundInteractionRepoMethod: String? = null
        var foundBatchQueryMethod: String? = null

        for (m in contactIface.methods) {
            if (m.parameterTypes.isNotEmpty() || !m.returnType.startsWith("L")) continue
            val retCls = classMap[m.returnType] ?: continue

            val userGetter = retCls.methods.firstOrNull { im ->
                im.returnType == IM_USER &&
                    im.parameterTypes.size == 2 &&
                    im.parameterTypes[0].toString() == "Ljava/lang/String;" &&
                    im.parameterTypes[1].toString() == "Ljava/lang/String;"
            }
            if (userGetter != null && foundUserServiceMethod == null) {
                foundUserServiceMethod = m.name
                foundGetUserMethod = userGetter.name
            }

            val batchQuery = retCls.methods.firstOrNull { bm ->
                bm.parameterTypes.size == 2 &&
                    bm.parameterTypes[0].toString() == "I" &&
                    bm.parameterTypes[1].toString() == "Ljava/util/List;" &&
                    bm.returnType == "Ljava/util/List;"
            }
            val singleQuery = retCls.methods.any { sm ->
                sm.returnType == USER_INTERACTION_RECORD && sm.parameterTypes.size == 3
            }
            if (batchQuery != null && singleQuery && foundInteractionRepoMethod == null) {
                foundInteractionRepoMethod = m.name
                foundBatchQueryMethod = batchQuery.name
            }
        }

        if (foundUserServiceMethod != null && foundGetUserMethod != null) {
            context.runtimeProps["streaks.contact.userServiceMethod"] = foundUserServiceMethod
            context.runtimeProps["streaks.contact.getUserMethod"] = foundGetUserMethod
        } else {
            missing += "IMContactApi.userService"
        }

        if (foundInteractionRepoMethod != null && foundBatchQueryMethod != null) {
            context.runtimeProps["streaks.contact.interactionRepoMethod"] = foundInteractionRepoMethod
            context.runtimeProps["streaks.interaction.batchQueryMethod"] = foundBatchQueryMethod
        } else {
            missing += "IMContactApi.interactionRepo"
        }

        val targetTypeClass = classMap[USER_INTERACTION_RECORD]?.fields
            ?.firstOrNull { it.name == "targetType" }?.type
        if (targetTypeClass != null) {
            context.runtimeProps["streaks.interaction.targetTypeEnum"] = descriptorToClassName(targetTypeClass)
        } else {
            missing += "UserInteractionRecord.targetType"
        }
    }

    private fun resolveImCoreAndMessages(
        context: PatchExecutionContext,
        classMap: Map<String, ClassDef>,
        missing: MutableList<String>,
    ) {
        val imCoreIface = classMap[IM_CORE_PROXY]
        if (imCoreIface == null) {
            missing += "IIMCoreProxyService"
            return
        }
        val compField = companionField(imCoreIface)
        val compCls = compField?.let { classMap[it.type] }
        val compGetter = compCls?.methods?.firstOrNull {
            it.parameterTypes.isEmpty() && it.returnType == IM_CORE_PROXY
        }
        if (compField != null && compGetter != null) {
            context.runtimeProps["streaks.imcore.companionField"] = compField.name
            context.runtimeProps["streaks.imcore.companionGetter"] = compGetter.name
        } else {
            missing += "IIMCoreProxyService.companion"
        }

        val bizEnumType = imCoreIface.methods.firstOrNull { it.parameterTypes.size == 1 }
            ?.parameterTypes?.firstOrNull()?.toString()
        val bizEnumCls = bizEnumType?.let { classMap[it] }
        if (bizEnumCls != null && bizEnumCls.fields.any { it.name == "TIKTOK_SOCIAL_IM" }) {
            context.runtimeProps["streaks.imcore.bizEnumClass"] = descriptorToClassName(bizEnumCls.type)
            context.runtimeProps["streaks.imcore.bizEnumField"] = "TIKTOK_SOCIAL_IM"
        } else {
            missing += "IIMCoreProxyService.bizEnum"
        }

        val internalSvcCls = classMap["anchor:InternalService"]
        val internalSvcMethod = if (internalSvcCls != null && bizEnumType != null) {
            imCoreIface.methods.firstOrNull {
                it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].toString() == bizEnumType &&
                    it.returnType == internalSvcCls.type
            }
        } else {
            null
        }
        var resolvedCpf = false
        if (internalSvcMethod != null && internalSvcCls != null) {
            context.runtimeProps["streaks.imcore.internalServiceMethod"] = internalSvcMethod.name
            for (f in internalSvcCls.fields) {
                if (AccessFlags.STATIC.isSet(f.accessFlags)) continue
                val fCls = classMap[f.type] ?: continue
                val queryMethod = fCls.methods.firstOrNull { m ->
                    val p = m.parameterTypes.map { it.toString() }
                    m.returnType == "Ljava/util/List;" &&
                        p.size == 6 &&
                        p[0] == "Ljava/lang/String;" &&
                        p[1] == "J" &&
                        p[2] == "Ljava/util/List;" &&
                        p[3] == "Ljava/lang/Integer;" &&
                        p[4] == "J" &&
                        p[5] == "Ljava/lang/Integer;"
                }
                if (queryMethod != null) {
                    context.runtimeProps["streaks.imcore.cpfField"] = f.name
                    context.runtimeProps["streaks.imcore.cpfQueryMethod"] = queryMethod.name
                    resolvedCpf = true
                    break
                }
            }
        }
        if (!resolvedCpf) {
            missing += "IMCore.messageDaoQuery"
        }

        // Также пробуем найти прямой ConvListModelProxy и метод получения Conversation по ID.
        var foundConvProxy = false
        val cmtAnchor = classMap["anchor:CMT"]
        val convListInterfaces = buildSet {
            cmtAnchor?.interfaces?.forEach { add(it) }
            classMap["anchor:ConvListProxy"]?.interfaces?.forEach { add(it) }
        }
        val getConvSyncMethodName = cmtAnchor?.methods?.firstOrNull { m ->
            m.returnType == CONVERSATION &&
                m.parameterTypes.size == 1 &&
                m.parameterTypes[0].toString() == "Ljava/lang/String;" &&
                containsString(m, "ConversationListModel getConversationFromDBSync")
        }?.name ?: cmtAnchor?.methods?.firstOrNull { m ->
            m.returnType == CONVERSATION &&
                m.parameterTypes.size == 1 &&
                m.parameterTypes[0].toString() == "Ljava/lang/String;" &&
                containsString(m, "ConversationListModel getConversation async")
        }?.name

        if (bizEnumType != null && convListInterfaces.isNotEmpty() && getConvSyncMethodName != null) {
            for (m in imCoreIface.methods) {
                if (m.parameterTypes.size != 1 || m.parameterTypes[0].toString() != bizEnumType) continue
                val proxyCls = classMap[m.returnType] ?: continue
                val toListModel = proxyCls.methods.firstOrNull {
                    it.parameterTypes.isEmpty() && it.returnType in convListInterfaces
                }
                if (toListModel != null) {
                    context.runtimeProps["streaks.imcore.convProxyMethod"] = m.name
                    context.runtimeProps["streaks.imcore.convListFromProxyMethod"] = toListModel.name
                    context.runtimeProps["streaks.imcore.getConvSyncMethod"] = getConvSyncMethodName
                    foundConvProxy = true
                    break
                }
            }
        }
        if (!foundConvProxy) {
            missing += "IMCore.conversationModel"
        }

        // Также сохраняем messageOperator LJIILJJIL(convId, fromTs, curUid) как запасной запрос.
        if (bizEnumType != null) {
            for (m in imCoreIface.methods) {
                if (m.parameterTypes.size != 1 || m.parameterTypes[0].toString() != bizEnumType) continue
                val opCls = classMap[m.returnType] ?: continue
                val msgQ = opCls.methods.firstOrNull { q ->
                    val p = q.parameterTypes.map { it.toString() }
                    q.returnType == "Ljava/util/List;" &&
                        p.size == 3 &&
                        p[0] == "Ljava/lang/String;" &&
                        p[1] == "J" &&
                        p[2] == "Ljava/lang/String;"
                }
                if (msgQ != null) {
                    context.runtimeProps["streaks.imcore.msgOperatorMethod"] = m.name
                    context.runtimeProps["streaks.imcore.msgQueryMethod"] = msgQ.name
                    break
                }
            }
        }

        // Типы сообщений/участников.
        val convCls = classMap[CONVERSATION]
        convCls?.methods?.firstOrNull { it.name == "getLastShowMessage" }?.returnType?.let {
            context.runtimeProps["streaks.imcore.msgClass"] = descriptorToClassName(it)
        }
        convCls?.methods?.firstOrNull { it.name == "getCoreInfo" }?.returnType?.let {
            context.runtimeProps["streaks.imcore.convCoreInfoClass"] = descriptorToClassName(it)
        }
        convCls?.methods?.firstOrNull { it.name == "getMember" }?.returnType?.let {
            context.runtimeProps["streaks.imcore.convMemberClass"] = descriptorToClassName(it)
        }
        classMap["anchor:ConvTypeEnum"]?.let { convEnumCls ->
            context.runtimeProps["streaks.imcore.convTypeEnumClass"] = descriptorToClassName(convEnumCls.type)
        }
    }

    private fun resolveStickers(
        context: PatchExecutionContext,
        classMap: Map<String, ClassDef>,
        fastFailCallers: List<Method>,
        missing: MutableList<String>,
    ) {
        val stickerIface = classMap[IM_STICKER_API]
        if (stickerIface == null) {
            missing += "IMStickerApi"
            return
        }
        val compField = companionField(stickerIface)
        val compCls = compField?.let { classMap[it.type] }
        val compGetters = compCls?.methods?.filter {
            it.parameterTypes.isEmpty() && it.returnType == IM_STICKER_API && !AccessFlags.STATIC.isSet(it.accessFlags)
        }.orEmpty()
        if (compField != null && compGetters.isNotEmpty()) {
            context.runtimeProps["streaks.sticker.companionField"] = compField.name
            // Берем предпочитаемый LIZIZ() если их два (LIZIZ имеет fallback на BasicIMStickerImpl), иначе первый.
            val preferred = compGetters.firstOrNull { it.name == "LIZIZ" } ?: compGetters.first()
            context.runtimeProps["streaks.sticker.companionGetter"] = preferred.name
            val alt = compGetters.firstOrNull { it.name != preferred.name }
            if (alt != null) {
                context.runtimeProps["streaks.sticker.companionAltGetter"] = alt.name
            }
        } else {
            missing += "IMStickerApi.companion"
        }

        if (!context.runtimeProps.containsKey("streaks.sticker.storeToRepoMethod")) {
            missing += "IMStickerApi.stickerRepository"
        }

        val successCls = classMap["anchor:SuccessResource"]
        val resourceCls = successCls?.superclass?.let { classMap[it] }
        var unwrapMethodName = resourceCls?.methods?.firstOrNull {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.parameterTypes.isEmpty() &&
                it.returnType == "Ljava/lang/Object;"
        }?.name
        if (unwrapMethodName == null) {
            val favGetMethod = classMap["resolved:BasicStickerRepo"]?.methods?.firstOrNull {
                it.name == "getFavouriteSticker" && it.parameterTypes.size == 2
            }
            unwrapMethodName = favGetMethod?.implementation?.instructions
                ?.mapNotNull { (it as? ReferenceInstruction)?.reference as? MethodReference }
                ?.firstOrNull { mr ->
                    mr.parameterTypes.isEmpty() &&
                        mr.returnType == "Ljava/lang/Object;" &&
                        mr.definingClass.startsWith("LX/")
                }?.name
        }
        if (unwrapMethodName != null) {
            context.runtimeProps["streaks.sticker.resourceUnwrapMethod"] = unwrapMethodName
        } else {
            missing += "StickerResource.unwrap"
        }

        val msgSvcType = stickerIface.methods.firstOrNull { it.name == "getImStickerMessageService" }?.returnType
        val msgSvcCls = msgSvcType?.let { classMap[it] }
        val sendItemMethod = msgSvcCls?.methods?.firstOrNull { m ->
            val p = m.parameterTypes.map { it.toString() }
            p.size >= 10 && p[0] == "Landroid/content/Context;" && STICKER_ITEM in p
        }
        val sendSetMethod = msgSvcCls?.methods?.firstOrNull { m ->
            val p = m.parameterTypes.map { it.toString() }
            p.size >= 10 && p[0] == "Landroid/content/Context;" && SET_STICKER in p
        }
        if (sendItemMethod != null && sendSetMethod != null) {
            context.runtimeProps["streaks.sticker.sendItemMethod"] = sendItemMethod.name
            context.runtimeProps["streaks.sticker.sendItemParamCount"] = sendItemMethod.parameterTypes.size.toString()
            context.runtimeProps["streaks.sticker.sendSetMethod"] = sendSetMethod.name
            context.runtimeProps["streaks.sticker.sendSetParamCount"] = sendSetMethod.parameterTypes.size.toString()

            val cbType = sendItemMethod.parameterTypes[1].toString()
            val enterType = sendItemMethod.parameterTypes[3].toString()
            context.runtimeProps["streaks.sticker.callbackInterface"] = descriptorToClassName(cbType)
            context.runtimeProps["streaks.sticker.enterMethodInterface"] = descriptorToClassName(enterType)

            val msgClassDesc = context.runtimeProps["streaks.imcore.msgClass"]?.let { classNameToDescriptor(it) }
            val cbCls = classMap[cbType]
            var cbFailName: String? = null
            var cbSuccessName: String? = null

            if (cbCls != null) {
                // Ищем метод успеха и ошибки прямо по вызовам рядом со строкой "fast_send_sdk_fail" / "normal_send_sdk_fail".
                for (caller in fastFailCallers) {
                    val insns = caller.implementation?.instructions ?: continue
                    var localSuccess: String? = null
                    var localFail: String? = null
                    for (insn in insns) {
                        val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                        if (mr.definingClass == cbType) {
                            if (mr.parameterTypes.size == 3 && localFail == null) {
                                localFail = mr.name
                            } else if (mr.parameterTypes.size == 2 &&
                                mr.parameterTypes[0].toString() == CONVERSATION &&
                                (msgClassDesc == null || mr.parameterTypes[1].toString() == msgClassDesc) &&
                                localSuccess == null
                            ) {
                                localSuccess = mr.name
                            }
                        }
                    }
                    if (localSuccess != null && localFail != null) {
                        cbSuccessName = localSuccess
                        cbFailName = localFail
                        break
                    }
                }
                if (cbFailName == null) {
                    cbFailName = cbCls.methods.firstOrNull { m ->
                        m.parameterTypes.size == 3 && m.parameterTypes[0].toString() == CONVERSATION
                    }?.name
                }
                if (cbSuccessName != null) {
                    context.runtimeProps["streaks.sticker.cbSuccessMethod"] = cbSuccessName
                }
                if (cbFailName != null) {
                    context.runtimeProps["streaks.sticker.cbFailMethod"] = cbFailName
                }
            }
            if (cbSuccessName == null || cbFailName == null) {
                missing += "IMStickerMessageService.callbackMethods"
            }
        } else {
            missing += "IMStickerMessageService.sendMethods"
        }
    }

    private fun companionField(cls: ClassDef): Field? =
        cls.fields.firstOrNull { f ->
            AccessFlags.STATIC.isSet(f.accessFlags) &&
                AccessFlags.FINAL.isSet(f.accessFlags) &&
                f.type.startsWith("LX/")
        }

    private fun companionType(cls: ClassDef): String? = companionField(cls)?.type

    private fun dayWindowReturnType(streakIface: ClassDef): String? =
        streakIface.methods.firstOrNull { m ->
            m.parameterTypes.size == 2 &&
                m.parameterTypes[0].toString() == "I" &&
                m.parameterTypes[1].toString() == "Ljava/lang/String;" &&
                m.returnType.startsWith("LX/")
        }?.returnType

    private fun readsInstanceField(method: Method, fieldType: String): Boolean {
        val impl = method.implementation ?: return false
        return impl.instructions.any { insn ->
            val fr = (insn as? ReferenceInstruction)?.reference as? FieldReference
            fr != null && fr.type == fieldType
        }
    }

    private fun firstInstanceFieldReadOfType(method: Method, ownerType: String?, fieldType: String): String? =
        allInstanceFieldReadsOfType(method, ownerType, fieldType).firstOrNull()

    private fun allInstanceFieldReadsOfType(method: Method, ownerType: String?, fieldType: String): List<String> {
        val impl = method.implementation ?: return emptyList()
        val out = ArrayList<String>()
        for (insn in impl.instructions) {
            val fr = (insn as? ReferenceInstruction)?.reference as? FieldReference ?: continue
            if (fr.type == fieldType && (ownerType == null || fr.definingClass == ownerType)) {
                out.add(fr.name)
            }
        }
        return out
    }

    private fun containsString(cls: ClassDef, needle: String): Boolean =
        cls.methods.any { containsString(it, needle) }

    private fun containsString(method: Method, needle: String): Boolean {
        val impl = method.implementation ?: return false
        return impl.instructions.any { insn ->
            val sr = (insn as? ReferenceInstruction)?.reference as? StringReference
            sr != null && sr.string == needle
        }
    }

    private fun descriptorToClassName(desc: String): String =
        if (desc.startsWith("L") && desc.endsWith(";")) {
            desc.substring(1, desc.length - 1).replace('/', '.')
        } else {
            desc
        }

    private fun classNameToDescriptor(name: String): String =
        "L" + name.replace('.', '/') + ";"
}
