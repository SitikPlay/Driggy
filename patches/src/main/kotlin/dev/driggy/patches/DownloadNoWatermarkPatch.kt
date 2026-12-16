/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Целевые перехваты моделей загрузки и отрисовки водяного знака основаны на MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany) и реализованы на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.DexEntry
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Загрузка видео и фото-постов без водяного знака, выбор качества MP4 при скачивании,
 * а также снятие авторских запретов на сохранение медиафайлов (ACL / isPreventDownload / Canvas).
 */
object DownloadNoWatermarkPatch : BytecodePatch {

    private const val VIDEO = "Lcom/ss/android/ugc/aweme/feed/model/Video;"
    private const val ACL = "Lcom/ss/android/ugc/aweme/feed/model/ACLCommonShare;"
    private const val AWEME = "Lcom/ss/android/ugc/aweme/feed/model/Aweme;"
    private const val USER = "Lcom/ss/android/ugc/aweme/profile/model/User;"
    private const val VIDEO_CONTROL = "Lcom/ss/android/ugc/aweme/feed/model/VideoControl;"
    private const val PHOTO_IMAGE = "Lcom/ss/android/ugc/aweme/feed/model/PhotoModeImageUrlModel;"
    private const val URL_MODEL = "Lcom/ss/android/ugc/aweme/base/model/UrlModel;"
    private const val CANVAS = "Landroid/graphics/Canvas;"
    private const val HOOK = "Ldev/driggy/tiktok/DownloadHook;"
    private const val WM_HOOK = "Ldev/driggy/tiktok/WatermarkHook;"

    private val callRules = listOf(
        PatchHelpers.CallRedirect(VIDEO, "getDownloadAddr", emptyList(), URL_MODEL,
            HOOK, "getDownloadAddr", listOf(VIDEO), required = true),
        PatchHelpers.CallRedirect(ACL, "getCode", emptyList(), "I",
            HOOK, "getCode", listOf(ACL)),
        PatchHelpers.CallRedirect(ACL, "getShowType", emptyList(), "I",
            HOOK, "getShowType", listOf(ACL)),
        PatchHelpers.CallRedirect(ACL, "getTranscode", emptyList(), "I",
            HOOK, "getTranscode", listOf(ACL)),
        PatchHelpers.CallRedirect(AWEME, "isPreventDownload", emptyList(), "Z",
            HOOK, "isPreventDownload", listOf(AWEME)),
        PatchHelpers.CallRedirect(AWEME, "getDownloadWithoutWatermark", emptyList(), "Z",
            HOOK, "getDownloadWithoutWatermark", listOf(AWEME)),
        PatchHelpers.CallRedirect(USER, "isPreventDownload", emptyList(), "Z",
            HOOK, "isPreventDownload", listOf(USER)),
        PatchHelpers.CallRedirect(
            CANVAS, "drawBitmap",
            listOf("Landroid/graphics/Bitmap;", "F", "F", "Landroid/graphics/Paint;"), "V",
            WM_HOOK, "drawBitmap",
            listOf(CANVAS, "Landroid/graphics/Bitmap;", "F", "F", "Landroid/graphics/Paint;"),
            classAnchorString = "[tiktok_logo]",
        ),
    )

    private val fieldRules = listOf(
        PatchHelpers.FieldReadRedirect(PHOTO_IMAGE, "ownerWatermarkImage", URL_MODEL, HOOK, "ownerWatermarkImage"),
        PatchHelpers.FieldReadRedirect(PHOTO_IMAGE, "userWatermarkImage", URL_MODEL, HOOK, "userWatermarkImage"),
        PatchHelpers.FieldReadRedirect(VIDEO_CONTROL, "allowDownload", "Ljava/lang/Boolean;", HOOK, "allowDownload"),
    )

    private val exactOwners = setOf(VIDEO, ACL, AWEME, USER, CANVAS)
    private val markers = listOf(
        "getDownloadAddr",
        "ACLCommonShare",
        "isPreventDownload",
        "getDownloadWithoutWatermark",
        "[tiktok_logo]",
        "PhotoModeImageUrlModel",
        "allowDownload",
        "should_keep_loop_collection_sign",
        "tag_no_water",
    )

    private val beforeExecuteDownloadRef = ImmutableMethodReference(
        HOOK,
        "beforeExecuteDownload",
        listOf("Ljava/lang/Object;", "Landroid/app/Activity;", "Ljava/lang/Object;", "Ljava/lang/String;"),
        "Z",
    )
    private val overrideHolderRef = ImmutableMethodReference(
        HOOK,
        "overrideDownloadHolder",
        listOf("Ljava/lang/Object;", AWEME),
        "V",
    )

    private val fpDownload = Fingerprint(
        name = "VideoGetDownloadAddr",
        description = "Вызовы Video.getDownloadAddr, ACLCommonShare, выбор качества MP4 и Canvas watermark",
        required = true,
    )

