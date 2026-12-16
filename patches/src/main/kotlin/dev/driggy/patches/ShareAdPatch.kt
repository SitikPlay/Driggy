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
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.DexEntry
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Добавляет кнопку «Сообщить о рекламе» в самое начало меню «Поделиться»
 * (TTSheetActionProtocol, конструктор PanelConfig и сортировщик панели) для вырезки фрагмента
 * ролика от/до сек и обучения фильтра рекламы.
 */
object ShareAdPatch : BytecodePatch {

    private const val PROTOCOL_TYPE = "Lcom/ss/android/ugc/aweme/share/config/TTSheetActionProtocol;"
    private const val BASE_SHARE_PKG = "Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;"
    private const val AWEME_SHARE_PKG = "Lcom/ss/android/ugc/aweme/share/improve/pkg/AwemeSharePackage;"
    private const val AWEME_TYPE = "Lcom/ss/android/ugc/aweme/feed/model/Aweme;"
    private const val VIEW_TYPE = "Landroid/view/View;"
    private const val CONTEXT_TYPE = "Landroid/content/Context;"
    private const val LIST_TYPE = "Ljava/util/List;"
    private const val ITERABLE_TYPE = "Ljava/lang/Iterable;"
    private const val SHARE_HOOK = "Ldev/driggy/tiktok/ShareHook;"
    private const val ACCENT_HOOK = "Ldev/driggy/tiktok/AccentHook;"
    private const val RV_HOLDER = "Landroidx/recyclerview/widget/RecyclerView\$ViewHolder;"

    private val fpProtocol = Fingerprint(
        name = "TTSheetActionProtocol.build",
        description = "Метод наполнения списка действий меню Поделиться (TTSheetActionProtocol)",
        required = true,
        classDescriptorPredicate = { it == PROTOCOL_TYPE },
    )

    private val fpComparator = Fingerprint(
        name = "ShareSheetActionSorter",
        description = "Компаратор сортировки действий меню Поделиться ((Iterable)List)",
        required = false,
    )

    override val id: String = "share-report-ad"
    override val name: String = "Кнопка «Сообщить о рекламе» и разметка ИИ"
    override val description: String =
        "Добавляет в начало меню «Поделиться» кнопку вырезки фрагмента видео (от/до сек) для обучения фильтра рекламы."
    override val fingerprints: List<Fingerprint> = listOf(fpProtocol, fpComparator)

    private data class DiscoveryResult(
        val builderType: String,
        val protocolClass: ClassDef,
        val protocolMethod: Method,
        val actionsField: String,
        val pkgField: String?,
        val comparatorTypes: Set<String>,
        val sheetActionIface: String?,
        val ktsType: String?,
    )

    private data class BuilderDetails(
        val pkgField: String?,
        val comparatorTypes: Set<String>,
        val sheetActionIface: String?,
        val ktsType: String?,
    )

    private val onSheetBuiltRef = ImmutableMethodReference(
        SHARE_HOOK,
        "onSheetBuilt",
        listOf("Ljava/lang/Object;"),
        "V",
    )

    private val onShareConfigCreatedRef = ImmutableMethodReference(
        SHARE_HOOK,
        "onShareConfigCreated",
        listOf("Ljava/lang/Object;"),
        "V",
    )

    private val moveFirstRef = ImmutableMethodReference(
        SHARE_HOOK,
        "moveReportActionFirst",
        listOf(LIST_TYPE),
        LIST_TYPE,
    )

    private val onShareActionBoundRef = ImmutableMethodReference(
        ACCENT_HOOK,
        "onShareActionBound",
        listOf("Ljava/lang/Object;"),
        "V",
    )

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        var discovery: DiscoveryResult? = null
        val awemePkgMethod = AtomicBoolean(false)

