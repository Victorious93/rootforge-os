// Victorious Framework
package ai.rootforge.os.adb

import ai.rootforge.os.adbwifi.AdbPairingTls
import android.net.ssl.SSLSockets
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * TLS keying-material export for Wireless debugging pairing. Android has a public API for it
 * from Android 12 (API 31); on older versions this phone cannot pair, though it can still
 * connect to a phone that is already paired with it.
 */
object AndroidKeyingMaterial {
    fun exporterOrNull(): AdbPairingTls.KeyingMaterialExporter? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31 else null

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31 : AdbPairingTls.KeyingMaterialExporter {
        override fun export(socket: javax.net.ssl.SSLSocket, label: String, length: Int): ByteArray {
            if (!SSLSockets.isSupportedSocket(socket)) throw java.io.IOException("This phone's TLS socket cannot export keying material.")
            return SSLSockets.exportKeyingMaterial(socket, label, null, length)
                ?: throw java.io.IOException("The TLS session gave no keying material to pair with.")
        }
    }
}
