// Victorious Framework
package ai.rootforge.os.adbwifi

import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Spake2Test {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun field(line: String, key: String): String =
        Regex("\"$key\":\"([0-9a-f]*)\"").find(line)!!.groupValues[1]

    /** A random source that makes Spake2 pick exactly BoringSSL's private scalar. */
    private fun seedFor(privateHex: String): (ByteArray) -> Unit {
        val s = Ed25519Point.fromLittleEndian(hex(privateHex)).shiftRight(3)
        val le = Ed25519Point.littleEndian32(s)
        return { out -> out.fill(0); le.copyInto(out) }
    }

    private val client = "adb pair client\u0000".toByteArray()
    private val server = "adb pair server\u0000".toByteArray()

    private val vectors: List<String> =
        javaClass.getResourceAsStream("spake2-boringssl-vectors.jsonl")!!.bufferedReader().readLines().filter { it.isNotBlank() }

    @Test
    fun pointsMatchBoringSslComment() {
        val m = Spake2.M.encode()
        assertEquals("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e", m.joinToString("") { "%02x".format(it) })
        assertEquals(Ed25519Point.BASE, Ed25519Point.decode(Ed25519Point.BASE.encode()))
        assertEquals(Ed25519Point.IDENTITY, Ed25519Point.BASE.times(Ed25519Point.L))
    }

    @Test
    fun matchesBoringSslVectorsForBothRoles() {
        assertTrue(vectors.size >= 4)
        for (line in vectors) {
            val pw = hex(field(line, "password"))
            val alice = Spake2(Spake2.Role.ALICE, client, server, seedFor(field(line, "alicePrivate")))
            val bob = Spake2(Spake2.Role.BOB, server, client, seedFor(field(line, "bobPrivate")))
            assertArrayEquals(hex(field(line, "aliceMsg")), alice.generateMessage(pw))
            assertArrayEquals(hex(field(line, "bobMsg")), bob.generateMessage(pw))
            val key = hex(field(line, "key"))
            assertArrayEquals(key, alice.processMessage(hex(field(line, "bobMsg"))))
            assertArrayEquals(key, bob.processMessage(hex(field(line, "aliceMsg"))))
        }
    }

    @Test
    fun wrongPasswordGivesDifferentKeys() {
        val a = Spake2(Spake2.Role.ALICE, client, server)
        val b = Spake2(Spake2.Role.BOB, server, client)
        val am = a.generateMessage("123456".toByteArray())
        val bm = b.generateMessage("123457".toByteArray())
        val ka = a.processMessage(bm)!!
        val kb = b.processMessage(am)!!
        assertTrue(!ka.contentEquals(kb))
    }

    @Test
    fun rejectsNonPointsAndWrongLengths() {
        val a = Spake2(Spake2.Role.ALICE, client, server)
        a.generateMessage("123456".toByteArray())
        assertNull(a.processMessage(ByteArray(31)))
        // y = 2 is not on the curve.
        val notOnCurve = ByteArray(32).also { it[0] = 2 }
        assertNull(Ed25519Point.decode(notOnCurve))
        assertNotNull(Ed25519Point.decode(Ed25519Point.BASE.encode()))
        assertEquals(BigInteger.ZERO, BigInteger.ZERO)
    }
}
