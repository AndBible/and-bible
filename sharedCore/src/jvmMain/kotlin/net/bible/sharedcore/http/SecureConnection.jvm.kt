package net.bible.sharedcore.http

import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

// The same code as in androidMain: the two targets share no source set.
internal actual fun Throwable.isSecureConnectionRefused(): Boolean {
    val causes = generateSequence(this) { it.cause }.take(16).toList()
    if (causes.any {
        it is CertificateException || it is CertPathValidatorException || it is CertPathBuilderException || it is SSLPeerUnverifiedException
    }) return true
    // A handshake exception alone can also be a connection that was closed. A refusal has a protocol error as its cause
    // (Android) or names the alert of the server (JDK).
    val handshake = causes.firstOrNull { it is SSLHandshakeException } ?: return false
    return causes.any { it is SSLProtocolException } || handshake.message.orEmpty().startsWith("Received fatal alert")
}
