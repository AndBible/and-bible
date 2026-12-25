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
    // Also reported when the connection was lost during the handshake; only an error of Secure Transport tells a refusal.
    NSURLErrorSecureConnectionFailed -> {
        val secureTransportError = (userInfo["_kCFStreamErrorCodeKey"] as? Number)?.toInt()
            ?.takeIf { (userInfo["_kCFStreamErrorDomainKey"] as? Number)?.toInt() == STREAM_ERROR_DOMAIN_SSL }
        secureTransportError != null && secureTransportError !in HANDSHAKE_CLOSED
    }
    else -> false
}

/** kCFStreamErrorDomainSSL. */
private const val STREAM_ERROR_DOMAIN_SSL = 3

/** errSSLClosedGraceful, errSSLClosedAbort and errSSLClosedNoNotify. */
private val HANDSHAKE_CLOSED = setOf(-9805, -9806, -9816)
