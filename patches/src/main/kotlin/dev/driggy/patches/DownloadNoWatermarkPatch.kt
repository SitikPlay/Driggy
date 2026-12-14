/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Целевые перехваты моделей загрузки и отрисовки водяного знака основаны на MargyT
 * (https://git.narez.xyz/narezany/MargyT, @narezany) и реализованы на Kotlin/dexlib2.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Загрузка видео и фото-постов без водяного знака, а также снятие авторских запретов
 * на сохранение медиафайлов (ACL / isPreventDownload / allowDownload / Canvas watermark).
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
    private val markers = listOf("getDownloadAddr", "ACLCommonShare", "isPreventDownload", "[tiktok_logo]", "PhotoModeImageUrlModel", "allowDownload")

    private val fpDownload = Fingerprint(
        name = "VideoGetDownloadAddr",
        description = "Вызовы Video.getDownloadAddr, ACLCommonShare, PhotoModeImageUrlModel и Canvas watermark",
        required = true,
    )

    override val id: String = "download-no-watermark"
    override val name: String = "Загрузка без водяного знака"
    override val description: String =
        "Подменяет адрес скачивания видео и фото-постов на версию без логотипа TikTok и снимает запреты на сохранение."
    override val fingerprints: List<Fingerprint> = listOf(fpDownload)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val totalReplacements = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()

        context.forEachDex(quickByteMarkers = markers, parallelism = 4) { entry ->
            val dexFile = entry.dexFile()
            val callMask = PatchHelpers.buildTargetMethodMask(dexFile, callRules)
            val fieldMask = PatchHelpers.buildTargetFieldMask(dexFile, fieldRules)
            if (callMask == null && fieldMask == null) return@forEachDex true

            var dexHits = 0
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue
                val hasWatermarkString = PatchHelpers.classContainsStringLiteral(cls, "[tiktok_logo]")
                val activeCalls = if (hasWatermarkString) {
                    callRules
                } else {
                    callRules.filter { it.classAnchorString == null }
                }

                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val mightCall = callMask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, callMask)
                    val mightField = fieldMask != null && FastDexMethodScanner.mightContainFieldRead(impl, fieldMask)
                    if (!mightCall && !mightField) continue

                    val matchedCalls = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                    val matchedFields = mutableListOf<Pair<Int, PatchHelpers.FieldReadRedirect>>()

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
                    if (matchedCalls.isEmpty() && matchedFields.isEmpty()) continue

                    val mutable = MutableMethodImplementation(impl)
                    for ((hitIdx, rule) in matchedCalls) {
                        if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                            dexHits++
                            hitCounts.merge("${rule.owner}->${rule.methodName}", 1) { a, b -> a + b }
                        }
                    }
                    for ((hitIdx, fRule) in matchedFields.sortedByDescending { it.first }) {
                        if (PatchHelpers.rewriteFieldReadDescending(mutable, hitIdx, fRule)) {
                            dexHits++
                            hitCounts.merge("${fRule.owner}->${fRule.fieldName}", 1) { a, b -> a + b }
                        }
                    }
                    entry.replaceMethod(cls, method, mutable)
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
            details = "Видео=${hitCounts["$VIDEO->getDownloadAddr"] ?: 0}, ACL=$acl, Водяной знак Canvas=$wm, всего замен: $total",
        )
    }
}