        // Проход 1: находим TTSheetActionProtocol, класс builder'а, поля списка/пакета и компаратор
        context.forEachDex(quickByteMarkers = listOf("TTSheetActionProtocol", "AwemeSharePackage"), parallelism = 4) { entry ->
            val dex = entry.dexFile()
            for (cls in dex.classes) {
                if (cls.type == PROTOCOL_TYPE && discovery == null) {
                    discovery = inspectProtocolClass(cls, dex)
                } else if (cls.type == AWEME_SHARE_PKG && !awemePkgMethod.get()) {
                    for (m in cls.methods) {
                        if (m.parameterTypes.isEmpty() && m.returnType == AWEME_TYPE) {
                            context.runtimeProps["share.awemePkg.awemeMethod"] = m.name
                            awemePkgMethod.set(true)
                            break
                        }
                    }
                }
            }
            discovery == null || !awemePkgMethod.get()
        }

        val initialProto = discovery
            ?: return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = "Не найден TTSheetActionProtocol и метод сборки списка действий Поделиться.",
                missingFingerprints = listOf(fpProtocol.name),
            )

        // Если builder находится в другом DEX относительно TTSheetActionProtocol — доразрешаем его поля и PanelConfig
        var resolvedPkgField = initialProto.pkgField
        var resolvedCompTypes = initialProto.comparatorTypes
        var resolvedIfaceSeed = initialProto.sheetActionIface
        var resolvedKtsType = initialProto.ktsType
        if (resolvedKtsType == null || resolvedCompTypes.isEmpty()) {
            val builderMarker = initialProto.builderType.removePrefix("L").removeSuffix(";")
            context.forEachDex(quickByteMarkers = listOf(builderMarker), parallelism = 4) { entry ->
                val dex = entry.dexFile()
                val builderCls = dex.classes.firstOrNull { it.type == initialProto.builderType }
                if (builderCls != null) {
                    val details = inspectBuilderClass(builderCls)
                    if (resolvedPkgField == null) resolvedPkgField = details.pkgField
                    if (resolvedCompTypes.isEmpty()) resolvedCompTypes = details.comparatorTypes
                    if (resolvedIfaceSeed == null) resolvedIfaceSeed = details.sheetActionIface
                    if (resolvedKtsType == null) resolvedKtsType = details.ktsType
                    false
                } else {
                    true
                }
            }
        }

        val proto = initialProto.copy(
            pkgField = resolvedPkgField,
            comparatorTypes = resolvedCompTypes,
            sheetActionIface = resolvedIfaceSeed,
            ktsType = resolvedKtsType,
        )

        context.runtimeProps["share.builder.actionsField"] = proto.actionsField
        if (!proto.pkgField.isNullOrEmpty()) {
            context.runtimeProps["share.builder.pkgField"] = proto.pkgField
        }

        // Индекс для быстрого поиска вспомогательных классов SheetAction, PanelConfig и enum/helper-методов
        val foundIface = AtomicReference(proto.sheetActionIface)
        val comparatorCandidates = proto.comparatorTypes.toSet()
        val ktsTargetType = proto.ktsType
        val reportActionCaptured = AtomicBoolean(false)
        val sortHooks = AtomicInteger(0)
        val protocolHooks = AtomicInteger(0)
        val ktsHooks = AtomicInteger(0)
        val actionBindHooks = AtomicInteger(0)

        // Проход 2: находим конкретную реализацию key() == "report" для извлечения методов иконок/текста,
        //           а также патчим TTSheetActionProtocol, конструктор PanelConfig, компаратор и ViewHolder действий.
        context.forEachDex(parallelism = 4) { entry ->
            val dex = entry.dexFile()
            for (cls in entry.classes()) {
                if (cls.type == PROTOCOL_TYPE && cls.type == proto.protocolClass.type) {
                    val m = cls.methods.firstOrNull {
                        it.name == proto.protocolMethod.name && it.parameterTypes == proto.protocolMethod.parameterTypes
                    }
                    if (m != null && m.implementation != null) {
                        val patched = injectBuilderHook(m, m.implementation!!)
                        if (patched != null) {
                            entry.replaceMethod(cls, m, patched)
                            protocolHooks.incrementAndGet()
                        }
                    }
                }

                if (ktsTargetType != null && cls.type == ktsTargetType) {
                    for (m in cls.methods) {
                        if (m.name == "<init>" && m.parameterTypes == listOf(proto.builderType) && m.implementation != null) {
                            val impl = m.implementation!!
                            val (ktsActionsField, ktsPkgField) = discoverKtsFields(
                                impl = impl,
                                ktsClass = cls,
                                ktsType = ktsTargetType,
                                builderType = proto.builderType,
                                builderActionsField = proto.actionsField,
                            )
                            synchronized(context.runtimeProps) {
                                if (!ktsActionsField.isNullOrEmpty()) {
                                    context.runtimeProps["share.kts.actionsField"] = ktsActionsField
                                }
                                if (!ktsPkgField.isNullOrEmpty()) {
                                    context.runtimeProps["share.kts.pkgField"] = ktsPkgField
                                }
                            }
                            val patched = injectKtsConstructorHook(m, impl)
                            if (patched != null) {
                                entry.replaceMethod(cls, m, patched)
                                ktsHooks.incrementAndGet()
                            }
                        }
                    }
                }

                if (cls.type in comparatorCandidates && implementsComparator(cls)) {
                    for (m in cls.methods) {
                        if (m.parameterTypes == listOf(ITERABLE_TYPE) && m.returnType == LIST_TYPE && m.implementation != null) {
                            val patched = injectReturnListFilter(m.implementation!!)
                            if (patched != null) {
                                entry.replaceMethod(cls, m, patched)
                                sortHooks.incrementAndGet()
                            }
                        }
                    }
                }

                for (m in cls.methods) {
                    val impl = m.implementation ?: continue
                    val hasActionOrientation = impl.instructions.any { ins ->
                        val ref = (ins as? ReferenceInstruction)?.reference
                        ref is StringReference && ref.string == "action_orientation"
                    }
                    if (m.name == "onBindViewHolder" &&
                        m.parameterTypes == listOf(RV_HOLDER, "I") &&
                        m.returnType == "V" &&
                        hasActionOrientation
                    ) {
                        val holderReg = impl.registerCount - 2
                        val patched = injectVoidStaticAtReturn(impl, holderReg, onShareActionBoundRef)
                        if (patched != null) {
                            entry.replaceMethod(cls, m, patched)
                            actionBindHooks.incrementAndGet()
                        }
                    }
                }

                if (!reportActionCaptured.get() && cls.interfaces.size == 1) {
                    val knownIface = foundIface.get()
                    if (knownIface != null && cls.interfaces.first() != knownIface) continue
                    val keyVal = readReturnedConstString(cls, "key")
                    if (keyVal == "report" || keyVal == "share_to_story") {
                        val iface = cls.interfaces.first()
                        foundIface.compareAndSet(null, iface)
                        context.runtimeProps.putIfAbsent("share.sheetAction.iface", descToJavaName(iface))
                        inspectReportActionMetadata(cls, dex, context.runtimeProps)
                        if (keyVal == "report") reportActionCaptured.set(true)
                    }
                }
            }
            true
        }

        // Если в DEX helper BindText / Tint оказался в отдельном DEX от самого report-класса — доразрешаем
        val resolvedIface = foundIface.get()
        if (resolvedIface != null &&
            (!context.runtimeProps.containsKey("share.method.label") || !context.runtimeProps.containsKey("share.report.tintColorRes"))
        ) {
            resolveHelperMetadataAcrossDexes(context, resolvedIface)
        }

        if (protocolHooks.get() == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = "Не удалось встроить перехват в ${proto.protocolClass.type}->${proto.protocolMethod.name}.",
                missingFingerprints = listOf(fpProtocol.name),
            )
        }

        if (ktsTargetType != null && ktsHooks.get() == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = "Не удалось встроить перехват в конструктор $ktsTargetType.<init>(${proto.builderType}).",
                missingFingerprints = listOf("$ktsTargetType.<init>"),
            )
        }

        val total = protocolHooks.get() + ktsHooks.get() + sortHooks.get() + actionBindHooks.get()
        val note = if (sortHooks.get() == 0) " (компаратор $LIST_TYPE не найден — работает базовый порядок)" else ""
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = total,
            details = "Меню Поделиться: proto=${protocolHooks.get()}, config=${ktsHooks.get()}, приоритет=${sortHooks.get()}, акцент=${actionBindHooks.get()}, iface=${descToJavaName(resolvedIface ?: "")}$note",
        )
    }

    private fun inspectProtocolClass(cls: ClassDef, dex: DexFile): DiscoveryResult? {
        for (m in cls.methods) {
            if (m.parameterTypes.size != 1 || m.returnType != "V") continue
            val paramType = m.parameterTypes.first().toString()
            if (!paramType.startsWith("L") || paramType.startsWith("Landroid/")) continue
            val impl = m.implementation ?: continue

            var lastReadListField: String? = null
            var actionsField: String? = null
            var pkgField: String? = null

            for (ins in impl.instructions) {
                if (ins !is ReferenceInstruction) continue
                val ref = ins.reference
                if (ref is FieldReference && ref.definingClass == paramType) {
                    if (ref.type == LIST_TYPE) {
                        lastReadListField = ref.name
                    } else if (ref.type == BASE_SHARE_PKG && pkgField == null) {
                        pkgField = ref.name
                    }
                } else if (ref is MethodReference && ref.definingClass == LIST_TYPE && ref.name == "addAll") {
                    if (lastReadListField != null && actionsField == null) {
                        actionsField = lastReadListField
                    }
                }
            }

            if (actionsField == null) continue

            val builderDef = dex.classes.firstOrNull { it.type == paramType }
            val details = builderDef?.let { inspectBuilderClass(it) }
            if (pkgField == null) {
                pkgField = details?.pkgField
            }

            return DiscoveryResult(
                builderType = paramType,
                protocolClass = cls,
                protocolMethod = m,
                actionsField = actionsField,
                pkgField = pkgField,
                comparatorTypes = details?.comparatorTypes ?: emptySet(),
                sheetActionIface = details?.sheetActionIface,
                ktsType = details?.ktsType,
            )
        }
        return null
    }

    private fun inspectBuilderClass(builderDef: ClassDef): BuilderDetails {
        val pkgField = builderDef.fields.firstOrNull { it.type == BASE_SHARE_PKG }?.name
        val compTypes = mutableSetOf<String>()
        for (f in builderDef.fields) {
            if (f.type.startsWith("LX/") || f.type.contains("/share/")) {
                compTypes.add(f.type)
            }
        }
        var actionIface: String? = null
        var ktsType: String? = null
        for (bm in builderDef.methods) {
            if (bm.parameterTypes.size == 1 && bm.parameterTypes.first().startsWith("[LX/")) {
                actionIface = bm.parameterTypes.first().toString().removePrefix("[")
            }
            if (ktsType == null && bm.parameterTypes.isEmpty()) {
                val ret = bm.returnType.toString()
                if ((ret.startsWith("LX/") || ret.contains("/share/")) && ret != builderDef.type) {
                    val mImpl = bm.implementation
                    val constructsTarget = mImpl?.instructions?.any { ins ->
                        val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference
                        ref != null && ref.name == "<init>" && ref.definingClass == ret &&
                            ref.parameterTypes == listOf(builderDef.type)
                    } == true
                    if (constructsTarget) {
                        ktsType = ret
                    }
                }
            }
        }
        return BuilderDetails(
            pkgField = pkgField,
            comparatorTypes = compTypes,
            sheetActionIface = actionIface,
            ktsType = ktsType,
        )
    }

    private fun discoverKtsFields(
        impl: MethodImplementation,
        ktsClass: ClassDef,
        ktsType: String,
        builderType: String,
        builderActionsField: String,
    ): Pair<String?, String?> {
        var pkgField: String? = null
        val taintedRegs = mutableSetOf<Int>()
        val taintedListFields = LinkedHashSet<String>()
        val writtenAfterRead = LinkedHashSet<String>()
        val allWrittenListFields = LinkedHashSet<String>()
        val regToWrittenField = mutableMapOf<Int, String>()
        var builderActionsReadSeen = false
        var lastInvokeTainted = false

        for (ins in impl.instructions) {
            val opName = ins.opcode.name
            if (ins.opcode == Opcode.MOVE_RESULT_OBJECT && ins is OneRegisterInstruction) {
                if (lastInvokeTainted) {
                    taintedRegs.add(ins.registerA)
                } else {
                    taintedRegs.remove(ins.registerA)
                }
                lastInvokeTainted = false
                continue
            }
            lastInvokeTainted = false

            if (ins.opcode == Opcode.IGET_OBJECT && ins is TwoRegisterInstruction && ins is ReferenceInstruction) {
                val fr = ins.reference as? FieldReference
                if (fr != null && fr.definingClass == builderType && fr.name == builderActionsField) {
                    taintedRegs.add(ins.registerA)
                    builderActionsReadSeen = true
                } else {
                    taintedRegs.remove(ins.registerA)
                }
                continue
            }

            if (ins.opcode == Opcode.IPUT_OBJECT && ins is TwoRegisterInstruction && ins is ReferenceInstruction) {
                val fr = ins.reference as? FieldReference
                if (fr != null && fr.definingClass == ktsType) {
                    if (fr.type == BASE_SHARE_PKG && pkgField == null) {
                        pkgField = fr.name
                    } else if (fr.type == LIST_TYPE) {
                        allWrittenListFields.add(fr.name)
                        if (builderActionsReadSeen) {
                            writtenAfterRead.add(fr.name)
                        }
                        regToWrittenField[ins.registerA] = fr.name
                        if (ins.registerA in taintedRegs) {
                            taintedListFields.add(fr.name)
                        }
                    }
                }
                continue
            }

            if (opName.startsWith("MOVE_OBJECT") && ins is TwoRegisterInstruction) {
                if (ins.registerB in taintedRegs) {
                    taintedRegs.add(ins.registerA)
                } else {
                    taintedRegs.remove(ins.registerA)
                }
                continue
            }

            if (opName.startsWith("INVOKE_") && ins is ReferenceInstruction) {
                val mr = ins.reference as? MethodReference
                val argRegs = extractInvokeArgRegs(ins)
                val anyArgTainted = argRegs.any { it in taintedRegs }
                if (mr != null && (mr.name == "add" || mr.name == "addAll") &&
                    argRegs.size >= 2 && argRegs[1] in taintedRegs
                ) {
                    taintedRegs.add(argRegs[0])
                    val backedField = regToWrittenField[argRegs[0]]
                    if (backedField != null) taintedListFields.add(backedField)
                }
                lastInvokeTainted = anyArgTainted
                continue
            }

            if (ins.opcode != Opcode.CHECK_CAST && ins is OneRegisterInstruction &&
                (opName.startsWith("NEW_") || opName.startsWith("CONST") || opName.startsWith("SGET") || opName.startsWith("AGET"))
            ) {
                taintedRegs.remove(ins.registerA)
            }
        }

        if (pkgField == null) {
            pkgField = ktsClass.fields.firstOrNull { it.type == BASE_SHARE_PKG }?.name
        }

        val actionsField = when {
            taintedListFields.contains(builderActionsField) -> builderActionsField
            taintedListFields.isNotEmpty() -> taintedListFields.first()
            writtenAfterRead.contains(builderActionsField) -> builderActionsField
            writtenAfterRead.isNotEmpty() -> writtenAfterRead.first()
            allWrittenListFields.contains(builderActionsField) -> builderActionsField
            else -> allWrittenListFields.firstOrNull()
        }
        return actionsField to pkgField
    }

    private fun extractInvokeArgRegs(ins: com.android.tools.smali.dexlib2.iface.instruction.Instruction): List<Int> {
        return when (ins) {
            is FiveRegisterInstruction -> {
                val all = listOf(ins.registerC, ins.registerD, ins.registerE, ins.registerF, ins.registerG)
                all.take(ins.registerCount.coerceAtMost(5))
            }
            is RegisterRangeInstruction -> {
                val start = ins.startRegister
                (0 until ins.registerCount).map { start + it }
            }
            else -> emptyList()
        }
    }

    private fun implementsComparator(cls: ClassDef): Boolean =
        cls.interfaces.contains("Ljava/util/Comparator;")

    private fun readReturnedConstString(cls: ClassDef, methodName: String): String? {
        val m = cls.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.isEmpty() && it.returnType == "Ljava/lang/String;"
        } ?: return null
        val impl = m.implementation ?: return null
        for (ins in impl.instructions) {
            if (ins is ReferenceInstruction && ins.reference is StringReference) {
                return (ins.reference as StringReference).string
            }
        }
        return null
    }

    private fun inspectReportActionMetadata(
        cls: ClassDef,
        sameDex: DexFile,
        runtimeProps: MutableMap<String, String>,
    ) = synchronized(runtimeProps) {
        val ifaceDesc = cls.interfaces.firstOrNull() ?: return@synchronized
        var iconFound = 0
        for (m in cls.methods) {
            val impl = m.implementation ?: continue
            val params = m.parameterTypes
            val ret = m.returnType

            // 1. ()Z — метод видимости (возвращает true кроме enable)
            if (params.isEmpty() && ret == "Z" && m.name != "enable") {
                val insns = impl.instructions.toList()
                val lit = insns.firstOrNull { it is NarrowLiteralInstruction } as? NarrowLiteralInstruction
                if (lit != null && lit.narrowLiteral == 1 && !runtimeProps.containsKey("share.method.visible")) {
                    runtimeProps["share.method.visible"] = m.name
                }
            }

            // 2. ()I — ресурсы иконок Tux (> 0x7f000000)
            if (params.isEmpty() && ret == "I") {
                val lit = impl.instructions
                    .filterIsInstance<NarrowLiteralInstruction>()
                    .map { it.narrowLiteral }
                    .firstOrNull { it > 0x7f000000 }
                if (lit != null) {
                    if (iconFound == 0) {
                        runtimeProps["share.method.icon1"] = m.name
                        runtimeProps["share.report.icon1"] = lit.toString()
                        iconFound++
                    } else if (iconFound == 1) {
                        runtimeProps["share.method.icon2"] = m.name
                        runtimeProps["share.report.icon2"] = lit.toString()
                        iconFound++
                    }
                }
            }

            // 3. ()LX/...; — enum ShareButton или style NORMAL
            if (params.isEmpty() && ret.startsWith("L") && ret.endsWith(";")) {
                for (ins in impl.instructions) {
                    if (ins is ReferenceInstruction && ins.reference is FieldReference) {
                        val fr = ins.reference as FieldReference
                        if (fr.type == ret && fr.name == "ShareButton") {
                            runtimeProps["share.method.sheetKind"] = m.name
                            runtimeProps["share.enum.shareButton"] = descToJavaName(ret)
                        } else if (fr.type == ret && fr.name == "NORMAL") {
                            runtimeProps["share.method.normalStyle"] = m.name
                            runtimeProps["share.enum.normalStyle"] = descToJavaName(ret)
                        }
                    }
                }
            }

            // 4. (TextView)V — делегирует в helper.bindText(SheetAction, TextView)
            if (params == listOf("Landroid/widget/TextView;") && ret == "V") {
                val called = impl.instructions
                    .filterIsInstance<ReferenceInstruction>()
                    .mapNotNull { it.reference as? MethodReference }
                    .firstOrNull { it.parameterTypes.size == 2 && it.returnType == "V" }
                if (called != null) {
                    runtimeProps["share.helper.class"] = called.definingClass
                    val helperCls = sameDex.classes.firstOrNull { it.type == called.definingClass }
                    val helperMethod = helperCls?.methods?.firstOrNull {
                        it.name == called.name && it.parameterTypes == called.parameterTypes
                    }
                    extractLabelMethod(helperMethod, ifaceDesc, runtimeProps)
                    extractHelperClickMethods(helperCls, ifaceDesc, runtimeProps)
                }
            }

            // 5. (Enum)I — делегирует в helper.tintRes(Enum)
            if (params.size == 1 && params.first().startsWith("LX/") && ret == "I") {
                runtimeProps["share.method.tintRes"] = m.name
                val called = impl.instructions
                    .filterIsInstance<ReferenceInstruction>()
                    .mapNotNull { it.reference as? MethodReference }
                    .firstOrNull { it.parameterTypes.size == 1 && it.returnType == "I" }
                if (called != null) {
                    val helperCls = sameDex.classes.firstOrNull { it.type == called.definingClass }
                    val helperMethod = helperCls?.methods?.firstOrNull {
                        it.name == called.name && it.parameterTypes == called.parameterTypes
                    }
                    extractTintRes(helperMethod, runtimeProps)
                    extractHelperClickMethods(helperCls, ifaceDesc, runtimeProps)
                }
            }
        }

        // Методы клика самой реализации report, делегирующие в helper.class
        val helperType = runtimeProps["share.helper.class"]
        if (!helperType.isNullOrEmpty()) {
            for (m in cls.methods) {
                val params = m.parameterTypes
                val isClickSig = params == listOf(VIEW_TYPE, BASE_SHARE_PKG) ||
                    params == listOf(BASE_SHARE_PKG, CONTEXT_TYPE)
                if (!isClickSig || m.returnType != "V") continue
                val impl = m.implementation ?: continue
                val callsHelper = impl.instructions.any { ins ->
                    val mr = (ins as? ReferenceInstruction)?.reference as? MethodReference
                    mr != null && mr.definingClass == helperType
                }
                if (callsHelper) {
                    appendClickMethodName(runtimeProps, m.name)
                }
            }
        }
    }

    private fun resolveHelperMetadataAcrossDexes(context: PatchExecutionContext, ifaceDesc: String) {
        val helperType = context.runtimeProps["share.helper.class"] ?: return
        context.forEachDex(quickByteMarkers = listOf(helperType.removePrefix("L").removeSuffix(";")), parallelism = 2) { entry ->
            val cls = entry.dexFile().classes.firstOrNull { it.type == helperType } ?: return@forEachDex true
            synchronized(context.runtimeProps) {
                extractHelperClickMethods(cls, ifaceDesc, context.runtimeProps)
                for (m in cls.methods) {
                    if (m.parameterTypes.size == 2 && m.parameterTypes[0] == ifaceDesc && m.parameterTypes[1] == "Landroid/widget/TextView;") {
                        extractLabelMethod(m, ifaceDesc, context.runtimeProps)
                    }
                    if (m.parameterTypes.size == 1 && m.parameterTypes[0].startsWith("LX/") && m.returnType == "I") {
                        extractTintRes(m, context.runtimeProps)
                    }
                }
            }
            false
        }
    }

    private fun extractHelperClickMethods(
        helperCls: ClassDef?,
        ifaceDesc: String,
        runtimeProps: MutableMap<String, String>,
    ) {
        if (helperCls == null) return
        for (m in helperCls.methods) {
            if (m.returnType != "V") continue
            val impl = m.implementation ?: continue
            for (ins in impl.instructions) {
                val mr = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (mr.definingClass == ifaceDesc && mr.returnType == "V") {
                    val p = mr.parameterTypes
                    if (p == listOf(VIEW_TYPE, BASE_SHARE_PKG) || p == listOf(BASE_SHARE_PKG, CONTEXT_TYPE)) {
                        appendClickMethodName(runtimeProps, mr.name)
                    }
                }
            }
        }
    }

    private fun appendClickMethodName(runtimeProps: MutableMap<String, String>, methodName: String) {
        if (methodName.isEmpty()) return
        val existing = runtimeProps["share.method.clickNames"]
        val set = LinkedHashSet<String>()
        if (!existing.isNullOrBlank()) {
            existing.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { set.add(it) }
        }
        if (set.add(methodName)) {
            runtimeProps["share.method.clickNames"] = set.joinToString(",")
        }
    }

    private fun extractLabelMethod(
        helperMethod: Method?,
        ifaceDesc: String,
        runtimeProps: MutableMap<String, String>,
    ) {
        val impl = helperMethod?.implementation ?: return
        for (ins in impl.instructions) {
            if (ins is ReferenceInstruction && ins.reference is MethodReference) {
                val mr = ins.reference as MethodReference
                if (mr.definingClass == ifaceDesc && mr.parameterTypes.isEmpty() && mr.returnType == "Ljava/lang/String;") {
                    runtimeProps.putIfAbsent("share.method.label", mr.name)
                    return
                }
            }
        }
    }

    private fun extractTintRes(
        helperMethod: Method?,
        runtimeProps: MutableMap<String, String>,
    ) {
        val impl = helperMethod?.implementation ?: return
        val resId = impl.instructions
            .filterIsInstance<NarrowLiteralInstruction>()
            .map { it.narrowLiteral }
            .firstOrNull { it > 0x7f000000 }
        if (resId != null) {
            runtimeProps.putIfAbsent("share.report.tintColorRes", resId.toString())
        }
    }

    private fun injectBuilderHook(method: Method, impl: MethodImplementation): MutableMethodImplementation? {
        val paramReg = impl.registerCount - 1
        return injectVoidStaticAtReturn(impl, paramReg, onSheetBuiltRef)
    }

    private fun injectKtsConstructorHook(method: Method, impl: MethodImplementation): MutableMethodImplementation? {
        var paramWords = 1
        for (p in method.parameterTypes) {
            val d = p.toString()
            paramWords += if (d == "J" || d == "D") 2 else 1
        }
        val thisReg = impl.registerCount - paramWords
        return injectVoidStaticAtReturn(impl, thisReg, onShareConfigCreatedRef)
    }

    private fun injectVoidStaticAtReturn(
        impl: MethodImplementation,
        argReg: Int,
        targetMethod: ImmutableMethodReference,
    ): MutableMethodImplementation? {
        if (argReg < 0) return null
        val rets = mutableListOf<Int>()
        for ((idx, ins) in impl.instructions.withIndex()) {
            if (ins.opcode == Opcode.RETURN_VOID) rets.add(idx)
        }
        if (rets.isEmpty()) return null
        if (impl.instructions.any {
                val mr = (it as? ReferenceInstruction)?.reference as? MethodReference
                mr?.definingClass == targetMethod.definingClass && mr.name == targetMethod.name
            }
        ) {
            return null
        }

        val mutable = MutableMethodImplementation(impl)
        for (idx in rets.sortedDescending()) {
            val call = if (argReg < 16) {
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, argReg, 0, 0, 0, 0, targetMethod)
            } else {
                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, argReg, 1, targetMethod)
            }
            mutable.replaceInstruction(idx, call)
            mutable.addInstruction(idx + 1, BuilderInstruction10x(Opcode.RETURN_VOID))
        }
        return mutable
    }

    private fun injectReturnListFilter(impl: MethodImplementation): MutableMethodImplementation? {
        val rets = mutableListOf<Int>()
        for ((idx, ins) in impl.instructions.withIndex()) {
            if (ins.opcode == Opcode.RETURN_OBJECT && ins is OneRegisterInstruction) {
                rets.add(idx)
            }
        }
        if (rets.isEmpty()) return null
        if (impl.instructions.any {
                ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == SHARE_HOOK
            }
        ) {
            return null
        }

        val mutable = MutableMethodImplementation(impl)
        for (idx in rets.sortedDescending()) {
            val orig = mutable.instructions[idx] as? OneRegisterInstruction ?: continue
            val regA = orig.registerA
            val call = if (regA < 16) {
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, regA, 0, 0, 0, 0, moveFirstRef)
            } else {
                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, regA, 1, moveFirstRef)
            }
            mutable.replaceInstruction(idx, call)
            mutable.addInstruction(idx + 1, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, regA))
            mutable.addInstruction(idx + 2, BuilderInstruction11x(Opcode.RETURN_OBJECT, regA))
        }
        return mutable
    }

    private fun descToJavaName(desc: String): String =
        desc.removePrefix("L").removeSuffix(";").replace('/', '.')
}
