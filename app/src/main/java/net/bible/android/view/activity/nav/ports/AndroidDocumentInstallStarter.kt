package net.bible.android.view.activity.nav.ports

import android.content.Context
import android.net.Uri
import net.bible.service.installzip.DocumentInstallService
import net.bible.sharedui.app.ports.CompletingDocumentInstallStarter
import net.bible.sharedui.app.ports.DocumentRef

class AndroidDocumentInstallStarter(private val context: Context) : CompletingDocumentInstallStarter {
    override fun start(uris: List<DocumentRef>, action: String?) {
        DocumentInstallService.start(context, uris.map { Uri.parse(it.uri) }, action)
    }

    override suspend fun startAndAwait(uris: List<DocumentRef>, action: String?) {
        DocumentInstallService.startAndAwait(context, uris.map { Uri.parse(it.uri) }, action)
    }

    override fun hostBound() = DocumentInstallService.hostBound()
    override fun hostUnbound() = DocumentInstallService.hostUnbound()
}
