package net.bible.service.download.http

import io.ktor.client.HttpClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import net.bible.android.platform.AndroidHttpClients
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.http.DownloadPermanentException
import net.bible.sharedcore.http.DownloadTransportException
import net.bible.sharedcore.http.KtorDownloadHttp
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException

class KtorDownloadHttpContractTest : DownloadHttpContract() {
    private val clients = CopyOnWriteArrayList<HttpClient>()
    private val bases = CopyOnWriteArrayList<OkHttpClient>()
    override val legacy = false

    override fun http(server: TestHttpsServer, timeoutMs: Int): DownloadHttp {
        val base = OkHttpClient.Builder()
            .sslSocketFactory(server.sslContext.socketFactory, server.trustManager)
            .hostnameVerifier { host, _ -> host == "127.0.0.1" }
            .build().also { bases += it }
        val client = AndroidHttpClients(base).downloadClient.also { clients += it }
        return KtorDownloadHttp(client) { timeoutMs }
    }

    /** #4379: a real handshake with a certificate that the device does not trust. */
    @Test fun anUntrustedCertificateIsAPermanentFailure() = TestHttpsServer().use { server ->
        server.route("/ok") { it.reply(200, ByteArray(0)) }
        val base = OkHttpClient().also { bases += it }
        val client = AndroidHttpClients(base).downloadClient.also { clients += it }
        val error = runCatching { runBlocking { KtorDownloadHttp(client) { 5_000 }.headers("${server.base}/ok") } }.exceptionOrNull()
        assertTrue("$error", error is DownloadPermanentException)
    }

    /** Android's TLS library: only a protocol error as the cause tells a refusal from a connection that was closed. */
    @Test fun aHandshakeExceptionIsPermanentOnlyWithAProtocolError() {
        fun failure(cause: Throwable?) = SSLHandshakeException("handshake").apply { cause?.let(::initCause) }
        fun errorOf(failure: Exception): Throwable? {
            val base = OkHttpClient.Builder().addInterceptor { throw failure }.build().also { bases += it }
            val client = AndroidHttpClients(base).downloadClient.also { clients += it }
            return runCatching { runBlocking { KtorDownloadHttp(client) { 5_000 }.headers("https://example.org/") } }.exceptionOrNull()
        }
        assertTrue(errorOf(failure(SSLProtocolException("SSL handshake aborted"))) is DownloadPermanentException)
        for (cause in listOf(null, java.io.EOFException())) {
            val error = errorOf(failure(cause))
            assertTrue("$cause: $error", error is DownloadTransportException && error !is DownloadPermanentException)
        }
    }

    // A default OkHttp or app-specific agent would disclose the wrong identity on the wire.
    @Test fun userAgentIsExactlyTheSystemAgent() = TestHttpsServer().use { server ->
        val old = System.getProperty("http.agent")
        System.setProperty("http.agent", "Dalvik/2.1.0 (Linux; U; Android 14; D3 test)")
        try {
            server.route("/ua") { it.reply(200, ByteArray(0)) }
            runBlocking { http(server).headers("${server.base}/ua") }
            val ua = server.requests.single().headers["user-agent"]!!.single()
            assertEquals("Dalvik/2.1.0 (Linux; U; Android 14; D3 test)", ua)
            assertFalse(ua.contains("AndBible", ignoreCase = true) || ua.contains("okhttp", ignoreCase = true))
        } finally {
            if (old == null) System.clearProperty("http.agent") else System.setProperty("http.agent", old)
        }
    }

    // Both engines have made real calls before closing either side of the shared base.
    @Test fun closingDownloadClientKeepsLlmClientWorking() = TestHttpsServer().use { server ->
        server.route("/ok") { it.reply(200, "ok".toByteArray()) }
        val base = OkHttpClient.Builder()
            .sslSocketFactory(server.sslContext.socketFactory, server.trustManager)
            .hostnameVerifier { host, _ -> host == "127.0.0.1" }
            .build().also { bases += it }
        val factory = AndroidHttpClients(base)
        val download = factory.downloadClient.also { clients += it }
        val profile = net.bible.sharedcore.llm.http.LlmTimeouts(1_000, 5_000, null)
        factory.clientFor(profile).also { clients += it }
        val transport = net.bible.sharedcore.llm.http.KtorLlmHttpTransport(factory::clientFor)
        runBlocking {
            assertEquals(200, KtorDownloadHttp(download) { 5_000 }.headers("${server.base}/ok").status)
            assertEquals(200, transport.get("${server.base}/ok", emptyMap(), profile).code)
            download.close()
            kotlinx.coroutines.withTimeout(5_000) {
                download.engine.coroutineContext[Job]!!.join()
            }
            assertFalse(base.dispatcher.executorService.isShutdown)
            assertEquals(200, transport.get("${server.base}/ok", emptyMap(), profile).code)
        }
    }

    @After fun closeClients() {
        clients.forEach { it.close() }
        runBlocking {
            kotlinx.coroutines.withTimeout(5_000) { clients.forEach { it.engine.coroutineContext[Job]!!.join() } }
        }
        bases.forEach {
            it.dispatcher.executorService.shutdownNow()
            it.connectionPool.evictAll()
        }
    }
}
