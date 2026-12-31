package net.bible.service.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.crosswire.common.util.HttpTransport
import java.net.URI

/** Passes requests to [delegate], except that a GET never answers while [stalled]; [started] completes when one hangs. */
class StallingTransport(
    private val delegate: HttpTransport,
    private val stalls: (URI) -> Boolean = { true },
) : HttpTransport {
    @Volatile var stalled = true
    val started = CompletableDeferred<Unit>()

    override suspend fun head(uri: URI, timeoutMs: Int) = delegate.head(uri, timeoutMs)
    override suspend fun get(uri: URI, timeoutMs: Int) =
        if (stalled && stalls(uri)) {
            started.complete(Unit)
            awaitCancellation()
        } else delegate.get(uri, timeoutMs)
}
