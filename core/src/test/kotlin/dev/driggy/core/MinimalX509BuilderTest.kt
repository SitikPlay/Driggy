package dev.driggy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.TimeZone

class MinimalX509BuilderTest {

    @Test
    fun `generated self-signed certificate is currently valid with clean DN and future expiry`() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()

        val der = MinimalX509Builder.buildSelfSigned(kp.public, kp.private, "CN=Driggy, O=Personal")
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(der.inputStream()) as X509Certificate

        cert.checkValidity()
        cert.verify(kp.public)

        assertTrue("Expected notAfter after notBefore", cert.notAfter.after(cert.notBefore))
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = cert.notAfter }
        assertTrue(
            "Expected expiry year >= 2045 (no 1951 UTCTime wrap), got ${cal.get(Calendar.YEAR)}",
            cal.get(Calendar.YEAR) >= 2045,
        )
        assertEquals("CN=Driggy,O=Personal", cert.subjectX500Principal.getName("RFC2253"))
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertNotNull("Expected SubjectKeyIdentifier extension", cert.getExtensionValue("2.5.29.14"))
    }
}
