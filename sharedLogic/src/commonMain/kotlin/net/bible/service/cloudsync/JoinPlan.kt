package net.bible.service.cloudsync

/** What a category's join needs, as found by the read-only [CloudSync.probeJoin]. */
sealed interface JoinState {
    /** Folder known and joined, nothing to ask. */
    data object Ready : JoinState
    /** Interrupted merge files present; execute recovers the database and disables the category. */
    data object NeedsRecovery : JoinState
    /** No cloud folder: create and upload, no question. */
    data object NeedsCreate : JoinState
    /** A cloud folder exists but this device has not joined it: the user decides (fetch, merge or create anew). */
    data class NeedsDecision(val preliminaryFolderId: String) : JoinState
    /**
     * A cloud folder without its initial file: another device's "Copy to cloud" that has not finished (or was cut off).
     * Not ready to join: the pass leaves the category as it is, asks nothing, and the next pass looks again.
     */
    data class CloudIncomplete(val folderId: String) : JoinState
}

/**
 * Result of [CloudSync.probeJoin]. [resetNamespace] and [dropStaleState] are the stored-state clean-ups that
 * [CloudSync.executeJoin] applies before acting; the probe itself writes nothing.
 */
data class JoinProbe(
    val category: SyncableDatabaseDefinition,
    val state: JoinState,
    val resetNamespace: Boolean,
    val dropStaleState: Boolean,
    /** False for the placeholder [JoinState.NeedsCreate] of a probe that did not list the cloud: it says nothing about the cloud and must not consume a stored decision. */
    val cloudListed: Boolean = true,
)

/** The answers of the join plan dialog; [value] is the [net.bible.sharedcore.ui.dialog.DialogAnswer.value] on the wire. */
enum class JoinChoice(val value: String) {
    MERGE("merge"), FETCH("fetch"), CREATE("create"), DISABLE("disable");

    /** The operation this choice runs; [DISABLE] runs none (null) and leaves the category off. */
    fun toOperation(): CloudSync.InitialOperation? = when (this) {
        MERGE -> CloudSync.InitialOperation.MERGE
        FETCH -> CloudSync.InitialOperation.FETCH_INITIAL
        CREATE -> CloudSync.InitialOperation.CREATE_NEW
        DISABLE -> null
    }

    companion object {
        fun fromValue(value: String?): JoinChoice? = entries.firstOrNull { it.value == value }
    }
}

/** The user's answer to the join plan dialog ([CloudSync.askJoinPlanAnswer]). */
sealed interface JoinPlanAnswer {
    /** The operation per category; null for a category the user left off ("Don't sync"). */
    class Chosen(val operations: Map<SyncableDatabaseDefinition, CloudSync.InitialOperation?>) : JoinPlanAnswer
    /** The Cancel button (or the dialog dropped): the categories being joined go off. */
    data object Cancelled : JoinPlanAnswer
    /** A tap outside the dialog: nothing decided, nothing turned off; the next pass asks again (#4075). */
    data object Later : JoinPlanAnswer
}
