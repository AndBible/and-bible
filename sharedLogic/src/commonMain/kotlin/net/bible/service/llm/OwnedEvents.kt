package net.bible.service.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import net.bible.service.cloudsync.CloudSync
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppCoroutineScope

/**
 * Registers synchronously, buffering events until the application owner can process them. A failed [handler] is logged
 * and does not end the subscription: the next event is handled again.
 */
internal fun <T : Any> Events<T>.collectOwned(
    scope: AppCoroutineScope,
    handler: suspend (T) -> Unit,
): Job {
    val queue = Channel<T>(Channel.UNLIMITED)
    val subscription = subscribe { queue.trySend(it) }
    return scope.launch {
        for (event in queue) {
            try { handler(event) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.e("OwnedEvents", "Handling an event failed", e) }
        }
    }.also { job ->
        job.invokeOnCompletion {
            subscription.cancel()
            queue.cancel()
        }
    }
}

/**
 * Runs [reload] after every in-process replacement of the AI database (a restore, a sync's initial download): neither
 * emits [AiSettings.configChanged], and what a service loaded before is of the old database.
 *
 * The settings come first, so [reload] sees the new row. After a failed reload (the replacement ended without a usable
 * database) the next replacement reloads again, see [collectOwned].
 */
internal fun AppCoroutineScope.reloadAfterAiDatabaseReplacement(settings: AiSettings, cloudSync: CloudSync, reload: suspend () -> Unit) {
    for (replaced in listOf(DatabaseContainer.databaseRestored, cloudSync.workspaceRefreshRequired)) {
        replaced.collectOwned(this) {
            settings.ensureLoaded()
            reload()
        }
    }
}
