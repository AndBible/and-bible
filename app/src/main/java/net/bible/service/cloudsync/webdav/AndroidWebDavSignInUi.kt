package net.bible.service.cloudsync.webdav

import android.content.Context
import net.bible.android.activity.R
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedcore.ui.dialog.plainTextToHtml
import net.bible.sharedcore.webdav.DavCertificateInfo
import org.koin.mp.KoinPlatform

/** Production UI: the trust prompt goes through the app-wide [AppDialogController] queue. */
class AndroidWebDavSignInUi(private val app: Context) : WebDavSignInUi {
    private val dialogs: AppDialogController get() = KoinPlatform.getKoin().get()

    override suspend fun confirmCertificate(info: DavCertificateInfo): Boolean {
        val df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
        val result = dialogs.await(AppDialogRequest.Confirm(
            title = app.getString(R.string.webdav_untrusted_certificate_title),
            // The dialog renders its message as HTML, so the plain-text newlines must become <br> and the
            // certificate fields must be escaped (same as HostWebDavCertificatePrompt on desktop and iOS).
            message = plainTextToHtml(app.getString(R.string.webdav_untrusted_certificate_message,
                info.host, info.subject, info.issuer,
                df.format(java.util.Date(info.notBefore)), df.format(java.util.Date(info.notAfter)),
                formatFingerprint(info.sha256))),
            confirmText = app.getString(R.string.webdav_trust_certificate),
            dismissText = app.getString(R.string.cancel),
            cancellable = true,
            presentation = net.bible.sharedcore.ui.dialog.DialogPresentation.Page,
        ))
        return result == AppDialogResult.Ok
    }

    override fun message(kind: WebDavMessage): String = app.getString(when (kind) {
        WebDavMessage.WRONG_CREDENTIALS -> R.string.webdav_wrong_credentials
        WebDavMessage.NOT_A_FOLDER -> R.string.webdav_not_a_folder
        WebDavMessage.CERTIFICATE_CHANGED -> R.string.webdav_certificate_changed
        WebDavMessage.STORAGE_FULL -> R.string.webdav_storage_full
        WebDavMessage.HTTPS_REQUIRED -> R.string.webdav_https_required
        WebDavMessage.URL_MISSING -> R.string.sync_server_url_missing
    })
}
