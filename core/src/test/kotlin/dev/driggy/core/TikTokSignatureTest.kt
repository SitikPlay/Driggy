package dev.driggy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TikTokSignatureTest {

    @Test
    fun `refuses patching when reference hash is blank or invalid`() {
        val dummy = File.createTempFile("dummy", ".apk").apply { deleteOnExit() }
        val blankResult = TikTokSignature.verifyApk(dummy, "")
        assertFalse(blankResult.valid)
        assertTrue(blankResult.message.contains("OFFICIAL_TIKTOK_CERT_SHA256"))

        assertFalse(TikTokSignature.isReferenceConfigured(""))
        assertFalse(TikTokSignature.isReferenceConfigured("1234"))
        assertTrue(TikTokSignature.isReferenceConfigured(TikTokSignature.OFFICIAL_TIKTOK_CERT_SHA256))
    }

    @Test
    fun `rejects unsigned zip archive`() {
        val unsigned = File.createTempFile("unsigned", ".apk").apply { deleteOnExit() }
        ZipOutputStream(FileOutputStream(unsigned)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
        }
        val res = TikTokSignature.verifyApk(unsigned)
        assertFalse(res.valid)
    }

    @Test
    fun `verifies real TikTok apk when present in workspace`() {
        val candidate = File(System.getProperty("user.dir")).parentFile
            ?.listFiles { f -> f.isFile && f.name.startsWith("TikTok_") && f.name.endsWith(".apk") }
            ?.firstOrNull() ?: return

        val res = TikTokSignature.verifyApk(candidate)
        assertTrue("Expected valid signature: ${res.message}", res.valid)
        assertEquals(TikTokSignature.OFFICIAL_TIKTOK_CERT_SHA256, res.actualCertSha256.first())
    }
}
