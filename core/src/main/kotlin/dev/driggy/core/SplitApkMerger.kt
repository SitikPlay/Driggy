/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Принимает .apk, .apkm, .xapk и .apks, проверяет подпись каждого APK-компонента
 * против OFFICIAL_TIKTOK_CERT_SHA256 и потоково склеивает split-пакеты в один универсальный APK.
 */
object SplitApkMerger {

    private const val STREAM_BUFFER_SIZE = 65536
    private val KNOWN_ABIS = listOf("arm64_v8a", "armeabi_v7a", "x86_64", "armeabi", "x86")

    data class PreparedInput(
        val universalApk: File,
        val manifest: AxmlEditor.ManifestInfo,
        val signature: TikTokSignature.VerificationResult,
        val wasSplitBundle: Boolean,
        val mergedSplitNames: List<String>,
    )

    fun prepare(
        inputFile: File,
        workDir: File,
        deviceAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        onStatus: (String) -> Unit = {},
    ): PreparedInput {
        require(inputFile.isFile) { "Входной файл не найден: ${inputFile.absolutePath}" }
        workDir.mkdirs()

        val extractedDir = File(workDir, "splits")
        extractedDir.deleteRecursively()
        extractedDir.mkdirs()

        val embeddedApks = extractApkEntriesIfBundle(inputFile, extractedDir)
        if (embeddedApks.isEmpty()) {
            onStatus("Проверка подписи APK...")
            val sig = TikTokSignature.verifyApk(inputFile)
            if (!sig.valid) {
                throw SecurityException(sig.message)
            }
            val manifest = readManifest(inputFile)
            validateTargetPackage(manifest)
            if (manifest.isSplitRequired && !hasNativeLibs(inputFile)) {
                throw IllegalArgumentException(
                    "Выбран неполный базовый split APK (требует split-пакеты: ${manifest.requiredSplitTypes ?: "abi/density"}, " +
                        "без нативных библиотек .so). Выбери полный .apks / .apkm / .xapk или универсальный APK.",
                )
            }
            val copy = File(workDir, "base-universal.apk")
            inputFile.copyTo(copy, overwrite = true)
            return PreparedInput(
                universalApk = copy,
                manifest = manifest,
                signature = sig,
                wasSplitBundle = false,
                mergedSplitNames = emptyList(),
            )
        }

        onStatus("Найдено split-компонентов: ${embeddedApks.size}. Проверка подписей...")
        val inspected = embeddedApks.map { apk ->
            val sig = TikTokSignature.verifyApk(apk)
            if (!sig.valid) {
                throw SecurityException("Компонент '${apk.name}' не прошёл проверку подписи:\n${sig.message}")
            }
            Triple(apk, readManifest(apk), sig)
        }

        val baseTriple = inspected.firstOrNull { (_, info, _) ->
            info.packageName == TikTokSignature.OFFICIAL_TIKTOK_PACKAGE && info.splitName.isNullOrEmpty()
        } ?: inspected.firstOrNull { (file, _, _) ->
            file.name.equals("base.apk", ignoreCase = true)
        } ?: throw IllegalStateException("Внутри архива не найден базовый APK (${TikTokSignature.OFFICIAL_TIKTOK_PACKAGE}).")

        val baseApk = baseTriple.first
        val baseInfo = baseTriple.second
        validateTargetPackage(baseInfo)

        val selectedSplits = selectSplits(
            splits = inspected.filter { it.first != baseApk },
            deviceAbis = deviceAbis,
        )

        onStatus("Склейка base.apk и ${selectedSplits.size} split-пакетов...")
        val mergedFile = File(workDir, "merged-universal.apk")
        mergeIntoUniversal(baseApk, selectedSplits.map { it.first }, mergedFile)
        extractedDir.deleteRecursively()

        return PreparedInput(
            universalApk = mergedFile,
            manifest = readManifest(mergedFile),
            signature = baseTriple.third,
            wasSplitBundle = true,
            mergedSplitNames = selectedSplits.map { it.first.name },
        )
    }

    private fun extractApkEntriesIfBundle(inputFile: File, destDir: File): List<File> {
        val result = mutableListOf<File>()
        ZipFile(inputFile).use { zip ->
            val apkEntries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                .toList()
            if (apkEntries.isEmpty()) return emptyList()

            for (entry in apkEntries) {
                val safeName = File(entry.name).name
                val outFile = File(destDir, safeName)
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
                result.add(outFile)
            }
        }
        return result
    }

