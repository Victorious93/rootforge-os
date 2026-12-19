// Victorious Framework
package ai.rootforge.os.adbwifi

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLClassLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Provider
import java.security.Security
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

class AdbTlsTest {
    private val cnxn = 0x4e584e43

    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun header(cmd: Int, a0: Int, a1: Int, payload: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(cmd); putInt(a0); putInt(a1); putInt(payload.size)
            putInt(payload.sumOf { it.toInt() and 0xFF }); putInt(cmd xor -1)
        }.array()

    private fun readFully(s: AdbTcpSocket, n: Int): ByteArray {
        val out = ByteArray(n); var got = 0
        while (got < n) got += s.read(out, got, n - got, 10_000)
        return out
    }

    /** The host side of the connect handshake, as AdbConnection runs it: CNXN, then STLS, then CNXN over TLS. */
    private fun hostHandshake(port: Int, ctx: SSLContext): String {
        AdbTcpSocket.connect("127.0.0.1", port).use { s ->
            val banner = "host::features=shell_v2\u0000".toByteArray()
            s.write(header(cnxn, 0x01000001, 256 * 1024, banner) + banner, 0, 24 + banner.size)
            val h = ByteBuffer.wrap(readFully(s, 24)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("phone answers STLS", AdbTls.A_STLS, h.getInt(0))
            assertEquals(AdbTls.A_STLS_VERSION, h.getInt(4))
            val stls = header(AdbTls.A_STLS, AdbTls.A_STLS_VERSION, 0)
            s.write(stls, 0, stls.size)
            s.upgradeToTls(ctx)
            assertTrue(s.isTls)
            val c = ByteBuffer.wrap(readFully(s, 24)).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(cnxn, c.getInt(0))
            return String(readFully(s, c.getInt(12)), Charsets.US_ASCII).trimEnd('\u0000')
        }
    }

    private fun spkiSha256(pub: java.security.PublicKey) = MessageDigest.getInstance("SHA-256").digest(pub.encoded)

    /** A JDK TLS 1.3 server that, like adbd, requires a client certificate and names an issuer the host's certificate does not have. */
    private fun startJdkPhone(seen: AtomicReference<X509Certificate?>, failure: AtomicReference<Throwable?>): ServerSocket {
        val serverKeys = rsa()
        val serverCert = SelfSignedCertificate.create(serverKeys, commonName = "adbd")
        val unrelatedIssuer = SelfSignedCertificate.create(rsa(), commonName = "AdbKey-0 0000")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null); setKeyEntry("s", serverKeys.private, CharArray(0), arrayOf(serverCert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) { seen.set(chain[0]) }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(unrelatedIssuer)
        }
        val ctx = SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, arrayOf(tm), null) }
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            try {
                server.accept().use { raw ->
                    val inp = DataInputStream(raw.getInputStream())
                    val h = ByteArray(24).also { inp.readFully(it) }
                    inp.readFully(ByteArray(ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(12)))
                    raw.getOutputStream().write(header(AdbTls.A_STLS, AdbTls.A_STLS_VERSION, 0))
                    inp.readFully(ByteArray(24))
                    val tls = ctx.socketFactory.createSocket(raw, null, raw.port, false) as SSLSocket
                    tls.useClientMode = false
                    tls.needClientAuth = true
                    tls.startHandshake()
                    val banner = "device::ro.product.name=jdk;\u0000".toByteArray()
                    tls.outputStream.write(header(cnxn, 0x01000001, 1024 * 1024, banner) + banner)
                    tls.outputStream.flush()
                    tls.inputStream.read()
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        return server
    }

    @Test
    fun hostOffersItsAdbKeyEvenWhenThePhoneListsOtherIssuers() {
        val keys = rsa()
        val seen = AtomicReference<X509Certificate?>(null)
        val failure = AtomicReference<Throwable?>(null)
        startJdkPhone(seen, failure).use { server ->
            assertEquals("device::ro.product.name=jdk;", hostHandshake(server.localPort, AdbTls.sslContext(keys)))
        }
        assertNotNull("phone saw a client certificate", seen.get())
        assertArrayEquals("client certificate carries the ADB key", spkiSha256(keys.public), spkiSha256(seen.get()!!.publicKey))
    }

    /** Control: the stock key manager sends no certificate to such a server, which is why [AdbTls] has its own. */
    @Test
    fun stockKeyManagerWouldOfferNoCertificate() {
        val keys = rsa()
        val cert = SelfSignedCertificate.create(keys)
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setKeyEntry("adb", keys.private, CharArray(0), arrayOf(cert)) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val stock = SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, arrayOf(trustAll), null) }
        val seen = AtomicReference<X509Certificate?>(null)
        val failure = AtomicReference<Throwable?>(null)
        startJdkPhone(seen, failure).use { server ->
            try {
                hostHandshake(server.localPort, stock)
                fail("the phone should have refused a connection with no client certificate")
            } catch (_: java.io.IOException) {
                // expected: the handshake or the first read fails
            } catch (_: AssertionError) {
                // also acceptable: the read returned something other than CNXN
            }
        }
        Thread.sleep(200)
        assertEquals(null, seen.get())
    }

    /**
     * Interop with android-app/tools/adb-pairing-harness/connect_server.cc (BoringSSL, as adbd).
     * Runs only when RF_CONNECT_SERVER_PORT is set. With RF_CONSCRYPT_JAR it uses Conscrypt,
     * the TLS stack on Android; otherwise the JDK's.
     */
    @Test
    fun connectsWithLocalBoringSslServer() {
        val port = System.getenv("RF_CONNECT_SERVER_PORT")?.toIntOrNull()
        assumeTrue(port != null)
        var providerName: String? = null
        System.getenv("RF_CONSCRYPT_JAR")?.let { jar ->
            val loader = URLClassLoader(arrayOf(java.io.File(jar).toURI().toURL()), javaClass.classLoader)
            val provider = loader.loadClass("org.conscrypt.Conscrypt").getMethod("newProvider").invoke(null) as Provider
            if (Security.getProvider(provider.name) == null) Security.addProvider(provider)
            providerName = provider.name
        }
        val keys = rsa()
        val banner = hostHandshake(port!!, AdbTls.sslContext(keys, providerName))
        println("interop provider=${providerName ?: "JDK"} banner=$banner")
        println("expected client-spki-sha256=" + spkiSha256(keys.public).joinToString("") { "%02x".format(it) })
        assertTrue(banner.startsWith("device::ro.product.name=harness;"))
    }
}
