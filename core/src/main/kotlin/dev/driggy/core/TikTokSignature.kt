/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import com.android.apksig.ApkVerifier
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate

/**
 * Единственное место хранения эталонного SHA-256 сертификата подписи
 * официального приложения TikTok (com.zhiliaoapp.musically).
 */
object TikTokSignature {

    const val OFFICIAL_TIKTOK_PACKAGE = "com.zhiliaoapp.musically"

    /**
     * SHA-256 отпечаток официального сертификата подписи TikTok (CN=musical.ly, O=musical.ly Inc.).
     * Если константа пуста или некорректна, приложение отказывается патчить любой APK.
     */
    const val OFFICIAL_TIKTOK_CERT_SHA256 =
        "9041803e91bcb814b4b4399fb5c85a91640b755e5e8ba76813814bf4cf2ab5ba"

    data class VerificationResult(
        val valid: Boolean,
        val actualCertSha256: List<String>,
        val signerDn: String?,
        val message: String,
    )

    fun isReferenceConfigured(referenceSha256: String = OFFICIAL_TIKTOK_CERT_SHA256): Boolean {
        val clean = referenceSha256.trim().lowercase()
        return clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' }
    }

    fun verifyApk(
        apkFile: File,
        referenceSha256: String = OFFICIAL_TIKTOK_CERT_SHA256,
    ): VerificationResult {
        if (!isReferenceConfigured(referenceSha256)) {
            return VerificationResult(
                valid = false,
                actualCertSha256 = emptyList(),
                signerDn = null,
                message = "Эталон подписи OFFICIAL_TIKTOK_CERT_SHA256 не задан. Патчинг невозможен.",
            )
        }
        if (!apkFile.isFile) {
            return VerificationResult(
                valid = false,
                actualCertSha256 = emptyList(),
                signerDn = null,
                message = "Файл APK не найден: ${apkFile.name}",
            )
        }

        return try {
            val result = ApkVerifier.Builder(apkFile).build().verify()
            val certs = result.signerCertificates
            val hashes = certs.map { sha256Hex(it) }
            val dn = certs.firstOrNull()?.subjectX500Principal?.name
            val expected = referenceSha256.trim().lowercase()

            if (!result.isVerified) {
                val errors = result.errors.joinToString("; ") { it.toString() }
                return VerificationResult(
                    valid = false,
                    actualCertSha256 = hashes,
                    signerDn = dn,
                    message = "Криптографическая подпись APK повреждена или недействительна: $errors",
                )
            }
            if (hashes.none { it == expected }) {
                val found = hashes.firstOrNull() ?: "отсутствует"
                return VerificationResult(
                    valid = false,
                    actualCertSha256 = hashes,
                    signerDn = dn,
                    message = "Подпись APK не совпадает с официальным сертификатом TikTok.\n" +
                        "Ожидался: $expected\nНайден:   $found",
                )
            }

            VerificationResult(
                valid = true,
                actualCertSha256 = hashes,
                signerDn = dn,
                message = "Подпись подтверждена (официальный сертификат TikTok).",
            )
        } catch (err: Exception) {
            VerificationResult(
                valid = false,
                actualCertSha256 = emptyList(),
                signerDn = null,
                message = "Ошибка проверки подписи APK: ${err.message ?: err.javaClass.simpleName}",
            )
        }
    }

    private fun sha256Hex(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
