package net.bible.sharedcore.http

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorServerCertificateHasBadDate
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateNotYetValid
import platform.Foundation.NSURLErrorServerCertificateUntrusted

private val BAD_CERTIFICATE = setOf(
    NSURLErrorServerCertificateHasBadDate, NSURLErrorServerCertificateUntrusted,
    NSURLErrorServerCertificateHasUnknownRoot, NSURLErrorServerCertificateNotYetValid,
)

internal actual fun Throwable.isSecureConnectionRefused(): Boolean =
    generateSequence(this) { it.cause }.take(16).filterIsInstance<DarwinHttpRequestException>()
        .any { it.origin.isSecureConnectionRefused() }

private fun NSError.isSecureConnectionRefused(): Boolean = domain == NSURLErrorDomain && when (code) {
    in BAD_CERTIFICATE -> true
    // Also reported when the connection was closed during the handshake; only the code of Secure Transport tells it.
    NSURLErrorSecureConnectionFailed -> (userInfo["_kCFStreamErrorCodeKey"] as? Number)?.toInt() !in HANDSHAKE_CLOSED
    else -> false
}

/** errSSLClosedGraceful, errSSLClosedAbort and errSSLClosedNoNotify. */
private val HANDSHAKE_CLOSED = setOf(-9805, -9806, -9816)
