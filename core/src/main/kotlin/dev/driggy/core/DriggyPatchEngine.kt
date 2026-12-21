/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import com.android.tools.smali.dexlib2.Opcodes
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * Единая точка входа для проверки, слияния, патчинга и подписи APK TikTok.
 */
object DriggyPatchEngine {

    const val TESTED_TIKTOK_VERSION = "48.3.3"
    private val testedVersions = setOf(TESTED_TIKTOK_VERSION, "48.2.4")
    const val DRIGGY_INIT_PROVIDER = "dev.driggy.tiktok.DriggyInitProvider"
    const val DRIGGY_SETTINGS_ACTIVITY = "dev.driggy.tiktok.DriggySettingsActivity"
    const val DRIGGY_REGION_ACTIVITY = "dev.driggy.tiktok.DriggyRegionActivity"
    const val DRIGGY_AD_EDITOR_ACTIVITY = "dev.driggy.tiktok.DriggyAdEditorActivity"
    const val DRIGGY_ONBOARDING_ACTIVITY = "dev.driggy.tiktok.DriggyOnboardingActivity"
    const val DRIGGY_STREAK_JOB_SERVICE = "dev.driggy.tiktok.DriggyStreakJobService"
    const val DRIGGY_STREAK_ALARM_RECEIVER = "dev.driggy.tiktok.DriggyStreakAlarmReceiver"
    const val DRIGGY_STREAK_BOOT_RECEIVER = "dev.driggy.tiktok.DriggyStreakBootReceiver"

    enum class VersionSupport {
        OFFICIALLY_TESTED,
        NEWER_UNTESTED,
        OLDER_UNTESTED,
    }

    data class InspectionReport(
        val prepared: SplitApkMerger.PreparedInput,
        val versionSupport: VersionSupport,
        val warningMessage: String?,
    )

    data class ProgressUpdate(
        val message: String,
        val fraction: Float? = null,
    )

    data class PatchingReport(
        val outputApk: File,
        val outcomes: List<PatchOutcome>,
        val manifestInfo: AxmlEditor.ManifestInfo,
    )

    fun inspectInput(
        inputFile: File,
        workDir: File,
        deviceAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        onProgress: (String) -> Unit = {},
    ): InspectionReport {
        val prepared = SplitApkMerger.prepare(inputFile, workDir, deviceAbis, onProgress)
        val support = classifyVersion(prepared.manifest.versionName)
        val warning = when (support) {
            VersionSupport.OFFICIALLY_TESTED -> null
            VersionSupport.NEWER_UNTESTED ->
                "Версия TikTok ${prepared.manifest.versionName} новее проверенной $TESTED_TIKTOK_VERSION " +
                    "(не тестировалась). Если какой-то отпечаток изменился, сборщик покажет его."
            VersionSupport.OLDER_UNTESTED ->
                "Версия TikTok ${prepared.manifest.versionName} отличается от проверенной $TESTED_TIKTOK_VERSION " +
                    "(не тестировалась)."
        }
        return InspectionReport(
            prepared = prepared,
            versionSupport = support,
            warningMessage = warning,
        )
    }

    fun patchAndSign(
        inspection: InspectionReport,
        patches: List<BytecodePatch>,
        extensionDexBytes: ByteArray,
        workDir: File,
        outputApk: File,
        keyStoreFile: File,
        extraAssets: Map<String, ByteArray> = emptyMap(),
        onProgress: (String) -> Unit = {},
    ): PatchingReport = patchAndSignWithProgress(
        inspection = inspection,
        patches = patches,
        extensionDexBytes = extensionDexBytes,
        workDir = workDir,
        outputApk = outputApk,
        keyStoreFile = keyStoreFile,
        extraAssets = extraAssets,
        onProgress = { onProgress(it.message) },
    )

