// Victorious Framework
package ai.rootforge.os.adb

import ai.rootforge.os.adbwifi.AdbTcpSocket
import ai.rootforge.os.usb.BulkTransport
import ai.rootforge.os.usb.UsbTimeoutException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLContext

/** A link that can switch to TLS when the phone sends STLS (Wireless debugging). */
interface TlsUpgradable {
    fun startTls()
}

/**
 * ADB over TCP to a phone's Wireless debugging port, for [AdbConnection]. It starts in the
 * clear; when a paired phone answers CNXN with STLS, [AdbConnection] calls [startTls] and the
 * rest of the session is TLS 1.3 with the host's ADB key as its client certificate.
 */
class AdbTcpTransport(private val socket: AdbTcpSocket, private val tls: SSLContext) : BulkTransport, TlsUpgradable {
    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int) = socket.write(data, offset, length)

    override fun read(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int = try {
        socket.read(buffer, offset, length, timeoutMs)
    } catch (e: SocketTimeoutException) {
        throw UsbTimeoutException("Timed out reading from the phone over Wi-Fi")
    }

    override fun startTls() = socket.upgradeToTls(tls)

    override fun close() = socket.close()
}