    internal fun extractAbiTag(splitTagOrName: String): String? {
        val tag = splitTagOrName.replace('-', '_').lowercase()
        return KNOWN_ABIS.firstOrNull { abi ->
            tag == abi || tag.endsWith(".$abi") || tag.endsWith("_$abi")
        }
    }

    internal fun selectSplitIndices(
        splitTags: List<String>,
        hasNativeLibsFlags: List<Boolean>,
        deviceAbis: List<String>,
    ): List<Int> {
        val normalizedDeviceAbis = deviceAbis.map { it.replace('-', '_').lowercase() }
        val abiTagged = mutableListOf<Pair<String, Int>>()
        val otherIndices = mutableListOf<Int>()

        splitTags.forEachIndexed { idx, tag ->
            val abiHit = extractAbiTag(tag)
            if (abiHit != null) {
                abiTagged.add(abiHit to idx)
            } else {
                otherIndices.add(idx)
            }
        }

        // Оставляем ВСЕ split-пакеты одного выбранного ABI (включая dynamic features df_*.config.<abi>),
        // а если ни один ABI устройства не найден в наборе, берём первый доступный ABI из архива.
        val chosenAbiIndices = if (abiTagged.isNotEmpty()) {
            val targetAbi = normalizedDeviceAbis.firstOrNull { pref ->
                abiTagged.any { it.first == pref }
            } ?: abiTagged.first().first
            abiTagged.filter { it.first == targetAbi }.map { it.second }
        } else {
            hasNativeLibsFlags.indices.filter { hasNativeLibsFlags[it] }
        }

        return chosenAbiIndices + otherIndices
    }

    private fun selectSplits(
        splits: List<Triple<File, AxmlEditor.ManifestInfo, TikTokSignature.VerificationResult>>,
        deviceAbis: List<String>,
    ): List<Triple<File, AxmlEditor.ManifestInfo, TikTokSignature.VerificationResult>> {
        val chosenIndices = selectSplitIndices(
            splitTags = splits.map { it.second.splitName ?: it.first.nameWithoutExtension },
            hasNativeLibsFlags = splits.map { hasNativeLibs(it.first) },
            deviceAbis = deviceAbis,
        )
        return chosenIndices.map { splits[it] }
    }

