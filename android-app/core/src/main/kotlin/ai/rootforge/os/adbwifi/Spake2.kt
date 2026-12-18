// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over Edwards25519, matching BoringSSL's `spake25519.cc` byte for byte, because
 * that is what adbd uses for Wireless debugging pairing. Ported from BoringSSL
 * (Apache-2.0); the M and N points and the password-scalar adjustment follow its source.
 *
 * Quirks kept on purpose:
 * - the password scalar is SHA-512(password) mod l, then l, 2l and 4l are added as needed
 *   so it is a multiple of 8 (BoringSSL's fix for an earlier missing shift); the scalar is
 *   used unreduced, so the small-order part of M and N matters;
 * - the private scalar is a 64-byte random value mod l, times 8;
 * - the key is SHA-512 over 8-byte little-endian length-prefixed fields.
 */
class Spake2(
    private val role: Role,
    myName: ByteArray,
    theirName: ByteArray,
    private val random: (ByteArray) -> Unit = { SecureRandom().nextBytes(it) },
) {
    enum class Role { ALICE, BOB }

    private val myName = myName.copyOf()
    private val theirName = theirName.copyOf()
    private var privateKey: BigInteger? = null
    private var passwordScalar: BigInteger? = null
    private var passwordHash: ByteArray? = null
    private var myMsg: ByteArray? = null
    private var done = false

    /** Returns this side's 32-byte message. Call once. */
    fun generateMessage(password: ByteArray): ByteArray {
        check(myMsg == null) { "generateMessage was already called" }
        val seed = ByteArray(64).also(random)
        val priv = Ed25519Point.fromLittleEndian(seed).mod(Ed25519Point.L).shiftLeft(3)
        val hash = MessageDigest.getInstance("SHA-512").digest(password)
        var pw = Ed25519Point.fromLittleEndian(hash).mod(Ed25519Point.L)
        var order = Ed25519Point.L
        for (bit in 0..2) {
            if (pw.testBit(bit)) pw = pw.add(order)
            order = order.shiftLeft(1)
        }
        check(pw.mod(BigInteger.valueOf(8)).signum() == 0)
        val mask = (if (role == Role.ALICE) M else N).times(pw)
        val msg = (Ed25519Point.BASE.times(priv) + mask).encode()
        privateKey = priv
        passwordScalar = pw
        passwordHash = hash
        myMsg = msg
        return msg.copyOf()
    }

    /** Returns the 64-byte shared key, or null if the peer's message is not a curve point. */
    fun processMessage(theirMsg: ByteArray): ByteArray? {
        val msg = checkNotNull(myMsg) { "generateMessage first" }
        check(!done) { "processMessage was already called" }
        if (theirMsg.size != 32) return null
        val q = Ed25519Point.decode(theirMsg) ?: return null
        val peersMask = (if (role == Role.ALICE) N else M).times(passwordScalar!!)
        val shared = (q - peersMask).times(privateKey!!).encode()
        val sha = MessageDigest.getInstance("SHA-512")
        fun field(b: ByteArray) {
            val len = ByteArray(8)
            var l = b.size.toLong()
            for (i in 0 until 8) { len[i] = (l and 0xff).toByte(); l = l ushr 8 }
            sha.update(len)
            sha.update(b)
        }
        if (role == Role.ALICE) {
            field(myName); field(theirName); field(msg); field(theirMsg)
        } else {
            field(theirName); field(myName); field(theirMsg); field(msg)
        }
        field(shared)
        field(passwordHash!!)
        done = true
        return sha.digest()
    }

    companion object {
        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        /** BoringSSL's generated points (see the comment above kSpakeMSmallPrecomp). */
        internal val M: Ed25519Point =
            Ed25519Point.decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
        internal val N: Ed25519Point =
            Ed25519Point.decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!
    }
}
