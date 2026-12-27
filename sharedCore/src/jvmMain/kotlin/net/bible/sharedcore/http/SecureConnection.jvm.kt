package net.bible.sharedcore.http

import java.io.IOException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal actual fun Throwable.isSecureConnectionRefused(): Boolean {
    val causes = generateSequence(this) { it.cause }.take(16).toList()
    if (causes.any {
        it is CertificateException || it is CertPathValidatorException || it is CertPathBuilderException || it is SSLPeerUnverifiedException
    }) return true
    // The JDK gives a refusal no cause and only a text, which differs between versions. A connection that was lost during
    // the handshake has the end of the stream or the socket's error as its cause.
    val handshake = causes.indexOfFirst { it is SSLHandshakeException }
    return handshake >= 0 && causes.drop(handshake + 1).none { it is IOException && it !is SSLException }
}