    private fun mergeIntoUniversal(baseApk: File, splitApks: List<File>, outApk: File) {
        val writtenNames = HashSet<String>()
        val ioBuf = ByteArray(STREAM_BUFFER_SIZE)
        var nextDexIndex = 1

        ZipFile(baseApk).use { baseZip ->
            val dexRegex = Regex("""classes(\d*)\.dex""")
            baseZip.entries().asSequence().forEach { e ->
                val m = dexRegex.matchEntire(e.name)
                if (m != null) {
                    val idx = m.groupValues[1].toIntOrNull() ?: 1
                    if (idx >= nextDexIndex) nextDexIndex = idx + 1
                }
            }
        }

        // Объединяем resources.arsc только если хотя бы один выбранный split действительно содержит resources.arsc
        var mergedArsc: ByteArray? = buildMergedArscIfNeeded(baseApk, splitApks)
        val dexEntryRegex = Regex("""classes(\d*)\.dex""")

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outApk), STREAM_BUFFER_SIZE)).use { zos ->
            zos.setLevel(4)

            ZipFile(baseApk).use { baseZip ->
                for (entry in baseZip.entries().asSequence()) {
                    if (entry.isDirectory || isSignatureOrProfile(entry.name)) continue
                    val name = entry.name

                    if (name == "AndroidManifest.xml") {
                        val rawManifest = baseZip.getInputStream(entry).use { it.readBytes() }
                        val axml = AxmlEditor.parse(rawManifest)
                        axml.stripSplitMetadata()
                        writeBytesZipEntry(zos, name, axml.build(), stored = false)
                        writtenNames.add(name)
                        continue
                    }

                    if (name == "resources.arsc" && mergedArsc != null) {
                        writeBytesZipEntry(zos, name, mergedArsc!!, stored = true)
                        mergedArsc = null
                        writtenNames.add(name)
                        continue
                    }

                    val stored = entry.method == ZipEntry.STORED || shouldStoreUncompressed(name)
                    writeStreamedZipEntry(
                        zos = zos,
                        name = name,
                        stored = stored,
                        knownSize = entry.size,
                        knownCrc = entry.crc,
                        buf = ioBuf,
                    ) { baseZip.getInputStream(entry) }
                    writtenNames.add(name)
                }
            }

            for (split in splitApks) {
                ZipFile(split).use { splitZip ->
                    for (entry in splitZip.entries().asSequence()) {
                        if (entry.isDirectory || isSignatureOrProfile(entry.name)) continue
                        val name = entry.name
                        if (name == "AndroidManifest.xml" || name == "resources.arsc") continue

                        val targetName = if (dexEntryRegex.matches(name)) {
                            val newDexName = if (nextDexIndex == 1) "classes.dex" else "classes${nextDexIndex}.dex"
                            nextDexIndex++
                            newDexName
                        } else if (writtenNames.contains(name)) {
                            continue
                        } else {
                            name
                        }

                        val stored = if (dexEntryRegex.matches(name)) {
                            false
                        } else {
                            entry.method == ZipEntry.STORED || shouldStoreUncompressed(targetName)
                        }
                        writeStreamedZipEntry(
                            zos = zos,
                            name = targetName,
                            stored = stored,
                            knownSize = entry.size,
                            knownCrc = entry.crc,
                            buf = ioBuf,
                        ) { splitZip.getInputStream(entry) }
                        writtenNames.add(targetName)
                    }
                }
            }
        }
    }

    private fun buildMergedArscIfNeeded(baseApk: File, splitApks: List<File>): ByteArray? {
        val splitArscBlobs = mutableListOf<ByteArray>()
        for (split in splitApks) {
            ZipFile(split).use { splitZip ->
                val arscEntry = splitZip.getEntry("resources.arsc") ?: return@use
                splitArscBlobs.add(splitZip.getInputStream(arscEntry).use { it.readBytes() })
            }
        }
        if (splitArscBlobs.isEmpty()) return null

        val baseArsc = ZipFile(baseApk).use { baseZip ->
            val entry = baseZip.getEntry("resources.arsc")
                ?: throw IllegalStateException("В base.apk отсутствует resources.arsc")
            baseZip.getInputStream(entry).use { it.readBytes() }
        }
        return ArscMerger.merge(baseArsc, splitArscBlobs)
    }

    private fun writeBytesZipEntry(zos: ZipOutputStream, name: String, data: ByteArray, stored: Boolean) {
        val ze = ZipEntry(name)
        if (stored) {
            ze.method = ZipEntry.STORED
            ze.size = data.size.toLong()
            ze.compressedSize = data.size.toLong()
            val crc = CRC32()
            crc.update(data)
            ze.crc = crc.value
        } else {
            ze.method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(ze)
        zos.write(data)
        zos.closeEntry()
    }

    private fun writeStreamedZipEntry(
        zos: ZipOutputStream,
        name: String,
        stored: Boolean,
        knownSize: Long,
        knownCrc: Long,
        buf: ByteArray,
        openStream: () -> InputStream,
    ) {
        val ze = ZipEntry(name)
        if (stored) {
            val (size, crc) = if (knownSize >= 0 && knownCrc >= 0) {
                knownSize to knownCrc
            } else {
                val crc32 = CRC32()
                var total = 0L
                openStream().use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        crc32.update(buf, 0, read)
                        total += read
                    }
                }
                total to crc32.value
            }
            ze.method = ZipEntry.STORED
            ze.size = size
            ze.compressedSize = size
            ze.crc = crc
        } else {
            ze.method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(ze)
        openStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                zos.write(buf, 0, read)
            }
        }
        zos.closeEntry()
    }

    private fun readManifest(apk: File): AxmlEditor.ManifestInfo {
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw IllegalStateException("В ${apk.name} отсутствует AndroidManifest.xml")
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            return AxmlEditor.parse(bytes).inspect()
        }
    }

    private fun validateTargetPackage(info: AxmlEditor.ManifestInfo) {
        if (info.packageName != TikTokSignature.OFFICIAL_TIKTOK_PACKAGE) {
            throw IllegalArgumentException(
                "Выбранный файл имеет пакет '${info.packageName}', а ожидался '${TikTokSignature.OFFICIAL_TIKTOK_PACKAGE}'.",
            )
        }
    }

    private fun hasNativeLibs(apk: File): Boolean = ZipFile(apk).use { zip ->
        zip.entries().asSequence().any { !it.isDirectory && it.name.startsWith("lib/") && it.name.endsWith(".so") }
    }

    private fun isSignatureOrProfile(name: String): Boolean {
        val u = name.uppercase()
        if (u == "META-INF/MANIFEST.MF") return true
        if (u.startsWith("META-INF/") && (u.endsWith(".SF") || u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC"))) {
            return true
        }
        return name == "assets/dexopt/baseline.prof" || name == "assets/dexopt/baseline.profm"
    }

    private fun shouldStoreUncompressed(name: String): Boolean =
        name == "resources.arsc"
}
