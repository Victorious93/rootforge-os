// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The client side of adb's Wireless debugging pairing protocol
 * (`pairing_connection/pairing_connection.cpp`), run over a TLS 1.3 connection that the
 * caller has already set up. The caller supplies the 64 bytes exported from that TLS
 * session with the label "adb-label" plus its NUL ([EXPORTED_KEY_LABEL]), which adb
 * appends to the six-digit code to form the SPAKE2 password, binding the code to this
 * TLS session.
 *
 * Sequence: send SPAKE2 msg, read the phone's, derive the cipher, send our encrypted
 * PeerInfo (type 0, our ADB public key), read the phone's (type 1, its GUID).
 */
object AdbPairing {
    /** Label for the keying-material export; adb passes `sizeof("adb-label")`, NUL included. */
    const val EXPORTED_KEY_LABEL = "adb-label\u0000"
    const val EXPORTED_KEY_SIZE = 64

    const val HEADER_VERSION: Int = 1
    const val TYPE_SPAKE2_MSG: Int = 0
    const val TYPE_PEER_INFO: Int = 1
    const val MAX_PEER_INFO_SIZE = 8192
    const val MAX_PAYLOAD = MAX_PEER_INFO_SIZE * 2
    const val PEER_INFO_RSA_PUB_KEY: Int = 0
    const val PEER_INFO_DEVICE_GUID: Int = 1

    const val WRONG_CODE = "The phone did not accept the pairing code. Check the six digits and try again."

    val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray()
    val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray()

    sealed interface Result {
        /** The phone accepted the code; [peerInfoType] 1 means [peerData] is its GUID text. */
        data class Paired(val peerInfoType: Int, val peerData: String) : Result

        /** The code did not match (the phone's reply failed to decrypt), or it hung up. */
        data class Failed(val reason: String) : Result
    }

    /** The 8192-byte PeerInfo: a type byte, then the NUL-padded data. */
    fun peerInfo(type: Int, data: ByteArray): ByteArray {
        require(data.size <= MAX_PEER_INFO_SIZE - 1) { "PeerInfo data is ${data.size} bytes, more than ${MAX_PEER_INFO_SIZE - 1}" }
        val out = ByteArray(MAX_PEER_INFO_SIZE)
        out[0] = type.toByte()
        data.copyInto(out, 1)
        return out
    }

    fun writePacket(out: OutputStream, type: Int, payload: ByteArray) {
        val header = ByteArray(6)
        header[0] = HEADER_VERSION.toByte()
        header[1] = type.toByte()
        val n = payload.size
        header[2] = (n ushr 24).toByte(); header[3] = (n ushr 16).toByte()
        header[4] = (n ushr 8).toByte(); header[5] = n.toByte()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    /** Reads one packet of [expectedType]; throws on a bad version, type or size. */
    fun readPacket(input: InputStream, expectedType: Int): ByteArray {
        val din = DataInputStream(input)
        val version = din.readUnsignedByte()
        if (version != HEADER_VERSION) throw IOException("pairing header version $version, expected $HEADER_VERSION")
        val type = din.readUnsignedByte()
        if (type != expectedType) throw IOException("pairing packet type $type, expected $expectedType")
        val size = din.readInt()
        if (size <= 0 || size > MAX_PAYLOAD) throw IOException("pairing payload size $size out of range")
        val buf = ByteArray(size)
        din.readFully(buf)
        return buf
    }

    /**
     * Runs the exchange as the client over an established TLS stream.
     * [code] is the six digits shown on the phone; [publicKeyPayload] is our ADB public key
     * text (base64, a space, a label, NUL), as sent in AUTH_RSAPUBLICKEY.
     */
    fun runClient(
        code: String,
        exportedKeyMaterial: ByteArray,
        publicKeyPayload: ByteArray,
        input: InputStream,
        output: OutputStream,
        spake: Spake2 = Spake2(Spake2.Role.ALICE, CLIENT_NAME, SERVER_NAME),
    ): Result {
        require(WirelessAdb.isValidCode(code)) { "The pairing code is six digits" }
        require(exportedKeyMaterial.size == EXPORTED_KEY_SIZE) { "Need $EXPORTED_KEY_SIZE bytes of exported keying material" }
        val password = code.toByteArray(Charsets.US_ASCII) + exportedKeyMaterial
        return try {
            writePacket(output, TYPE_SPAKE2_MSG, spake.generateMessage(password))
            val theirs = readPacket(input, TYPE_SPAKE2_MSG)
            val key = spake.processMessage(theirs) ?: return Result.Failed("the phone's pairing message is not valid")
            val cipher = PairingCipher(key)
            writePacket(output, TYPE_PEER_INFO, cipher.encrypt(peerInfo(PEER_INFO_RSA_PUB_KEY, publicKeyPayload)))
            val sealed = try {
                readPacket(input, TYPE_PEER_INFO)
            } catch (e: IOException) {
                // adbd hangs up here when our PeerInfo did not decrypt, which means the codes differ.
                return Result.Failed(WRONG_CODE)
            }
            val info = cipher.decrypt(sealed) ?: return Result.Failed(WRONG_CODE)
            if (info.size != MAX_PEER_INFO_SIZE) return Result.Failed("peer info is ${info.size} bytes, expected $MAX_PEER_INFO_SIZE")
            val data = info.copyOfRange(1, info.size)
            val end = data.indexOf(0).let { if (it < 0) data.size else it }
            Result.Paired(info[0].toInt() and 0xff, String(data, 0, end, Charsets.UTF_8))
        } catch (e: IOException) {
            // adbd closes the connection when the code is wrong, before sending its PeerInfo.
            Result.Failed(e.message ?: "connection closed")
        }
    }
}
