// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * adb's pairing cipher (`pairing_auth/aes_128_gcm.cpp`): HKDF-SHA256 over the 64-byte
 * SPAKE2 key with no salt and the info "adb pairing_auth aes-128-gcm key" gives a 16-byte
 * AES-128-GCM key. Each direction counts its own messages from 0; the 12-byte nonce is
 * that 64-bit count, little-endian, then four zero bytes. 16-byte tag, no associated data.
 */
class PairingCipher(keyMaterial: ByteArray) {
    internal val key: ByteArray = hkdfSha256(keyMaterial, INFO, 16)
    private var encSequence = 0L
    private var decSequence = 0L

    fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(encSequence)))
        return c.doFinal(plain).also { encSequence++ }
    }

    /** Null if the tag does not verify (wrong pairing code, or tampering). */
    fun decrypt(sealed: ByteArray): ByteArray? {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(decSequence)))
        return try {
            c.doFinal(sealed).also { decSequence++ }
        } catch (e: javax.crypto.AEADBadTagException) {
            null
        }
    }

    companion object {
        val INFO = "adb pairing_auth aes-128-gcm key".toByteArray()
        const val TAG_BYTES = 16

        private fun nonce(sequence: Long): ByteArray {
            val n = ByteArray(12)
            var s = sequence
            for (i in 0 until 8) { n[i] = (s and 0xff).toByte(); s = s ushr 8 }
            return n
        }

        /** RFC 5869 HKDF with SHA-256 and an empty salt. */
        fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
            val prk = mac.doFinal(ikm)
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            val out = ByteArray(length)
            var t = ByteArray(0)
            var off = 0
            var counter = 1
            while (off < length) {
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                t = mac.doFinal()
                val n = minOf(t.size, length - off)
                t.copyInto(out, off, 0, n)
                off += n
                counter++
            }
            return out
        }
    }
}
