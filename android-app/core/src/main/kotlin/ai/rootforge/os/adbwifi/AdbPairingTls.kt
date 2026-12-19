// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPair
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Opens the TLS 1.3 connection adbd's pairing service expects and runs [AdbPairing] over it.
 *
 * adbd accepts any client certificate here and RootForge accepts any server certificate:
 * the connection is authenticated by SPAKE2 over the six-digit code plus keying material
 * exported from this TLS session, so a man in the middle without the code learns nothing
 * and the exchange fails. That is adb's own design.
 *
 * [exportKeyingMaterial] is platform code: `android.net.ssl.SSLSockets.exportKeyingMaterial`
 * on Android 12+ (API 31), or Conscrypt on a JVM. It must return
 * [AdbPairing.EXPORTED_KEY_SIZE] bytes for [AdbPairing.EXPORTED_KEY_LABEL] with no context.
 */
object AdbPairingTls {
    fun interface KeyingMaterialExporter {
        fun export(socket: SSLSocket, label: String, length: Int): ByteArray
    }

    /** The same TLS setup as connecting (see [AdbTls]); the pairing server asks for any client certificate. */
    fun sslContext(keyPair: KeyPair, provider: String? = null): SSLContext = AdbTls.sslContext(keyPair, provider)

    fun pair(
        host: String,
        port: Int,
        code: String,
        keyPair: KeyPair,
        publicKeyPayload: ByteArray,
        exporter: KeyingMaterialExporter,
        sslContext: SSLContext = sslContext(keyPair),
        timeoutMs: Int = 15_000,
    ): AdbPairing.Result {
        val raw = Socket()
        return try {
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.soTimeout = timeoutMs
            val tls = sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            tls.use { s ->
                s.useClientMode = true
                s.enabledProtocols = arrayOf("TLSv1.3")
                s.startHandshake()
                val ekm = exporter.export(s, AdbPairing.EXPORTED_KEY_LABEL, AdbPairing.EXPORTED_KEY_SIZE)
                AdbPairing.runClient(code, ekm, publicKeyPayload, s.inputStream, s.outputStream)
            }
        } catch (e: java.io.IOException) {
            raw.close()
            AdbPairing.Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
}
