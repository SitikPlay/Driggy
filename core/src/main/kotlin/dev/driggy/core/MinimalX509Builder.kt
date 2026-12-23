/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.security.auth.x500.X500Principal

/**
 * Компактный DER-генератор самоподписанного X.509-сертификата (SHA256withRSA),
 * работающий одинаково на Android и в JVM без sun.security.* и BouncyCastle.
 */
internal object MinimalX509Builder {

    fun buildSelfSigned(publicKey: PublicKey, privateKey: PrivateKey, cnValue: String): ByteArray {
        val nowMs = System.currentTimeMillis()
        // Сдвигаем notBefore на 1 час назад для устойчивости к расхождению системных часов
        val notBefore = Date(nowMs - 3_600_000L)
        val expiry = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            timeInMillis = nowMs
            add(Calendar.YEAR, 25)
        }.time

        val version = derExplicit(0, derInteger(BigInteger.valueOf(2))) // v3
        val serialBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val serialInt = BigInteger(1, serialBytes).takeIf { it > BigInteger.ZERO } ?: BigInteger.ONE
        val serial = derInteger(serialInt)
        val sigAlg = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)), // sha256WithRSAEncryption
            derNull(),
        )
        val name = encodeDistinguishedName(cnValue)
        val validity = derSequence(
            derX509Time(notBefore),
            derX509Time(expiry),
        )
        val spki = publicKey.encoded
        val skiExt = buildSubjectKeyIdentifierExtension(spki)
        val extensions = derExplicit(3, derSequence(skiExt))

        val tbsCert = derSequence(version, serial, sigAlg, name, validity, name, spki, extensions)

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(privateKey)
        signer.update(tbsCert)
        val sigBytes = signer.sign()

        return derSequence(
            tbsCert,
            sigAlg,
            derBitString(sigBytes),
        )
    }

    private fun encodeDistinguishedName(subject: String): ByteArray {
        val trimmed = subject.trim()
        if (trimmed.contains('=')) {
            try {
                return X500Principal(trimmed).encoded
            } catch (_: IllegalArgumentException) {
                // Фоллбэк на одиночный CN, если строка не является валидным RFC 2253 DN
            }
        }
        return derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)), // CN
                    derUtf8String(trimmed),
                ),
            ),
        )
    }

    private fun buildSubjectKeyIdentifierExtension(spki: ByteArray): ByteArray {
        val spkBytes = extractSubjectPublicKeyBytes(spki) ?: spki
        val digest = MessageDigest.getInstance("SHA-1").digest(spkBytes)
        return derSequence(
            derOid(intArrayOf(2, 5, 29, 14)), // id-ce-subjectKeyIdentifier
            derOctetString(derOctetString(digest)),
        )
    }

    private fun extractSubjectPublicKeyBytes(spki: ByteArray): ByteArray? {
        if (spki.isEmpty() || (spki[0].toInt() and 0xFF) != 0x30) return null
        val (outerPos, outerEnd) = readDerBounds(spki, 0) ?: return null
        if (outerPos >= outerEnd || (spki[outerPos].toInt() and 0xFF) != 0x30) return null
        val (_, algEnd) = readDerBounds(spki, outerPos) ?: return null
        if (algEnd >= outerEnd || (spki[algEnd].toInt() and 0xFF) != 0x03) return null
        val (bitPos, bitEnd) = readDerBounds(spki, algEnd) ?: return null
        if (bitPos >= bitEnd) return null
        // Первый байт BIT STRING — число неиспользуемых бит (0x00)
        return spki.copyOfRange(bitPos + 1, bitEnd)
    }

    private fun readDerBounds(data: ByteArray, offset: Int): Pair<Int, Int>? {
        var pos = offset + 1
        if (pos >= data.size) return null
        val firstLen = data[pos++].toInt() and 0xFF
        val len = if ((firstLen and 0x80) == 0) {
            firstLen
        } else {
            val numBytes = firstLen and 0x7F
            if (numBytes == 0 || numBytes > 4 || pos + numBytes > data.size) return null
            var acc = 0
            for (i in 0 until numBytes) {
                acc = (acc shl 8) or (data[pos++].toInt() and 0xFF)
            }
            acc
        }
        val end = pos + len
        if (end > data.size || end < pos) return null
        return pos to end
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> { out.write(0x81); out.write(len) }
            len <= 0xFFFF -> { out.write(0x82); out.write(len ushr 8); out.write(len and 0xFF) }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        parts.forEach { body.write(it) }
        return derTag(0x30, body.toByteArray())
    }

    private fun derSet(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        parts.forEach { body.write(it) }
        return derTag(0x31, body.toByteArray())
    }

    private fun derExplicit(tagNum: Int, content: ByteArray): ByteArray =
        derTag(0xA0 or tagNum, content)

    private fun derInteger(value: BigInteger): ByteArray =
        derTag(0x02, value.toByteArray())

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(text: String): ByteArray =
        derTag(0x0C, text.toByteArray(Charsets.UTF_8))

    private fun derOctetString(bytes: ByteArray): ByteArray =
        derTag(0x04, bytes)

    private fun derBitString(bytes: ByteArray): ByteArray =
        derTag(0x03, byteArrayOf(0x00) + bytes)

    /**
     * По RFC 5280 (раздел 4.1.2.5) годы 1950..2049 кодируются как UTCTime (0x17),
     * а годы < 1950 или >= 2050 — обязательно как GeneralizedTime (0x18).
     */
    private fun derX509Time(date: Date): ByteArray {
        val utcTz = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(utcTz, Locale.US).apply { time = date }
        val year = cal.get(Calendar.YEAR)
        return if (year in 1950..2049) {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = utcTz }
            derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
        } else {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = utcTz }
            derTag(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = ArrayList<Int>()
            stack.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                stack.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (j in stack.indices.reversed()) {
                out.write(stack[j])
            }
        }
        return derTag(0x06, out.toByteArray())
    }
}
