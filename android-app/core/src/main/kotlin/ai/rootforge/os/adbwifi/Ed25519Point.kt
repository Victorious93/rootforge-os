// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.math.BigInteger

/**
 * Edwards25519 group arithmetic in extended coordinates, written for the one SPAKE2
 * handshake that ADB Wireless debugging pairing needs. Not constant time: it runs once
 * per pairing on the user's own device, with a one-time code that is useless afterwards.
 */
internal class Ed25519Point private constructor(
    private val x: BigInteger,
    private val y: BigInteger,
    private val z: BigInteger,
    private val t: BigInteger,
) {
    operator fun plus(o: Ed25519Point): Ed25519Point {
        // add-2008-hwcd-3 for a = -1
        val a = (y - x).mod(P) * (o.y - o.x).mod(P) % P
        val b = (y + x) * (o.y + o.x) % P
        val c = t * D2 % P * o.t % P
        val d = z * TWO % P * o.z % P
        val e = (b - a).mod(P)
        val f = (d - c).mod(P)
        val g = (d + c) % P
        val h = (b + a) % P
        return Ed25519Point(e * f % P, g * h % P, f * g % P, e * h % P)
    }

    operator fun unaryMinus(): Ed25519Point = Ed25519Point((P - x).mod(P), y, z, (P - t).mod(P))

    operator fun minus(o: Ed25519Point): Ed25519Point = this + (-o)

    /** `k`·this for any non-negative `k`, without reducing `k` modulo the group order. */
    fun times(k: BigInteger): Ed25519Point {
        require(k.signum() >= 0)
        var result = IDENTITY
        for (i in k.bitLength() - 1 downTo 0) {
            result += result
            if (k.testBit(i)) result += this
        }
        return result
    }

    /** RFC 8032 point encoding: `y` little-endian, top bit = low bit of `x`. */
    fun encode(): ByteArray {
        val zi = z.modInverse(P)
        val ax = x * zi % P
        val ay = y * zi % P
        val out = littleEndian32(ay)
        if (ax.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    override fun equals(other: Any?): Boolean =
        other is Ed25519Point && (x * other.z - other.x * z).mod(P).signum() == 0 &&
            (y * other.z - other.y * z).mod(P).signum() == 0

    override fun hashCode(): Int = encode().contentHashCode()

    companion object {
        val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        /** Order of the prime-order subgroup. */
        val L: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        private val TWO = BigInteger.TWO
        private val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val D2 = D * TWO % P
        private val SQRT_M1: BigInteger = TWO.modPow((P - BigInteger.ONE) / BigInteger.valueOf(4), P)

        private fun affine(x: BigInteger, y: BigInteger) = Ed25519Point(x, y, BigInteger.ONE, x * y % P)

        val IDENTITY = affine(BigInteger.ZERO, BigInteger.ONE)
        val BASE: Ed25519Point = affine(
            BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
        )

        /** Decodes a 32-byte point; null if it is not on the curve. */
        fun decode(bytes: ByteArray): Ed25519Point? {
            if (bytes.size != 32) return null
            val sign = (bytes[31].toInt() shr 7) and 1
            val yBytes = bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
            val y = fromLittleEndian(yBytes).mod(P)
            val y2 = y * y % P
            val u = (y2 - BigInteger.ONE).mod(P)
            val v = (D * y2 + BigInteger.ONE) % P
            // x = (u/v)^((p+3)/8), fixed by sqrt(-1) when needed.
            var x = u * v.modPow(P - TWO, P) % P
            x = x.modPow((P + BigInteger.valueOf(3)) / BigInteger.valueOf(8), P)
            val vx2 = v * x % P * x % P
            if ((vx2 - u).mod(P).signum() != 0) {
                if ((vx2 + u).mod(P).signum() != 0) return null
                x = x * SQRT_M1 % P
            }
            if ((if (x.testBit(0)) 1 else 0) != sign) x = (P - x).mod(P)
            return affine(x, y)
        }

        fun littleEndian32(n: BigInteger): ByteArray {
            require(n.signum() >= 0 && n.bitLength() <= 256)
            val be = n.toByteArray()
            val out = ByteArray(32)
            for (i in be.indices) {
                val j = be.size - 1 - i
                if (i < 32) out[i] = be[j]
            }
            return out
        }

        fun fromLittleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())
    }
}
