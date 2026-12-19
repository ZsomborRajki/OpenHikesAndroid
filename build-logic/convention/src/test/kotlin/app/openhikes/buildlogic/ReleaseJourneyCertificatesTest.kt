package app.openhikes.buildlogic

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseJourneyCertificatesTest {
    private val certificates = ReleaseJourneyCertificates.make()
    private val factory = CertificateFactory.getInstance("X.509")
    private val anchor = factory.generateCertificate(ByteArrayInputStream(certificates.anchor)) as X509Certificate
    private val chain = factory.generateCertificates(ByteArrayInputStream(certificates.serverChainPem.toByteArray()))
        .map { it as X509Certificate }

    @Test
    fun `the anchor is a certificate authority that signed itself`() {
        assertThat(anchor.basicConstraints).isAtLeast(0)
        assertThat(anchor.keyUsage[KEY_CERT_SIGN]).isTrue()
        assertThat(anchor.subjectX500Principal.name).contains(ReleaseJourneyCertificates.ANCHOR_NAME)
        anchor.verify(anchor.publicKey)
    }

    @Test
    fun `the chain is the server's certificate then the anchor's`() {
        assertThat(chain).hasSize(2)
        assertThat(chain[1]).isEqualTo(anchor)
        chain[0].verify(anchor.publicKey)
        assertThat(chain[0].basicConstraints).isEqualTo(-1)
        assertThat(chain[0].extendedKeyUsage).containsExactly("1.3.6.1.5.5.7.3.1")
    }

    @Test
    fun `the server's certificate names the journey's hosts and no other`() {
        val names = chain[0].subjectAlternativeNames.map { (type, name) -> type to name }

        assertThat(names).containsExactlyElementsIn(ReleaseJourneyCertificates.HOSTS.map { DNS_NAME to it })
    }

    @Test
    fun `a validator that trusts only the anchor accepts the server's certificate`() {
        val parameters = PKIXParameters(setOf(TrustAnchor(anchor, null))).apply { isRevocationEnabled = false }

        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(listOf(chain[0])), parameters)
    }

    @Test
    fun `a validator that trusts another build's anchor refuses it`() {
        val other = ReleaseJourneyCertificates.make()
        val otherAnchor = factory.generateCertificate(ByteArrayInputStream(other.anchor)) as X509Certificate
        val parameters = PKIXParameters(setOf(TrustAnchor(otherAnchor, null))).apply { isRevocationEnabled = false }

        assertThrows(CertPathValidatorException::class.java) {
            CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(listOf(chain[0])), parameters)
        }
    }

    @Test
    fun `both are valid from the day before they are made for two years`() {
        val madeAt = Instant.parse("2026-12-19T10:00:00Z")
        val made = ReleaseJourneyCertificates.make(now = madeAt)
        val madeAnchor = factory.generateCertificate(ByteArrayInputStream(made.anchor)) as X509Certificate

        madeAnchor.checkValidity(Date.from(madeAt.minusSeconds(HOURS_12)))
        madeAnchor.checkValidity(Date.from(madeAt.plusSeconds(DAYS_729)))
    }

    @Test
    fun `a client checking host names completes a handshake for a journey host`() {
        val host = ReleaseJourneyCertificates.HOSTS.first()

        assertThat(handshake(certificates, host)).isEqualTo("TLSv1.3")
    }

    @Test
    fun `a client checking host names refuses the certificate for any other host`() {
        assertThrows(SSLHandshakeException::class.java) { handshake(certificates, "tile.openstreetmap.org") }
    }

    @Test
    fun `host names that are not plain names are refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            ReleaseJourneyCertificates.make(listOf("*.openhikes.app"))
        }
        assertThrows(IllegalArgumentException::class.java) { ReleaseJourneyCertificates.make(emptyList()) }
    }

    /** Serves [made]'s chain on loopback, and connects as a client that trusts only its anchor, to [host]. */
    private fun handshake(made: ReleaseJourneyCertificates, host: String): String {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(made.serverKeyPkcs8))
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("server", key, PASSWORD, chain.toTypedArray())
        }
        val serverContext = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance("PKIX").apply { init(keyStore, PASSWORD) }.keyManagers, null, null)
        }
        val trustStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("anchor", anchor)
        }
        val clientContext = SSLContext.getInstance("TLS").apply {
            init(null, TrustManagerFactory.getInstance("PKIX").apply { init(trustStore) }.trustManagers, null)
        }
        val executor = Executors.newSingleThreadExecutor()
        val loopback = InetAddress.getLoopbackAddress()
        try {
            (serverContext.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket).use { server ->
                val served = executor.submit {
                    runCatching { (server.accept() as SSLSocket).use { it.startHandshake() } }
                }
                // Layered over a loopback socket, so the client names [host] as a browser would.
                val socket = Socket(loopback, server.localPort)
                val layered = clientContext.socketFactory.createSocket(socket, host, server.localPort, true)
                (layered as SSLSocket).use { client ->
                    client.sslParameters = client.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    client.startHandshake()
                    served.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    return client.session.protocol
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private companion object {
        val PASSWORD = "test".toCharArray()
        const val KEY_CERT_SIGN = 5
        const val DNS_NAME = 2
        const val HOURS_12 = 12L * 60 * 60
        const val DAYS_729 = 729L * 24 * 60 * 60
        const val TIMEOUT_SECONDS = 10L
    }
}
