// Victorious Framework
package ai.rootforge.os.adbwifi

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URLClassLoader
import java.security.KeyPairGenerator
import java.security.Provider
import java.security.Security
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AdbPairingTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun field(line: String, key: String) = Regex("\"$key\":\"([0-9a-f]*)\"").find(line)!!.groupValues[1]

    @Test
    fun cipherMatchesBoringSslAead() {
        val lines = javaClass.getResourceAsStream("pairing-cipher-boringssl-vectors.jsonl")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        assertTrue(lines.size >= 3)
        for (line in lines) {
            val c = PairingCipher(hex(field(line, "keyMaterial")))
            assertArrayEquals(hex(field(line, "aesKey")), c.key)
            assertArrayEquals(hex(field(line, "sealed0")), c.encrypt(hex(field(line, "plain0"))))
            assertArrayEquals(hex(field(line, "sealed1")), c.encrypt(hex(field(line, "plain1"))))
            val d = PairingCipher(hex(field(line, "keyMaterial")))
            assertArrayEquals(hex(field(line, "plain0")), d.decrypt(hex(field(line, "sealed0"))))
            assertArrayEquals(hex(field(line, "plain1")), d.decrypt(hex(field(line, "sealed1"))))
            assertNull("out-of-order sequence must not decrypt", PairingCipher(hex(field(line, "keyMaterial"))).decrypt(hex(field(line, "sealed1"))))
        }
    }

    @Test
    fun packetFramingIsBigEndianWithVersionAndType() {
        val out = ByteArrayOutputStream()
        AdbPairing.writePacket(out, AdbPairing.TYPE_PEER_INFO, ByteArray(0x0102))
        val bytes = out.toByteArray()
        assertArrayEquals(byteArrayOf(1, 1, 0, 0, 1, 2), bytes.copyOf(6))
        assertEquals(0x0102, AdbPairing.readPacket(ByteArrayInputStream(bytes), AdbPairing.TYPE_PEER_INFO).size)
    }

    /** Plays the phone's side in Kotlin, over pipes, with an agreed exported key. */
    private fun runAgainstKotlinServer(clientCode: String, serverCode: String): AdbPairing.Result {
        val ekm = ByteArray(64) { it.toByte() }
        val c2s = PipedOutputStream(); val sIn = PipedInputStream(c2s, 1 shl 16)
        val s2c = PipedOutputStream(); val cIn = PipedInputStream(s2c, 1 shl 16)
        val server = thread {
            try {
                val bob = Spake2(Spake2.Role.BOB, AdbPairing.SERVER_NAME, AdbPairing.CLIENT_NAME)
                val theirs = AdbPairing.readPacket(sIn, AdbPairing.TYPE_SPAKE2_MSG)
                AdbPairing.writePacket(s2c, AdbPairing.TYPE_SPAKE2_MSG, bob.generateMessage(serverCode.toByteArray() + ekm))
                val cipher = PairingCipher(bob.processMessage(theirs)!!)
                val info = cipher.decrypt(AdbPairing.readPacket(sIn, AdbPairing.TYPE_PEER_INFO))
                if (info == null) { s2c.close(); return@thread }
                AdbPairing.writePacket(s2c, AdbPairing.TYPE_PEER_INFO,
                    cipher.encrypt(AdbPairing.peerInfo(AdbPairing.PEER_INFO_DEVICE_GUID, "guid-1".toByteArray())))
            } catch (_: Exception) { s2c.close() }
        }
        val result = AdbPairing.runClient(clientCode, ekm, "QUFB test@rootforge\u0000".toByteArray(), cIn, c2s)
        server.join(5000)
        return result
    }

    @Test
    fun clientPairsWithMatchingCode() {
        assertEquals(AdbPairing.Result.Paired(1, "guid-1"), runAgainstKotlinServer("123456", "123456"))
    }

    @Test
    fun clientReportsWrongCode() {
        assertEquals(AdbPairing.Result.Failed(AdbPairing.WRONG_CODE), runAgainstKotlinServer("123456", "654321"))
    }

    /**
     * Full TLS 1.3 pairing against a local stand-in for adbd built on BoringSSL the way
     * AOSP adb uses it. Runs only when RF_PAIR_SERVER_PORT, RF_PAIR_CODE and
     * RF_CONSCRYPT_JAR are set (Conscrypt supplies TLS keying-material export on a JVM).
     */
    @Test
    fun pairsOverTlsWithLocalBoringSslServer() {
        val port = System.getenv("RF_PAIR_SERVER_PORT")?.toIntOrNull()
        val code = System.getenv("RF_PAIR_CODE")
        val jar = System.getenv("RF_CONSCRYPT_JAR")
        assumeTrue(port != null && code != null && jar != null)
        val loader = URLClassLoader(arrayOf(java.io.File(jar!!).toURI().toURL()), javaClass.classLoader)
        val conscrypt = loader.loadClass("org.conscrypt.Conscrypt")
        val provider = conscrypt.getMethod("newProvider").invoke(null) as Provider
        if (Security.getProvider(provider.name) == null) Security.addProvider(provider)
        val export = conscrypt.getMethod("exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType)
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val result = AdbPairingTls.pair(
            "127.0.0.1", port!!, code!!, keyPair, "QUFB interop@rootforge\u0000".toByteArray(),
            exporter = { s, label, len -> export.invoke(null, s, label, null, len) as ByteArray },
            sslContext = AdbPairingTls.sslContext(keyPair, provider.name),
        )
        println("interop result: $result")
        val expect = System.getenv("RF_PAIR_EXPECT") ?: "paired"
        if (expect == "paired") assertEquals(AdbPairing.Result.Paired(1, "rootforge-test-guid"), result)
        else assertEquals(AdbPairing.Result.Failed(AdbPairing.WRONG_CODE), result)
    }
}
