package net.bible.sharedcore.http

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AndBible/and-bible#4379: which errors of the iOS engine are not worth another attempt. */
class SecureConnectionTest {
    private fun refused(code: Long, streamCode: Int? = null, streamDomain: Int = 3): Boolean {
        val info: Map<Any?, *> = if (streamCode == null) emptyMap<Any?, Any>() else mapOf<Any?, Any>("_kCFStreamErrorCodeKey" to streamCode, "_kCFStreamErrorDomainKey" to streamDomain)
        val error = DarwinHttpRequestException(NSError.errorWithDomain(NSURLErrorDomain, code, info))
        return RuntimeException("wrapped", error).isSecureConnectionRefused()
    }

    @Test fun anInvalidCertificateIsRefused() = assertTrue(refused(NSURLErrorServerCertificateUntrusted))

    @Test fun aFailedHandshakeIsRefusedUnlessTheConnectionWasClosed() {
        assertTrue(refused(NSURLErrorSecureConnectionFailed, streamCode = -9836))
        assertFalse(refused(NSURLErrorSecureConnectionFailed, streamCode = -9816))
    }

    @Test fun aFailedHandshakeWithoutAnErrorOfTheSecureLayerIsALostConnection() {
        assertFalse(refused(NSURLErrorSecureConnectionFailed))
        assertFalse(refused(NSURLErrorSecureConnectionFailed, streamCode = 54, streamDomain = 1)) // ECONNRESET
    }

    @Test fun aLostConnectionIsNotRefused() {
        assertFalse(refused(NSURLErrorNetworkConnectionLost))
        assertFalse(refused(NSURLErrorNotConnectedToInternet))
    }
}
