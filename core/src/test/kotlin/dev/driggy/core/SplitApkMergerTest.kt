package dev.driggy.core

import com.android.apksig.ApkVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SplitApkMergerTest {

    private fun buildMinimalBinaryManifest(packageName: String = "com.example.test", minSdk: Int = 26): ByteArray {
        val strings = listOf(
            "minSdkVersion",
            "http://schemas.android.com/apk/res/android",
            "android",
            "manifest",
            "package",
            packageName,
            "uses-sdk",
        )
        val poolBytes = ByteArrayOutputStream().apply {
            val offsets = IntArray(strings.size)
            val blob = ByteArrayOutputStream()
            for (i in strings.indices) {
                offsets[i] = blob.size()
                val raw = strings[i].toByteArray(Charsets.UTF_8)
                blob.write(strings[i].length)
                blob.write(raw.size)
                blob.write(raw)
                blob.write(0)
            }
            while (blob.size() % 4 != 0) blob.write(0)
            val stringsStart = 28 + offsets.size * 4
            val totalSize = stringsStart + blob.size()
            val hdr = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(0x0001).putShort(28).putInt(totalSize)
                .putInt(strings.size).putInt(0).putInt(1 shl 8)
                .putInt(stringsStart).putInt(0).array()
            write(hdr)
            val offBuf = ByteBuffer.allocate(offsets.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            offsets.forEach { offBuf.putInt(it) }
            write(offBuf.array())
            write(blob.toByteArray())
        }.toByteArray()

        val resMap = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0180).putShort(8).putInt(12).putInt(0x0101020c).array()

        fun chunk(type: Int, line: Int, body: ByteArray): ByteArray {
            val size = 16 + body.size
            val hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(type.toShort()).putShort(16).putInt(size).putInt(line).putInt(-1).array()
            return hdr + body
        }

        val nsStart = chunk(0x0100, 1, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())
        val manifestStart = chunk(
            0x0102, 1,
            ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(3).putShort(20).putShort(20).putShort(1).putShort(0).putShort(0).putShort(0)
                .putInt(-1).putInt(4).putInt(5).putShort(8).put(0).put(0x03).putInt(5)
                .array(),
        )
        val usesSdkStart = chunk(
            0x0102, 2,
            ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(6).putShort(20).putShort(20).putShort(1).putShort(0).putShort(0).putShort(0)
                .putInt(1).putInt(0).putInt(-1).putShort(8).put(0).put(0x10).putInt(minSdk)
                .array(),
        )
        val usesSdkEnd = chunk(0x0103, 2, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(6).array())
        val manifestEnd = chunk(0x0103, 3, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(3).array())
        val nsEnd = chunk(0x0101, 3, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())

        val body = poolBytes + resMap + nsStart + manifestStart + usesSdkStart + usesSdkEnd + manifestEnd + nsEnd
        val top = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0003).putShort(8).putInt(8 + body.size).array()
        return top + body
    }

    @Test
    fun `rejects incomplete base split without native libs`() {
        val candidate = File(System.getProperty("user.dir")).parentFile
            ?.listFiles { f -> f.isFile && f.name.startsWith("TikTok_") && f.name.endsWith(".apk") }
            ?.firstOrNull() ?: return

        val work = java.nio.file.Files.createTempDirectory("split-check").toFile()
        try {
            var thrown: Throwable? = null
            try {
                SplitApkMerger.prepare(candidate, work)
            } catch (t: Throwable) {
                thrown = t
            }
            assertTrue("Expected IllegalArgumentException for base-only split", thrown is IllegalArgumentException)
            assertTrue(thrown!!.message!!.contains("неполный базовый split APK"))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun `version comparison handles newer and tested versions`() {
        assertEquals("48.3.3", DriggyPatchEngine.TESTED_TIKTOK_VERSION)
        assertEquals(
            DriggyPatchEngine.VersionSupport.OFFICIALLY_TESTED,
            DriggyPatchEngine.classifyVersion("48.3.3"),
        )
        assertEquals(
            DriggyPatchEngine.VersionSupport.OFFICIALLY_TESTED,
            DriggyPatchEngine.classifyVersion("48.2.4"),
        )
        assertEquals(
            DriggyPatchEngine.VersionSupport.NEWER_UNTESTED,
            DriggyPatchEngine.classifyVersion("48.3.4"),
        )
        assertEquals(
            DriggyPatchEngine.VersionSupport.OLDER_UNTESTED,
            DriggyPatchEngine.classifyVersion("48.3.2"),
        )
        assertEquals(
            DriggyPatchEngine.VersionSupport.OLDER_UNTESTED,
            DriggyPatchEngine.classifyVersion("47.9.3"),
        )
    }

    @Test
    fun `apk builder aligns stored entries cleanly`() {
        val src = File.createTempFile("src", ".apk").apply { deleteOnExit() }
        val unsigned = File.createTempFile("unsigned", ".apk").apply { deleteOnExit() }
        val signed = File.createTempFile("signed", ".apk").apply { deleteOnExit() }
        val ks = File.createTempFile("keystore", ".p12").apply { delete(); deleteOnExit() }

        ZipOutputStream(src.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(buildMinimalBinaryManifest())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write("ARSC".toByteArray())
            zos.closeEntry()
            val soBytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
            val soCrc = java.util.zip.CRC32().apply { update(soBytes) }.value
            val soEntry = ZipEntry("lib/arm64-v8a/libtest.so").apply {
                method = ZipEntry.STORED
                size = soBytes.size.toLong()
                compressedSize = soBytes.size.toLong()
                crc = soCrc
            }
            zos.putNextEntry(soEntry)
            zos.write(soBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000".toByteArray())
            zos.closeEntry()
        }

        ApkBuilder.buildAndSign(
            sourceUniversalApk = src,
            modifiedDexes = emptyMap(),
            extraDexBytes = "dex\n035\u0000ext".toByteArray(),
            updatedManifestBytes = null,
            unsignedOut = unsigned,
            signedOut = signed,
            keyStoreFile = ks,
            minSdkVersion = 26,
        )

        assertTrue(signed.length() > 0)
        ZipFile(signed).use { zf ->
            assertEquals("classes2.dex", zf.getEntry("classes2.dex")?.name)
            assertEquals(ZipEntry.STORED, zf.getEntry("resources.arsc").method)
            assertEquals(ZipEntry.STORED, zf.getEntry("lib/arm64-v8a/libtest.so").method)
        }
        val verifier = ApkVerifier.Builder(signed).build().verify()
        assertTrue("Built APK must verify cleanly: ${verifier.errors}", verifier.isVerified)
    }

    @Test
    fun `apks split selector keeps all dynamic feature abi splits for chosen arch`() {
        val tags = listOf(
            "config.arm64_v8a",
            "config.armeabi_v7a",
            "df_location.config.arm64_v8a",
            "df_location.config.armeabi_v7a",
            "df_a_dex",
            "config.xxhdpi",
            "config.ru",
        )
        val hasLibs = listOf(true, true, true, true, false, false, false)

        val chosen = SplitApkMerger.selectSplitIndices(
            splitTags = tags,
            hasNativeLibsFlags = hasLibs,
            deviceAbis = listOf("arm64-v8a", "armeabi-v7a"),
        ).map { tags[it] }.toSet()

        assertTrue(chosen.contains("config.arm64_v8a"))
        assertTrue(chosen.contains("df_location.config.arm64_v8a"))
        assertTrue(chosen.contains("df_a_dex"))
        assertTrue(chosen.contains("config.xxhdpi"))
        assertTrue(chosen.contains("config.ru"))
        assertTrue(!chosen.contains("config.armeabi_v7a"))
        assertTrue(!chosen.contains("df_location.config.armeabi_v7a"))

        val v7aChosen = SplitApkMerger.selectSplitIndices(
            splitTags = tags,
            hasNativeLibsFlags = hasLibs,
            deviceAbis = listOf("armeabi-v7a"),
        ).map { tags[it] }.toSet()
        assertTrue(v7aChosen.contains("config.armeabi_v7a"))
        assertTrue(v7aChosen.contains("df_location.config.armeabi_v7a"))
        assertTrue(!v7aChosen.contains("config.arm64_v8a"))
    }
}
