// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.adbwifi

import java.net.Socket
import java.security.KeyPair
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * TLS for Android 11+ Wireless debugging, as AOSP adb does it.
 *
 * Connecting: the host sends CNXN in the clear, a paired phone answers STLS, the host sends
 * STLS back and starts TLS 1.3 as the client. The phone accepts the connection only if the
 * client certificate's key is one it paired with (its adb_keys), so the certificate carries
 * the same RSA key the host uses for USB debugging. After the handshake the phone sends CNXN
 * and there is no AUTH exchange.
 *
 * adbd's TLS server lists every paired key as an acceptable "issuer" in its certificate
 * request. The JDK and Conscrypt key managers would then refuse to offer a self-signed
 * certificate whose issuer is not on that list, so [sslContext] always offers the host's
 * one certificate, which is what adb's own `adb_tls_set_certificate` amounts to when the
 * host has one key.
 *
 * The phone's certificate is not checked, as in adb: the phone checks the host's key, and
 * pairing (SPAKE2 over the six-digit code) is what introduced the two.
 */
object AdbTls {
    const val A_STLS = 0x534C5453
    const val A_STLS_VERSION = 0x01000000

    fun sslContext(keyPair: KeyPair, provider: String? = null): SSLContext {
        val cert = SelfSignedCertificate.create(keyPair)
        val ctx = if (provider == null) SSLContext.getInstance("TLSv1.3") else SSLContext.getInstance("TLSv1.3", provider)
        ctx.init(arrayOf<KeyManager>(OneCertificate(keyPair.private, cert)), arrayOf(AnyServerCertificate), null)
        return ctx
    }

    /** Offers [cert] for every client handshake, whatever issuers the server lists. */
    private class OneCertificate(private val key: PrivateKey, private val cert: X509Certificate) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == ALIAS) arrayOf(cert) else null
        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) key else null
    }

    /** See the class comment: the phone checks the host, not the other way round. */
    private object AnyServerCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private const val ALIAS = "adb"
}