    fun patchAndSignWithProgress(
        inspection: InspectionReport,
        patches: List<BytecodePatch>,
        extensionDexBytes: ByteArray,
        workDir: File,
        outputApk: File,
        keyStoreFile: File,
        extraAssets: Map<String, ByteArray> = emptyMap(),
        onProgress: (ProgressUpdate) -> Unit = {},
    ): PatchingReport {
        val universalApk = inspection.prepared.universalApk
        val minSdk = inspection.prepared.manifest.minSdkVersion.coerceAtLeast(21)
        val opcodes = Opcodes.forApi(minSdk)

        onProgress(ProgressUpdate("Извлечение DEX-файлов на диск...", 0.02f))
        val dexDir = File(workDir, "dex").apply {
            deleteRecursively()
            mkdirs()
        }
        val dexEntries = mutableListOf<DexEntry>()
        var rawManifest: ByteArray? = null
        var rawArsc: ByteArray? = null

        ZipFile(universalApk).use { zip ->
            val manifestEntry = zip.getEntry("AndroidManifest.xml")
                ?: throw IllegalStateException("Отсутствует AndroidManifest.xml")
            rawManifest = zip.getInputStream(manifestEntry).use { it.readBytes() }
            rawArsc = zip.getEntry("resources.arsc")?.let { arscEntry ->
                zip.getInputStream(arscEntry).use { it.readBytes() }
            }

            val dexRegex = Regex("""classes(\d*)\.dex""")
            val sortedDexNames = zip.entries().asSequence()
                .map { it.name }
                .filter { dexRegex.matches(it) }
                .sortedBy { name ->
                    dexRegex.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                }
                .toList()

            val copyBuf = ByteArray(65536)
            val totalDex = sortedDexNames.size.coerceAtLeast(1)
            for (idx in sortedDexNames.indices) {
                val dexName = sortedDexNames[idx]
                val diskFile = File(dexDir, dexName)
                zip.getInputStream(zip.getEntry(dexName)).use { input ->
                    FileOutputStream(diskFile).use { output ->
                        while (true) {
                            val read = input.read(copyBuf)
                            if (read <= 0) break
                            output.write(copyBuf, 0, read)
                        }
                    }
                }
                dexEntries.add(DexEntry(dexName, diskFile, opcodes))
                val ratio = 0.02f + 0.06f * ((idx + 1).toFloat() / totalDex)
                onProgress(ProgressUpdate("Извлечено DEX: ${idx + 1} / $totalDex", ratio))
            }
        }

        val patchCount = patches.size.coerceAtLeast(1)
        var patchIdx = 0
        var activePatchLabel = ""
        val ctx = PatchExecutionContext(dexEntries) { done, total, dexName ->
            val patchSpan = 0.60f / patchCount
            val base = 0.08f + patchIdx * patchSpan
            val sub = if (total > 0) done.toFloat() / total else 1f
            val label = if (dexName.isNotEmpty()) {
                "$activePatchLabel ($done / $total • $dexName)"
            } else {
                "$activePatchLabel ($done / $total)"
            }
            onProgress(ProgressUpdate(label, (base + patchSpan * sub).coerceIn(0.08f, 0.68f)))
        }
        val outcomes = mutableListOf<PatchOutcome>()

        for (patch in patches) {
            activePatchLabel = "Патч: ${patch.id}"
            onProgress(ProgressUpdate("Применение: ${patch.name}...", 0.08f + (0.60f * patchIdx / patchCount)))
            val outcome = patch.apply(ctx)
            outcomes.add(outcome)
            ctx.runtimeProps["patch.${patch.id}.status"] = outcome.status.name
            ctx.runtimeProps["patch.${patch.id}.replacements"] = outcome.replacements.toString()
            if (outcome.details.isNotBlank()) {
                ctx.runtimeProps["patch.${patch.id}.details"] = outcome.details.replace("\n", " ")
            }
            if (outcome.missingFingerprints.isNotEmpty()) {
                ctx.runtimeProps["patch.${patch.id}.missing"] = outcome.missingFingerprints.joinToString(",")
            }
            patchIdx++
        }

        val modifiedDexFiles = LinkedHashMap<String, File>()
        for (entry in dexEntries) {
            if (entry.dirty) {
                entry.commitAndRelease()
            }
            if (entry.wasModified) {
                entry.diskFile?.let { modifiedDexFiles[entry.name] = it }
            }
        }

        onProgress(ProgressUpdate("Обновление AndroidManifest.xml и иконки Driggy...", 0.69f))
        val mergedExtraAssets = LinkedHashMap(extraAssets)
        var updatedArsc: ByteArray? = null
        val iconEntriesAdded = rawArsc?.let { baseArsc ->
            val bgBytes = loadResourceBytes("/dev/driggy/core/icons/ic_driggy_bg.png")
            val fgBytes = loadResourceBytes("/dev/driggy/core/icons/ic_driggy_fg.png")
            val legacyBytes = loadResourceBytes("/dev/driggy/core/icons/ic_driggy_legacy.png")
            if (bgBytes != null && fgBytes != null && legacyBytes != null) {
                ArscMerger.tryAddMipmapAdaptiveLauncherIcon(
                    baseArsc = baseArsc,
                    bgPath = "res/drg/ic_bg.png",
                    fgPath = "res/drg/ic_fg.png",
                    legacyPath = "res/drg/ic_legacy.png",
                    adaptiveXmlPath = "res/drg/ic_adaptive.xml",
                )?.let { res ->
                    updatedArsc = res.updatedArsc
                    mergedExtraAssets["res/drg/ic_bg.png"] = bgBytes
                    mergedExtraAssets["res/drg/ic_fg.png"] = fgBytes
                    mergedExtraAssets["res/drg/ic_legacy.png"] = legacyBytes
                    mergedExtraAssets["res/drg/ic_adaptive.xml"] =
                        AxmlEditor.buildAdaptiveIconXml(res.bgResId, res.fgResId)
                    res.launcherResId
                }
            } else {
                null
            }
        }

        val axml = AxmlEditor.parse(rawManifest!!)
        val manifestBefore = axml.inspect()
        val pkg = manifestBefore.packageName.ifBlank { "com.zhiliaoapp.musically" }
        axml.ensureProvider(DRIGGY_INIT_PROVIDER, "$pkg.driggy.init")
        axml.ensureActivity(DRIGGY_SETTINGS_ACTIVITY, "Driggy")
        axml.ensureActivity(DRIGGY_REGION_ACTIVITY, "Выбор региона")
        axml.ensureActivity(DRIGGY_AD_EDITOR_ACTIVITY, "Редактор рекламы")
        axml.ensureActivity(DRIGGY_ONBOARDING_ACTIVITY, "Быстрая настройка Driggy")
        axml.ensureUsesPermission("android.permission.RECEIVE_BOOT_COMPLETED")
        axml.ensureService(
            className = DRIGGY_STREAK_JOB_SERVICE,
            permission = "android.permission.BIND_JOB_SERVICE",
            exported = false,
        )
        axml.ensureReceiver(
            className = DRIGGY_STREAK_ALARM_RECEIVER,
            exported = false,
            enabled = true,
        )
        axml.ensureReceiver(
            className = DRIGGY_STREAK_BOOT_RECEIVER,
            exported = true,
            enabled = true,
            intentActions = listOf(
                "android.intent.action.BOOT_COMPLETED",
                "android.intent.action.LOCKED_BOOT_COMPLETED",
                "android.intent.action.MY_PACKAGE_REPLACED",
            ),
        )
        if (iconEntriesAdded != null) {
            val branding = axml.configureLauncherBranding(driggyIconResId = iconEntriesAdded, appName = "Driggy")
            ctx.runtimeProps["app_icon_driggy_id"] = "0x${branding.driggyIconResId.toString(16)}"
            ctx.runtimeProps["app_icon_tiktok_id"] = "0x${branding.originalIconResId.toString(16)}"
        }
        val updatedManifest = axml.build()

        onProgress(ProgressUpdate("Упаковка APK...", 0.70f))
        if (ctx.runtimeProps.isNotEmpty()) {
            val propsBody = ctx.runtimeProps.entries
                .sortedBy { it.key }
                .joinToString("\n") { (k, v) -> "$k=$v" } + "\n"
            mergedExtraAssets["assets/driggy_runtime.properties"] = propsBody.toByteArray(Charsets.UTF_8)
        }
        val unsignedApk = File(workDir, "driggy-unsigned.apk")
        try {
            ApkBuilder.buildAndSignFromFiles(
                sourceUniversalApk = universalApk,
                modifiedDexFiles = modifiedDexFiles,
                extraDexBytes = extensionDexBytes,
                updatedManifestBytes = updatedManifest,
                updatedArscBytes = updatedArsc,
                unsignedOut = unsignedApk,
                signedOut = outputApk,
                keyStoreFile = keyStoreFile,
                minSdkVersion = minSdk,
                extraEntries = mergedExtraAssets,
                onPackProgress = { done, total ->
                    if (done >= total) {
                        onProgress(ProgressUpdate("Подпись APK (apksig)...", 0.92f))
                    } else {
                        val ratio = 0.70f + 0.20f * (done.toFloat() / total.coerceAtLeast(1))
                        onProgress(ProgressUpdate("Упаковка APK: $done / $total файлов...", ratio))
                    }
                },
            )
        } finally {
            dexDir.deleteRecursively()
            unsignedApk.delete()
        }

        return PatchingReport(
            outputApk = outputApk,
            outcomes = outcomes,
            manifestInfo = inspection.prepared.manifest,
        )
    }

    private fun loadResourceBytes(path: String): ByteArray? =
        DriggyPatchEngine::class.java.getResourceAsStream(path)?.use { it.readBytes() }

    fun classifyVersion(versionName: String): VersionSupport {
        val current = versionName.trim()
        if (current in testedVersions) return VersionSupport.OFFICIALLY_TESTED
        val cmp = compareVersions(current, TESTED_TIKTOK_VERSION)
        return if (cmp > 0) VersionSupport.NEWER_UNTESTED else VersionSupport.OLDER_UNTESTED
    }

    fun compareVersions(a: String, b: String): Int {
        val pa = a.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        val pb = b.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
