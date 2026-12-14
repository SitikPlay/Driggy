/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import com.android.apksig.ApkSigner
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Потоковая упаковка пропатченного APK с выравниванием STORED-записей (.so на 16 КБ, resources.arsc на 4 Б)
 * и криптографической подписью (v1 + v2 + v3) через библиотеку apksig на устройстве.
 */
object ApkBuilder {

    private const val SIGNATURE_EXT_REGEX = """^META-INF/.*\.(SF|RSA|DSA|EC)$"""
    private const val STREAM_BUFFER_SIZE = 65536

    private sealed interface EntrySource {
        fun openStream(): InputStream
        fun knownSize(): Long? = null
        fun knownCrc(): Long? = null

        class FromZip(private val zip: ZipFile, private val entry: ZipEntry) : EntrySource {
            override fun openStream(): InputStream = zip.getInputStream(entry)
            override fun knownSize(): Long? = entry.size.takeIf { it >= 0 }
            override fun knownCrc(): Long? = entry.crc.takeIf { it >= 0 }
        }

        class FromFile(private val file: File) : EntrySource {
            override fun openStream(): InputStream = BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE)
            override fun knownSize(): Long = file.length()
        }

        class FromBytes(private val bytes: ByteArray) : EntrySource {
            override fun openStream(): InputStream = ByteArrayInputStream(bytes)
            override fun knownSize(): Long = bytes.size.toLong()
        }
    }

    fun buildAndSign(
        sourceUniversalApk: File,
        modifiedDexes: Map<String, ByteArray>,
        extraDexBytes: ByteArray?,
        updatedManifestBytes: ByteArray?,
        unsignedOut: File,
        signedOut: File,
        keyStoreFile: File,
        minSdkVersion: Int,
        keyAlias: String = "driggy",
        storePassword: String = "driggypass",
        keyPassword: String = "driggypass",
        extraEntries: Map<String, ByteArray> = emptyMap(),
        updatedArscBytes: ByteArray? = null,
    ) {
        val overrides = modifiedDexes.mapValues { (_, bytes) -> EntrySource.FromBytes(bytes) }
        writeAlignedApkInternal(
            sourceApk = sourceUniversalApk,
            dexOverrides = overrides,
            extraDexBytes = extraDexBytes,
            extraEntries = extraEntries,
            updatedManifestBytes = updatedManifestBytes,
            updatedArscBytes = updatedArscBytes,
            outFile = unsignedOut,
        )
        signApk(
            unsignedApk = unsignedOut,
            signedApk = signedOut,
            keyStoreFile = keyStoreFile,
            minSdkVersion = minSdkVersion,
            keyAlias = keyAlias,
            storePassword = storePassword,
            keyPassword = keyPassword,
        )
    }

    fun buildAndSignFromFiles(
        sourceUniversalApk: File,
        modifiedDexFiles: Map<String, File>,
        extraDexBytes: ByteArray?,
        updatedManifestBytes: ByteArray?,
        unsignedOut: File,
        signedOut: File,
        keyStoreFile: File,
        minSdkVersion: Int,
        keyAlias: String = "driggy",
        storePassword: String = "driggypass",
        keyPassword: String = "driggypass",
        extraEntries: Map<String, ByteArray> = emptyMap(),
        updatedArscBytes: ByteArray? = null,
        onPackProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val overrides = modifiedDexFiles.mapValues { (_, file) -> EntrySource.FromFile(file) }
        writeAlignedApkInternal(
            sourceApk = sourceUniversalApk,
            dexOverrides = overrides,
            extraDexBytes = extraDexBytes,
            extraEntries = extraEntries,
            updatedManifestBytes = updatedManifestBytes,
            updatedArscBytes = updatedArscBytes,
            outFile = unsignedOut,
            onEntryProgress = onPackProgress,
        )
        signApk(
            unsignedApk = unsignedOut,
            signedApk = signedOut,
            keyStoreFile = keyStoreFile,
            minSdkVersion = minSdkVersion,
            keyAlias = keyAlias,
            storePassword = storePassword,
            keyPassword = keyPassword,
        )
    }

    fun nextDexName(existingNames: Collection<String>): String {
        val used = HashSet<Int>()
        val regex = Regex("""classes(\d*)\.dex""")
        for (name in existingNames) {
            val m = regex.matchEntire(name) ?: continue
            used.add(m.groupValues[1].toIntOrNull() ?: 1)
        }
        var idx = 2
        while (idx in used) idx++
        return "classes$idx.dex"
    }

    fun writeAlignedApk(
        sourceApk: File,
        modifiedDexes: Map<String, ByteArray>,
        extraDexBytes: ByteArray?,
        updatedManifestBytes: ByteArray?,
        outFile: File,
        extraEntries: Map<String, ByteArray> = emptyMap(),
        updatedArscBytes: ByteArray? = null,
    ) {
        val overrides = modifiedDexes.mapValues { (_, bytes) -> EntrySource.FromBytes(bytes) }
        writeAlignedApkInternal(
            sourceApk = sourceApk,
            dexOverrides = overrides,
            extraDexBytes = extraDexBytes,
            extraEntries = extraEntries,
            updatedManifestBytes = updatedManifestBytes,
            updatedArscBytes = updatedArscBytes,
            outFile = outFile,
        )
    }

    private fun writeAlignedApkInternal(
        sourceApk: File,
        dexOverrides: Map<String, EntrySource>,
        extraDexBytes: ByteArray?,
        extraEntries: Map<String, ByteArray> = emptyMap(),
        updatedManifestBytes: ByteArray?,
        updatedArscBytes: ByteArray? = null,
        outFile: File,
        onEntryProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        outFile.parentFile?.mkdirs()
        val sigPattern = Regex(SIGNATURE_EXT_REGEX, RegexOption.IGNORE_CASE)
        val ioBuf = ByteArray(STREAM_BUFFER_SIZE)
        val deflateBuf = ByteArray(STREAM_BUFFER_SIZE)

        val rawCdMap = readZipCentralDirectory(sourceApk)

        ZipFile(sourceApk).use { zip ->
            RandomAccessFile(sourceApk, "r").use { sourceRaf ->
                val allNames = zip.entries().asSequence().map { it.name }.toList()
                val records = mutableListOf<WrittenEntry>()
                val lenBuf = ByteArray(4)

                FileOutputStream(outFile).use { fos ->
                    val bos = BufferedOutputStream(fos, STREAM_BUFFER_SIZE)
                    var cursor = 0L

                    fun writeRawEntry(raw: RawCdEntry) {
                        val nameBytes = raw.name.toByteArray(Charsets.UTF_8)
                        var flag = raw.flag and 0x0008.inv()
                        if (!nameBytes.all { it >= 0 }) flag = flag or 0x800
                        val method = raw.method
                        val stored = method == ZipEntry.STORED
                        val align = when {
                            stored && raw.name.endsWith(".so") -> 16384
                            stored -> 4
                            else -> 1
                        }
                        val dataPos = cursor + 30 + nameBytes.size
                        val pad = if (align > 1) ((-dataPos % align + align) % align).toInt() else 0
                        val localOffset = cursor

                        sourceRaf.seek(raw.localHeaderOffset + 26)
                        sourceRaf.readFully(lenBuf)
                        val localNameLen = (lenBuf[0].toInt() and 0xFF) or ((lenBuf[1].toInt() and 0xFF) shl 8)
                        val localExtraLen = (lenBuf[2].toInt() and 0xFF) or ((lenBuf[3].toInt() and 0xFF) shl 8)
                        val rawDataOffset = raw.localHeaderOffset + 30L + localNameLen + localExtraLen

                        val localHeader = buildLocalHeader(
                            flag = flag,
                            method = method,
                            dosTime = raw.dosTime,
                            dosDate = raw.dosDate,
                            crc = raw.crc,
                            compressedSize = raw.compressedSize,
                            uncompressedSize = raw.uncompressedSize,
                            nameLen = nameBytes.size,
                            padLen = pad,
                        )
                        bos.write(localHeader)
                        bos.write(nameBytes)
                        if (pad > 0) bos.write(ByteArray(pad))

                        sourceRaf.seek(rawDataOffset)
                        var remaining = raw.compressedSize
                        while (remaining > 0L) {
                            val toRead = minOf(ioBuf.size.toLong(), remaining).toInt()
                            sourceRaf.readFully(ioBuf, 0, toRead)
                            bos.write(ioBuf, 0, toRead)
                            remaining -= toRead
                        }

                        cursor += localHeader.size + nameBytes.size + pad + raw.compressedSize
                        records.add(
                            WrittenEntry(
                                nameBytes = nameBytes,
                                flag = flag,
                                method = method,
                                dosTime = raw.dosTime,
                                dosDate = raw.dosDate,
                                crc = raw.crc,
                                compressedSize = raw.compressedSize,
                                uncompressedSize = raw.uncompressedSize,
                                localOffset = localOffset,
                            ),
                        )
                    }

                    fun writeStreamingEntry(name: String, source: EntrySource, stored: Boolean) {
                    val nameBytes = name.toByteArray(Charsets.UTF_8)
                    val flag = if (nameBytes.all { it >= 0 }) 0 else 0x800
                    val method = if (stored) ZipEntry.STORED else ZipEntry.DEFLATED
                    val dosTime = 0
                    val dosDate = 0x21

                    val align = when {
                        stored && name.endsWith(".so") -> 16384
                        stored -> 4
                        else -> 1
                    }
                    val dataPos = cursor + 30 + nameBytes.size
                    val pad = if (align > 1) ((-dataPos % align + align) % align).toInt() else 0
                    val localOffset = cursor

                    if (stored) {
                        val knownCrc = source.knownCrc()
                        val knownSize = source.knownSize()
                        val (crc, size) = if (knownCrc != null && knownSize != null) {
                            knownCrc to knownSize
                        } else {
                            measureCrcAndSize(source, ioBuf)
                        }

                        val localHeader = buildLocalHeader(
                            flag = flag,
                            method = method,
                            dosTime = dosTime,
                            dosDate = dosDate,
                            crc = crc,
                            compressedSize = size,
                            uncompressedSize = size,
                            nameLen = nameBytes.size,
                            padLen = pad,
                        )
                        bos.write(localHeader)
                        bos.write(nameBytes)
                        if (pad > 0) bos.write(ByteArray(pad))
                        source.openStream().use { input ->
                            while (true) {
                                val read = input.read(ioBuf)
                                if (read <= 0) break
                                bos.write(ioBuf, 0, read)
                            }
                        }
                        cursor += localHeader.size + nameBytes.size + pad + size
                        records.add(
                            WrittenEntry(
                                nameBytes = nameBytes,
                                flag = flag,
                                method = method,
                                dosTime = dosTime,
                                dosDate = dosDate,
                                crc = crc,
                                compressedSize = size,
                                uncompressedSize = size,
                                localOffset = localOffset,
                            ),
                        )
                    } else {
                        val placeholderHeader = buildLocalHeader(
                            flag = flag,
                            method = method,
                            dosTime = dosTime,
                            dosDate = dosDate,
                            crc = 0L,
                            compressedSize = 0L,
                            uncompressedSize = 0L,
                            nameLen = nameBytes.size,
                            padLen = pad,
                        )
                        bos.write(placeholderHeader)
                        bos.write(nameBytes)
                        if (pad > 0) bos.write(ByteArray(pad))

                        val crc32 = CRC32()
                        val deflater = Deflater(Deflater.BEST_SPEED, true)
                        var uncompressedSize = 0L
                        var compressedSize = 0L
                        try {
                            source.openStream().use { input ->
                                while (true) {
                                    val read = input.read(ioBuf)
                                    if (read <= 0) break
                                    crc32.update(ioBuf, 0, read)
                                    uncompressedSize += read
                                    deflater.setInput(ioBuf, 0, read)
                                    while (!deflater.needsInput()) {
                                        val c = deflater.deflate(deflateBuf)
                                        if (c > 0) {
                                            bos.write(deflateBuf, 0, c)
                                            compressedSize += c
                                        }
                                    }
                                }
                            }
                            deflater.finish()
                            while (!deflater.finished()) {
                                val c = deflater.deflate(deflateBuf)
                                if (c > 0) {
                                    bos.write(deflateBuf, 0, c)
                                    compressedSize += c
                                }
                            }
                        } finally {
                            deflater.end()
                        }

                        bos.flush()
                        val endPos = dataPos + pad + compressedSize
                        val crc = crc32.value
                        val sizesPatch = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(crc.toInt())
                            .putInt(compressedSize.toInt())
                            .putInt(uncompressedSize.toInt())
                            .array()
                        val ch = fos.channel
                        ch.position(localOffset + 14)
                        val wrap = ByteBuffer.wrap(sizesPatch)
                        while (wrap.hasRemaining()) ch.write(wrap)
                        ch.position(endPos)

                        cursor = endPos
                        records.add(
                            WrittenEntry(
                                nameBytes = nameBytes,
                                flag = flag,
                                method = method,
                                dosTime = dosTime,
                                dosDate = dosDate,
                                crc = crc,
                                compressedSize = compressedSize,
                                uncompressedSize = uncompressedSize,
                                localOffset = localOffset,
                            ),
                        )
                    }
                }

                val totalEntries = allNames.size.coerceAtLeast(1)
                var processed = 0
                for (entry in zip.entries().asSequence()) {
                    processed++
                    if (processed % 150 == 0) {
                        onEntryProgress(processed, totalEntries)
                    }
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true) || sigPattern.matches(name)) continue
                    if (name == "assets/dexopt/baseline.prof" || name == "assets/dexopt/baseline.profm") continue
                    if (extraEntries.containsKey(name)) continue

                    val overrideSource = when {
                        name == "AndroidManifest.xml" && updatedManifestBytes != null ->
                            EntrySource.FromBytes(updatedManifestBytes)
                        name == "resources.arsc" && updatedArscBytes != null ->
                            EntrySource.FromBytes(updatedArscBytes)
                        dexOverrides.containsKey(name) -> dexOverrides[name]
                        else -> null
                    }

                    if (overrideSource == null) {
                        val raw = rawCdMap?.get(name)
                        val mustForceStoreArsc = name == "resources.arsc" && raw != null && raw.method != ZipEntry.STORED
                        if (raw != null && !mustForceStoreArsc && (raw.method == ZipEntry.STORED || raw.method == ZipEntry.DEFLATED)) {
                            writeRawEntry(raw)
                            continue
                        }
                    }

                    val source = overrideSource ?: EntrySource.FromZip(zip, entry)
                    val stored = if (overrideSource != null) {
                        name == "resources.arsc"
                    } else {
                        entry.method == ZipEntry.STORED || name == "resources.arsc"
                    }
                    writeStreamingEntry(name, source, stored)
                }
                onEntryProgress(totalEntries, totalEntries)

                if (extraDexBytes != null) {
                    val extraName = nextDexName(allNames)
                    writeStreamingEntry(extraName, EntrySource.FromBytes(extraDexBytes), stored = false)
                }

                for ((entryName, bytes) in extraEntries) {
                    writeStreamingEntry(entryName, EntrySource.FromBytes(bytes), stored = false)
                }

                val cdOffset = cursor
                var cdSize = 0L
                for (rec in records) {
                    val cdEntry = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0x02014B50)
                        .putShort(20)
                        .putShort(20)
                        .putShort(rec.flag.toShort())
                        .putShort(rec.method.toShort())
                        .putShort(rec.dosTime.toShort())
                        .putShort(rec.dosDate.toShort())
                        .putInt(rec.crc.toInt())
                        .putInt(rec.compressedSize.toInt())
                        .putInt(rec.uncompressedSize.toInt())
                        .putShort(rec.nameBytes.size.toShort())
                        .putShort(0)
                        .putShort(0)
                        .putShort(0)
                        .putShort(0)
                        .putInt(0)
                        .putInt(rec.localOffset.toInt())
                        .array()
                    bos.write(cdEntry)
                    bos.write(rec.nameBytes)
                    cdSize += cdEntry.size + rec.nameBytes.size
                }

                val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x06054B50)
                    .putShort(0)
                    .putShort(0)
                    .putShort(records.size.toShort())
                    .putShort(records.size.toShort())
                    .putInt(cdSize.toInt())
                    .putInt(cdOffset.toInt())
                    .putShort(0)
                    .array()
                bos.write(eocd)
                bos.flush()
                }
            }
        }
    }

    private class RawCdEntry(
        val name: String,
        val flag: Int,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
    )

    private fun readZipCentralDirectory(apkFile: File): Map<String, RawCdEntry>? {
        val len = apkFile.length()
        if (len < 22L) return null
        return try {
            RandomAccessFile(apkFile, "r").use { raf ->
                val tailSize = minOf(len, 65557L).toInt()
                val tailStart = len - tailSize
                val tail = ByteArray(tailSize)
                raf.seek(tailStart)
                raf.readFully(tail)

                val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
                var eocdPos = -1
                for (i in (tailSize - 22) downTo 0) {
                    if (tailBuf.getInt(i) == 0x06054B50) {
                        val commentLen = tailBuf.getShort(i + 20).toInt() and 0xFFFF
                        if (i + 22 + commentLen == tailSize) {
                            eocdPos = i
                            break
                        }
                    }
                }
                if (eocdPos < 0) return null

                val totalEntries = tailBuf.getShort(eocdPos + 10).toInt() and 0xFFFF
                val cdSizeLong = tailBuf.getInt(eocdPos + 12).toLong() and 0xFFFFFFFFL
                val cdOffset = tailBuf.getInt(eocdPos + 16).toLong() and 0xFFFFFFFFL
                if (totalEntries == 0xFFFF || cdSizeLong == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                    return null
                }
                if (cdSizeLong > 64L * 1024 * 1024 || cdOffset + cdSizeLong > len) {
                    return null
                }

                val cdBytes = ByteArray(cdSizeLong.toInt())
                raf.seek(cdOffset)
                raf.readFully(cdBytes)
                val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

                val map = HashMap<String, RawCdEntry>(totalEntries)
                var pos = 0
                for (n in 0 until totalEntries) {
                    if (pos + 46 > cdBytes.size || cdBuf.getInt(pos) != 0x02014B50) return null
                    val flag = cdBuf.getShort(pos + 8).toInt() and 0xFFFF
                    val method = cdBuf.getShort(pos + 10).toInt() and 0xFFFF
                    val dosTime = cdBuf.getShort(pos + 12).toInt() and 0xFFFF
                    val dosDate = cdBuf.getShort(pos + 14).toInt() and 0xFFFF
                    val crc = cdBuf.getInt(pos + 16).toLong() and 0xFFFFFFFFL
                    val compSize = cdBuf.getInt(pos + 20).toLong() and 0xFFFFFFFFL
                    val uncompSize = cdBuf.getInt(pos + 24).toLong() and 0xFFFFFFFFL
                    val nameLen = cdBuf.getShort(pos + 28).toInt() and 0xFFFF
                    val extraLen = cdBuf.getShort(pos + 30).toInt() and 0xFFFF
                    val commentLen = cdBuf.getShort(pos + 32).toInt() and 0xFFFF
                    val localOffset = cdBuf.getInt(pos + 42).toLong() and 0xFFFFFFFFL
                    if (compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) {
                        return null
                    }
                    if (pos + 46 + nameLen > cdBytes.size) return null
                    val charset = if ((flag and 0x800) != 0) Charsets.UTF_8 else Charsets.ISO_8859_1
                    val name = String(cdBytes, pos + 46, nameLen, charset)
                    map[name] = RawCdEntry(
                        name = name,
                        flag = flag,
                        method = method,
                        dosTime = dosTime,
                        dosDate = dosDate,
                        crc = crc,
                        compressedSize = compSize,
                        uncompressedSize = uncompSize,
                        localHeaderOffset = localOffset,
                    )
                    pos += 46 + nameLen + extraLen + commentLen
                }
                map
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildLocalHeader(
        flag: Int,
        method: Int,
        dosTime: Int,
        dosDate: Int,
        crc: Long,
        compressedSize: Long,
        uncompressedSize: Long,
        nameLen: Int,
        padLen: Int,
    ): ByteArray = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(0x04034B50)
        .putShort(20)
        .putShort(flag.toShort())
        .putShort(method.toShort())
        .putShort(dosTime.toShort())
        .putShort(dosDate.toShort())
        .putInt(crc.toInt())
        .putInt(compressedSize.toInt())
        .putInt(uncompressedSize.toInt())
        .putShort(nameLen.toShort())
        .putShort(padLen.toShort())
        .array()

    private fun measureCrcAndSize(source: EntrySource, buf: ByteArray): Pair<Long, Long> {
        val crc = CRC32()
        var size = 0L
        source.openStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                crc.update(buf, 0, read)
                size += read
            }
        }
        return crc.value to size
    }

    fun signApk(
        unsignedApk: File,
        signedApk: File,
        keyStoreFile: File,
        minSdkVersion: Int,
        keyAlias: String = "driggy",
        storePassword: String = "driggypass",
        keyPassword: String = "driggypass",
    ) {
        val (privateKey, cert) = loadOrGenerateKey(keyStoreFile, keyAlias, storePassword, keyPassword)
        val signerConfig = ApkSigner.SignerConfig.Builder(keyAlias, privateKey, listOf(cert)).build()

        signedApk.parentFile?.mkdirs()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(signedApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(minSdkVersion)
            .build()
            .sign()
    }

    /**
     * Загружает постоянный локальный ключ из PKCS12-хранилища или создаёт новый
     * через Java Security API, чтобы будущие обновления ставились поверх.
     */
    private fun loadOrGenerateKey(
        keyStoreFile: File,
        alias: String,
        storePassword: String,
        keyPassword: String,
    ): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("PKCS12")
        if (!keyStoreFile.isFile) {
            keyStoreFile.parentFile?.mkdirs()
            val pair = generateSelfSignedRsaKeyPair()
            ks.load(null, null)
            ks.setKeyEntry(alias, pair.first, keyPassword.toCharArray(), arrayOf(pair.second))
            FileOutputStream(keyStoreFile).use { ks.store(it, storePassword.toCharArray()) }
        } else {
            keyStoreFile.inputStream().use { ks.load(it, storePassword.toCharArray()) }
        }
        val key = ks.getKey(alias, keyPassword.toCharArray()) as PrivateKey
        val cert = ks.getCertificate(alias) as X509Certificate
        return key to cert
    }

    /**
     * Генерирует самоподписанный RSA-2048 X.509 v3 сертификат на чистом Java/Android API
     * без внешних библиотек (BouncyCastle/sun.security не требуются).
     */
    private fun generateSelfSignedRsaKeyPair(): Pair<PrivateKey, X509Certificate> {
        val kpg = java.security.KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val certBytes = MinimalX509Builder.buildSelfSigned(kp.public, kp.private, "CN=Driggy, O=Personal")
        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(certBytes.inputStream()) as X509Certificate
        return kp.private to cert
    }

    private class WrittenEntry(
        val nameBytes: ByteArray,
        val flag: Int,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localOffset: Long,
    )
}
