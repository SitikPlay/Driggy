package dev.driggy.builder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuilderTest {

    @Test
    fun `parses catalog json for official tiktok apk source`() {
        val sampleJson = """
            {
              "mods": [
                {
                  "id": "margyt",
                  "releases": [
                    {
                      "version": "2.5.2",
                      "beta": false,
                      "base": {
                        "name": "TikTok 47.9.3",
                        "size": 483027063,
                        "sources": [
                          {
                            "name": "example",
                            "url": "https://example.org/tiktok-47-9-3.apk"
                          }
                        ]
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val entry = ApkDownloader.parseLatestTikTokSource(sampleJson)
        assertEquals("TikTok 47.9.3", entry.versionName)
        assertEquals(483027063L, entry.expectedSize)
        assertEquals("https://example.org/tiktok-47-9-3.apk", entry.sourceUrl)
    }

    @Test(expected = ApkDownloader.BlockedByServerException::class)
    fun `throws blocked exception on cloudflare html challenge`() {
        ApkDownloader.parseLatestTikTokSource("<!DOCTYPE html><html><title>Just a moment...</title></html>")
    }

    @Test
    fun `packs local badges json and png icons into assets map`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("driggy-badges-test").toFile()
        try {
            val json = File(tmpDir, "badges.json").apply {
                writeText("""{"badges":[{"id":"dev","users":["123"],"icon":"driggy_badges/dev.png"}]}""")
            }
            val icons = File(tmpDir, "badge_icons").apply { mkdirs() }
            File(icons, "dev.png").writeBytes(byteArrayOf(1, 2, 3, 4))

            val (assets, count) = BadgeAssetsLoader.loadExtraAssets(json, icons)
            assertEquals(1, count)
            assertTrue(assets.containsKey("assets/driggy_badges.json"))
            assertTrue(assets.containsKey("assets/driggy_badges/dev.png"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
