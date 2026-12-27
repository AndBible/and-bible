package net.bible.sharedcore.http

import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

internal actual fun Throwable.isSecureConnectionRefused(): Boolean {
    val causes = generateSequence(this) { it.cause }.take(16).toList()
    if (causes.any {
        it is CertificateException || it is CertPathValidatorException || it is CertPathBuilderException || it is SSLPeerUnverifiedException
    }) return true
    // Android gives a handshake exception for a connection that was closed too; a refusal has a protocol error as its cause.
    return causes.any { it is SSLHandshakeException } && causes.any { it is SSLProtocolException }
}