    override val id: String = "download-no-watermark"
    override val name: String = "Загрузка без водяного знака"
    override val description: String =
        "Выбор качества MP4 при скачивании, удаление водяного знака TikTok и снятие запретов на сохранение."
    override val fingerprints: List<Fingerprint> = listOf(fpDownload)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val totalReplacements = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()
        val qualityPickerHooks = AtomicInteger(0)
        val qualityHolderHooks = AtomicInteger(0)

        context.forEachDex(quickByteMarkers = markers, parallelism = 4) { entry ->
            val dexFile = entry.dexFile()
            val callMask = PatchHelpers.buildTargetMethodMask(dexFile, callRules)
            val fieldMask = PatchHelpers.buildTargetFieldMask(dexFile, fieldRules)

            var dexHits = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val classMarkers = scanClassMarkers(cls)
                val hasWatermarkString = "[tiktok_logo]" in classMarkers
                val isBaseActionCls = "should_keep_loop_collection_sign" in classMarkers
                val isUrlHolderCls = "tag_no_water" in classMarkers &&
                    cls.fields.any { it.type == URL_MODEL }

                if (callMask == null && fieldMask == null && !isBaseActionCls && !isUrlHolderCls) {
                    continue
                }

                val activeCalls = if (hasWatermarkString) {
                    callRules
                } else {
                    callRules.filter { it.classAnchorString == null }
                }

                for (method in cls.methods) {
                    if (method.name.startsWith("drgOrig$")) continue
                    val impl = method.implementation ?: continue
                    val mightCall = callMask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, callMask)
                    val mightField = fieldMask != null && FastDexMethodScanner.mightContainFieldRead(impl, fieldMask)

                    val matchedCalls = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                    val matchedFields = mutableListOf<Pair<Int, PatchHelpers.FieldReadRedirect>>()

                    if (mightCall || mightField) {
                        var idx = 0
                        for (insn in impl.instructions) {
                            if (mightCall) {
                                val r = PatchHelpers.matchCallRule(insn, activeCalls, exactOwners)
                                if (r != null) matchedCalls.add(idx to r)
                            }
                            if (mightField) {
                                val f = PatchHelpers.matchFieldReadRule(insn, fieldRules)
                                if (f != null) matchedFields.add(idx to f)
                            }
                            idx++
                        }
                    }

                    var currentImpl: MethodImplementation = impl
                    var modified = false
                    if (matchedCalls.isNotEmpty() || matchedFields.isNotEmpty()) {
                        val mutable = MutableMethodImplementation(impl)
                        for ((hitIdx, rule) in matchedCalls) {
                            if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                                dexHits++
                                modified = true
                                hitCounts.merge("${rule.owner}->${rule.methodName}", 1) { a, b -> a + b }
                            }
                        }
                        for ((hitIdx, fRule) in matchedFields.sortedByDescending { it.first }) {
                            if (PatchHelpers.rewriteFieldReadDescending(mutable, hitIdx, fRule)) {
                                dexHits++
                                modified = true
                                hitCounts.merge("${fRule.owner}->${fRule.fieldName}", 1) { a, b -> a + b }
                            }
                        }
                        if (modified) {
                            currentImpl = mutable
                            entry.replaceMethod(cls, method, mutable)
                        }
                    }

                    if (isBaseActionCls && isDownloadExecuteMethod(method, currentImpl)) {
                        val hooked = injectQualityPickerPrologue(method, currentImpl)
                        if (hooked != null) {
                            entry.replaceMethod(cls, method, hooked)
                            dexHits++
                            qualityPickerHooks.incrementAndGet()
                        }
                    }

