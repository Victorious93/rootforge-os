// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A minimal self-signed X.509 v3 certificate (SHA256withRSA) for the TLS client side of
 * Wireless debugging. adbd asks for a client certificate during pairing and accepts any;
 * on `adb connect` it checks that the certificate's key is one it has paired. Built with a
 * few lines of DER so :core needs no certificate library.
 */
object SelfSignedCertificate {
    fun create(keyPair: KeyPair, commonName: String = "RootForge", now: Date = Date(), validDays: Int = 3650): X509Certificate {
        val algorithm = seq(oid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)), byteArrayOf(0x05, 0x00))
        val name = seq(set(seq(oid(intArrayOf(2, 5, 4, 3)), tlv(0x0c, commonName.toByteArray(Charsets.UTF_8)))))
        val notBefore = Date(now.time - 24L * 3600 * 1000)
        val notAfter = Date(now.time + validDays * 24L * 3600 * 1000)
        val tbs = seq(
            tlv(0xa0, integer(BigInteger.TWO)),
            integer(BigInteger(63, java.security.SecureRandom()).add(BigInteger.ONE)),
            algorithm,
            name,
            seq(time(notBefore), time(notAfter)),
            name,
            keyPair.public.encoded,
        )
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }
        val der = seq(tbs, algorithm, tlv(0x03, byteArrayOf(0) + sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = value.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n ushr 8); out.write(n and 0xff) }
            else -> { out.write(0x83); out.write(n ushr 16); out.write((n ushr 8) and 0xff); out.write(n and 0xff) }
        }
        out.write(value)
        return out.toByteArray()
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun integer(n: BigInteger) = tlv(0x02, n.toByteArray())

    private fun oid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (arc in arcs.drop(2)) {
            var v = arc
            val stack = ArrayList<Int>()
            do { stack.add(v and 0x7f); v = v ushr 7 } while (v > 0)
            for (i in stack.indices.reversed()) out.write(stack[i] or (if (i > 0) 0x80 else 0))
        }
        return tlv(0x06, out.toByteArray())
    }

    /** UTCTime up to 2049, GeneralizedTime after, as RFC 5280 requires. */
    private fun time(d: Date): ByteArray {
        val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toInt()
        return if (year < 2050) {
            tlv(0x17, SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        } else {
            tlv(0x18, SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        }
    }
}
