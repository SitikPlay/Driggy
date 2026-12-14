package dev.driggy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class AxmlEditorTest {

    @Test
    fun `strips split metadata and registers driggy provider and settings activity on real manifest if present`() {
        val candidate = File(System.getProperty("user.dir")).parentFile
            ?.listFiles { f -> f.isFile && f.name.startsWith("TikTok_") && f.name.endsWith(".apk") }
            ?.firstOrNull() ?: return

        val manifestBytes = ZipFile(candidate).use { zf ->
            zf.getInputStream(zf.getEntry("AndroidManifest.xml")).use { it.readBytes() }
        }
        val editor = AxmlEditor.parse(manifestBytes)
        val before = editor.inspect()
        assertEquals("com.zhiliaoapp.musically", before.packageName)
        assertTrue(before.versionName.isNotEmpty())
        assertTrue(before.isSplitRequired)

        editor.stripSplitMetadata()
        editor.ensureProvider(DriggyPatchEngine.DRIGGY_INIT_PROVIDER, "${before.packageName}.driggy.init")
        editor.ensureActivity(DriggyPatchEngine.DRIGGY_SETTINGS_ACTIVITY, "Driggy")
        val branding = editor.configureLauncherBranding(driggyIconResId = 0x7f0e0007, appName = "Driggy")
        val rebuilt = editor.build()

        val rebuiltEditor = AxmlEditor.parse(rebuilt)
        val after = rebuiltEditor.inspect()
        assertEquals(before.packageName, after.packageName)
        assertEquals(before.versionName, after.versionName)
        assertFalse(after.isSplitRequired)
        assertTrue(rebuiltEditor.hasProvider(DriggyPatchEngine.DRIGGY_INIT_PROVIDER))
        assertTrue(rebuiltEditor.hasActivity(DriggyPatchEngine.DRIGGY_SETTINGS_ACTIVITY))
        assertTrue(rebuiltEditor.hasActivityAlias("dev.driggy.tiktok.LauncherDriggy"))
        assertTrue(rebuiltEditor.hasActivityAlias("dev.driggy.tiktok.LauncherTikTok"))
        assertTrue(rebuiltEditor.hasActivityAlias("com.ss.android.ugc.aweme.splash.SplashActivity"))
        assertTrue(branding.originalIconResId != 0)

        val adaptiveXml = AxmlEditor.buildAdaptiveIconXml(0x7f0e0005, 0x7f0e0006)
        assertTrue(adaptiveXml.isNotEmpty())
        AxmlEditor.parse(adaptiveXml)

        val arscBytes = ZipFile(candidate).use { zf ->
            zf.getEntry("resources.arsc")?.let { e -> zf.getInputStream(e).use { it.readBytes() } }
        }
        if (arscBytes != null) {
            val iconRes = ArscMerger.addMipmapAdaptiveLauncherIcon(
                baseArsc = arscBytes,
                bgPath = "res/drg/ic_bg.png",
                fgPath = "res/drg/ic_fg.png",
                legacyPath = "res/drg/ic_legacy.png",
                adaptiveXmlPath = "res/drg/ic_adaptive.xml",
            )
            assertEquals(iconRes.bgResId + 1, iconRes.fgResId)
            assertEquals(iconRes.fgResId + 1, iconRes.launcherResId)
            // Проверяем, что модифицированная ARSC-таблица повторно парсится без ошибок
            ArscMerger.merge(iconRes.updatedArsc, emptyList())
        }
    }
}