                    if (isUrlHolderCls && isUrlHolderResolveMethod(method)) {
                        if (wrapDownloadHolderMethod(entry, cls, method, currentImpl)) {
                            dexHits++
                            qualityHolderHooks.incrementAndGet()
                        }
                    }
                }
            }
            totalReplacements.addAndGet(dexHits)
            true
        }

        val total = totalReplacements.get()
        if ((hitCounts["$VIDEO->getDownloadAddr"] ?: 0) == 0) {
            val status = if (total > 0) PatchOutcome.Status.WARNING_PARTIAL else PatchOutcome.Status.FAILED_FINGERPRINT
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = status,
                replacements = total,
                details = "Не найден основной отпечаток Video.getDownloadAddr (всего замен: $total)",
                missingFingerprints = listOf(fpDownload.name),
            )
        }

        val wm = hitCounts["$CANVAS->drawBitmap"] ?: 0
        val acl = (hitCounts["$ACL->getCode"] ?: 0) + (hitCounts["$ACL->getShowType"] ?: 0)
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = total,
            details = "Видео=${hitCounts["$VIDEO->getDownloadAddr"] ?: 0}, Выбор MP4=${qualityPickerHooks.get()}/${qualityHolderHooks.get()}, ACL=$acl, Canvas=$wm, всего замен: $total",
        )
    }

    private fun scanClassMarkers(cls: ClassDef): Set<String> {
        val found = mutableSetOf<String>()
        for (m in cls.methods) {
            val impl = m.implementation ?: continue
            for (ins in impl.instructions) {
                val str = ((ins as? ReferenceInstruction)?.reference as? StringReference)?.string ?: continue
                if (str == "[tiktok_logo]" || str == "should_keep_loop_collection_sign" || str == "tag_no_water") {
                    found.add(str)
                    if (found.size == 3) return found
                }
            }
        }
        return found
    }

    private fun isDownloadExecuteMethod(method: Method, impl: MethodImplementation): Boolean {
        if ((method.accessFlags and AccessFlags.STATIC.value) != 0) return false
        if (method.returnType != "V" || method.parameterTypes.size != 2) return false
        if (method.parameterTypes[0].toString() != "Landroid/app/Activity;") return false
        if (!method.parameterTypes[1].toString().startsWith("LX/")) return false
        return impl.instructions.any { ins ->
            ((ins as? ReferenceInstruction)?.reference as? StringReference)?.string ==
                "should_keep_loop_collection_sign"
        }
    }

    private fun isUrlHolderResolveMethod(method: Method): Boolean {
        if ((method.accessFlags and AccessFlags.STATIC.value) != 0) return false
        if (method.returnType != "V" || method.name.startsWith("<")) return false
        val params = method.parameterTypes.map { it.toString() }
        return params == listOf(AWEME) || params == listOf(AWEME, "Z")
    }

    private fun injectQualityPickerPrologue(
        method: Method,
        impl: MethodImplementation,
    ): MutableMethodImplementation? {
        if (impl.tryBlocks.any { it.startCodeAddress == 0 }) return null
        if (impl.instructions.any {
                ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass == HOOK &&
                    ((it as ReferenceInstruction).reference as MethodReference).name == "beforeExecuteDownload"
            }
        ) {
            return null
        }
        val p0 = impl.registerCount - 3
        val p1 = p0 + 1
        val p2 = p0 + 2
        if (p0 < 1) return null

        val mutable = MutableMethodImplementation(impl)
        val proceedLabel = mutable.newLabelForIndex(0)
        val strRef = ImmutableStringReference(method.name)
        val prologue = if (p0 >= 4) {
            listOf(
                BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 0, p0),
                BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 1, p1),
                BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 2, p2),
                BuilderInstruction21c(Opcode.CONST_STRING, 3, strRef),
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 4, 0, 1, 2, 3, 0, beforeExecuteDownloadRef),
                BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
                BuilderInstruction21t(Opcode.IF_EQZ, 0, proceedLabel),
                BuilderInstruction10x(Opcode.RETURN_VOID),
            )
        } else {
            if (p2 >= 16) return null
            listOf(
                BuilderInstruction21c(Opcode.CONST_STRING, 0, strRef),
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 4, p0, p1, p2, 0, 0, beforeExecuteDownloadRef),
                BuilderInstruction11x(Opcode.MOVE_RESULT, 0),
                BuilderInstruction21t(Opcode.IF_EQZ, 0, proceedLabel),
                BuilderInstruction10x(Opcode.RETURN_VOID),
            )
        }
        for (i in prologue.indices) {
            mutable.addInstruction(i, prologue[i])
        }
        return mutable
    }

    private fun wrapDownloadHolderMethod(
        entry: DexEntry,
        cls: ClassDef,
        method: Method,
        impl: MethodImplementation,
    ): Boolean {
        val origName = "drgOrig\$${method.name}"
        if (cls.methods.any { it.name == origName }) return false
        if (impl.instructions.any {
                ((it as? ReferenceInstruction)?.reference as? MethodReference)?.name == "overrideDownloadHolder"
            }
        ) {
            return false
        }

        val privFlags = (method.accessFlags and (
            AccessFlags.PUBLIC.value or
                AccessFlags.PROTECTED.value or
                AccessFlags.ABSTRACT.value or
                AccessFlags.BRIDGE.value
            ).inv()) or AccessFlags.PRIVATE.value

        val origClone = ImmutableMethod(
            cls.type,
            origName,
            method.parameters,
            method.returnType,
            privFlags,
            method.annotations,
            method.hiddenApiRestrictions,
            ImmutableMethodImplementation.of(impl),
        )
        entry.addMethod(cls, origClone)

        val paramWords = 1 + method.parameterTypes.size // this + Aweme (+ optional Z)
        val origRef = ImmutableMethodReference(
            cls.type,
            origName,
            method.parameterTypes.map { it.toString() },
            method.returnType,
        )
        val wrapper = MutableMethodImplementation(paramWords)
        wrapper.addInstruction(
            BuilderInstruction35c(
                Opcode.INVOKE_DIRECT,
                paramWords,
                0,
                1,
                if (paramWords >= 3) 2 else 0,
                0,
                0,
                origRef,
            ),
        )
        wrapper.addInstruction(
            BuilderInstruction35c(
                Opcode.INVOKE_STATIC,
                2,
                0,
                1,
                0,
                0,
                0,
                overrideHolderRef,
            ),
        )
        wrapper.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        entry.replaceMethod(cls, method, wrapper)
        return true
    }
}
