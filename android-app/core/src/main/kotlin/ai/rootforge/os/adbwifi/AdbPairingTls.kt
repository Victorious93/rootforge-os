// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPair
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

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

    fun sslContext(keyPair: KeyPair, provider: String? = null): SSLContext {
        val cert = SelfSignedCertificate.create(keyPair)
        val password = CharArray(0)
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("adb", keyPair.private, password, arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, password) }
        val ctx = if (provider == null) SSLContext.getInstance("TLSv1.3") else SSLContext.getInstance("TLSv1.3", provider)
        ctx.init(kmf.keyManagers, arrayOf(AnyServerCertificate), null)
        return ctx
    }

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

    /** See the class comment: SPAKE2, not the certificate, authenticates the phone. */
    private object AnyServerCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
