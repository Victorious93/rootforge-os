// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * The TCP side of an ADB connection to a phone's Wireless debugging port. It starts in the
 * clear and [upgradeToTls] switches it to TLS 1.3 on the same socket when the phone sends
 * STLS (see [AdbTls]). Reads time out with [SocketTimeoutException].
 */
class AdbTcpSocket private constructor(private val raw: Socket, private val host: String, private val port: Int) : Closeable {
    private var tls: SSLSocket? = null
    private var input: InputStream = raw.getInputStream()
    private var output: OutputStream = raw.getOutputStream()

    val isTls: Boolean get() = tls != null

    /** Reads at least one byte, up to [length]. Throws [SocketTimeoutException] after [timeoutMs], [IOException] at end of stream. */
    fun read(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        currentSocket().soTimeout = timeoutMs.coerceAtLeast(1)
        val n = input.read(buffer, offset, length)
        if (n < 0) throw IOException("The phone closed the connection.")
        return n
    }

    fun write(data: ByteArray, offset: Int, length: Int) {
        output.write(data, offset, length)
        output.flush()
    }

    /** TLS 1.3 client handshake over the open connection. Call once, right after sending STLS. */
    fun upgradeToTls(context: SSLContext, timeoutMs: Int = 15_000) {
        check(tls == null) { "Already using TLS" }
        val s = context.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        s.useClientMode = true
        s.enabledProtocols = arrayOf("TLSv1.3")
        s.soTimeout = timeoutMs
        s.startHandshake()
        tls = s
        input = s.inputStream
        output = s.outputStream
    }

    override fun close() {
        runCatching { tls?.close() }
        runCatching { raw.close() }
    }

    private fun currentSocket(): Socket = tls ?: raw

    companion object {
        fun connect(host: String, port: Int, timeoutMs: Int = 10_000): AdbTcpSocket {
            val raw = Socket()
            try {
                raw.tcpNoDelay = true
                raw.connect(InetSocketAddress(host, port), timeoutMs)
            } catch (e: IOException) {
                raw.close()
                throw e
            }
            return AdbTcpSocket(raw, host, port)
        }
    }
}
