/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AxmlStreaksComponentsTest {

    @Test
    fun `ensureUsesPermission ensureService and ensureReceiver preserve valid AXML roundtrip`() {
        val raw = minimalManifestAxml()
        val editor = AxmlEditor.parse(raw)
        editor.ensureUsesPermission("android.permission.RECEIVE_BOOT_COMPLETED")
        editor.ensureUsesPermission("android.permission.RECEIVE_BOOT_COMPLETED") // идемпотентность
        editor.ensureService(
            className = DriggyPatchEngine.DRIGGY_STREAK_JOB_SERVICE,
            permission = "android.permission.BIND_JOB_SERVICE",
            exported = false,
        )
        editor.ensureReceiver(
            className = DriggyPatchEngine.DRIGGY_STREAK_ALARM_RECEIVER,
            exported = false,
            enabled = true,
        )
        editor.ensureReceiver(
            className = DriggyPatchEngine.DRIGGY_STREAK_BOOT_RECEIVER,
            exported = true,
            enabled = true,
            intentActions = listOf(
                "android.intent.action.BOOT_COMPLETED",
                "android.intent.action.LOCKED_BOOT_COMPLETED",
            ),
        )

        val rebuilt = editor.build()
        val reparsed = AxmlEditor.parse(rebuilt)
        assertTrue("package intact", reparsed.inspect().packageName == "com.zhiliaoapp.musically")

        val asAscii = String(rebuilt, Charsets.UTF_8)
        assertTrue(asAscii.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertTrue(asAscii.contains(DriggyPatchEngine.DRIGGY_STREAK_JOB_SERVICE))
        assertTrue(asAscii.contains("android.permission.BIND_JOB_SERVICE"))
        assertTrue(asAscii.contains(DriggyPatchEngine.DRIGGY_STREAK_ALARM_RECEIVER))
        assertTrue(asAscii.contains(DriggyPatchEngine.DRIGGY_STREAK_BOOT_RECEIVER))
        assertTrue(asAscii.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(asAscii.contains("android.intent.action.LOCKED_BOOT_COMPLETED"))
    }

    private fun minimalManifestAxml(): ByteArray {
        val strings = listOf(
            "minSdkVersion",
            "http://schemas.android.com/apk/res/android",
            "android",
            "manifest",
            "package",
            "com.zhiliaoapp.musically",
            "uses-sdk",
            "application",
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
                .putInt(1).putInt(0).putInt(-1).putShort(8).put(0).put(0x10).putInt(26)
                .array(),
        )
        val usesSdkEnd = chunk(0x0103, 2, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(6).array())
        val appStart = chunk(
            0x0102, 3,
            ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(7).putShort(20).putShort(20).putShort(0).putShort(0).putShort(0).putShort(0)
                .array(),
        )
        val appEnd = chunk(0x0103, 3, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(7).array())
        val manifestEnd = chunk(0x0103, 4, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(3).array())
        val nsEnd = chunk(0x0101, 4, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())

        val body = poolBytes + resMap + nsStart + manifestStart + usesSdkStart + usesSdkEnd + appStart + appEnd + manifestEnd + nsEnd
        val top = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0003).putShort(8).putInt(8 + body.size).array()
        return top + body
    }
}
