/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.sharedcore.ui.dialog

import net.bible.sharedcore.settings.SettingsItem

/**
 * A dialog raised through [AppDialogController] — the owner-less generic dialogs (`Dialogs.kt`,
 * `CommonUtils`' helpers, `Hourglass`, service callers). A dialog that belongs to a feature lives in
 * that feature's own state instead (spec D4). Every text is already resolved (spec D5).
 *
 * HTML: [Message.message] and [Confirm.message] are HTML, rendered by `AbHtmlText` — the classic
 * dialogs ran every such body through `Html.fromHtml` (spec §3.2 finding 2).
 */
sealed interface AppDialogRequest {
    val title: String?

    /** Resolve at composition time so an open iOS dialog follows the current language. */
    class Localized(val resolve: () -> AppDialogRequest) : AppDialogRequest {
        override val title: String? get() = resolve().title
    }

    /** Class A. [neutralText] is the third button ("Report error", "Show unlock info"). */
    data class Message(
        override val title: String?,
        val message: String,
        val confirmText: String,
        val dismissText: String? = null,
        val neutralText: String? = null,
        val cancellable: Boolean = false,
        val detail: String? = null,
        val destructive: Boolean = false,
        val presentation: DialogPresentation = DialogPresentation.Dialog,
    ) : AppDialogRequest {
        init {
            require(presentation != DialogPresentation.Page || neutralText == null) { "A page has no neutral button" }
        }
    }

    /** Class B. [message] may be null (a title-only question, e.g. `simpleQuestion(message = null)`). */
    data class Confirm(
        override val title: String?,
        val message: String?,
        val confirmText: String,
        val dismissText: String,
        val cancellable: Boolean = true,
        val detail: String? = null,
        val destructive: Boolean = false,
        val presentation: DialogPresentation = DialogPresentation.Dialog,
    ) : AppDialogRequest

    /** Class C, a sheet. */
    data class SingleChoice(
        override val title: String?,
        val choices: List<SettingsItem.Choice>,
        val selectedValue: String?,
    ) : AppDialogRequest

    /** Class D, a sheet. Ids are the [SettingsItem.Choice.value]s. */
    data class MultiChoice(
        override val title: String?,
        val options: List<SettingsItem.Choice>,
        val selectedIds: List<String>,
        val confirmText: String,
        val dismissText: String,
        val selectAllText: String? = null,
        val selectNoneText: String? = null,
        /**
         * A pure function of the currently checked ids, rendered under the option list (e.g.
         * `GetCommentariesTool`'s live token total) -- recomputed by the host every time the user
         * toggles a row. `null`: no footer (existing callers unchanged).
         */
        val footerFor: ((List<String>) -> String)? = null,
    ) : AppDialogRequest

    /** Class E input. [neutralText] is an optional third button (answered [AppDialogResult.Neutral]). */
    data class TextInput(
        override val title: String?,
        val message: String?,
        val initial: String,
        val confirmText: String,
        val dismissText: String,
        val neutralText: String? = null,
        val numeric: Boolean = false,
        val masked: Boolean = false,
        val cancellable: Boolean = true,
        /**
         * Fix batch 1 §2.9: when non-null, the half-typed value is kept under this key across a
         * withdrawn-and-reraised request (Activity recreate). See `AppDialogController.draft`.
         */
        val draftKey: String? = null,
    ) : AppDialogRequest

    /**
     * Class F. [asActionSheet] is spec §7's split: true = a list of actions (`AbActionSheet`),
     * false = answers to a question (`AbOptionsDialog`). Answered [AppDialogResult.Selected] with the
     * chosen [SettingsItem.Choice.value], or [AppDialogResult.Cancel]. [message] is HTML, rendered by
     * `AbHtmlText`, like [Message.message] and [Confirm.message]. A non-null [checkboxLabel]
     * shows a checkbox in a dialog (even when [asActionSheet] is true), initially [Options.checkboxChecked],
     * and returns [AppDialogResult.SelectedWithCheckbox] instead.
     */
    data class Options(
        override val title: String?,
        val message: String?,
        val options: List<DialogAnswer>,
        val dismissText: String?,
        val asActionSheet: Boolean,
        val cancellable: Boolean = true,
        val checkboxLabel: String? = null,
        val checkboxChecked: Boolean = false,
    ) : AppDialogRequest

    /**
     * The collected "the cloud already has data" plan of a sync start: one decision per [rows] category, then one
     * confirmation of everything that will happen. The host owns both steps and the navigation between them; only
     * the final answer travels back, as [AppDialogResult.SyncJoinChoices] (or [AppDialogResult.Cancel]).
     * [uploadNotes] and [createOutcomes] describe the categories that have no data in the cloud yet and are
     * uploaded without a question. [outcomeLine] builds a decided row's confirmation line from its [Row.key] and
     * chosen [DialogAnswer.value]. [replaceText] replaces [startText] on the confirmation when a choice overwrites
     * data, and [warning] is then shown as well.
     */
    data class SyncJoinPlan(
        override val title: String?,
        val lead: String,
        val rows: List<Row>,
        val uploadNotes: List<String>,
        val choices: List<DialogAnswer>,
        val defaultChoice: String,
        val confirmTitle: String,
        val confirmLead: String,
        val outcomeLine: (rowKey: String, choice: String) -> String,
        val createOutcomes: List<String>,
        val warning: String,
        val nextText: String,
        val backText: String,
        val cancelText: String,
        val startText: String,
        val replaceText: String,
    ) : AppDialogRequest {
        /** One category to decide: [key] is what the answer maps back, [label] the text shown. */
        data class Row(val key: String, val label: String)
    }

    /**
     * `Hourglass`. Never answered — removed by [AppDialogController.dismiss]. Never cancellable.
     * Drawn underneath; never blocks answerable requests (see [AppDialogController.progress]).
     */
    data class Progress(override val title: String?, val message: String) : AppDialogRequest

    /**
     * Class G. A notice with the app logo and inline icons (spec §6.1 "images are not the
     * converter's job") — the replacement for a platform `AlertDialog.Builder` that also called
     * `setIcon`/embedded an `ImageSpan` (`ReadingAppBootstrap.showStableNotice`/`showBetaNotice`,
     * `CommonUtils.showHelp`). [blocks] render top-down in `AbNoticeDialog`, each spaced from its
     * neighbours by the Column itself — none of them carries its own leading/trailing `<br><br>`.
     * Buttons follow [Message]'s mapping: [confirmText] -> `Ok`, [dismissText] -> `Cancel` (as does
     * back/scrim, always cancellable — there is no `cancellable` flag because none of today's three
     * notices calls `setCancelable(false)`), [neutralText] -> `Neutral`.
     */
    data class Notice(
        override val title: String?,
        val showTitleLogo: Boolean,
        val blocks: List<NoticeBlock>,
        val confirmText: String,
        val dismissText: String? = null,
        val neutralText: String? = null,
        val presentation: DialogPresentation = DialogPresentation.Dialog,
    ) : AppDialogRequest {
        init {
            if (presentation == DialogPresentation.Page) {
                require(neutralText == null) { "A page has no neutral button" }
                require(blocks.all { it is NoticeBlock.Html }) {
                    "A page shows Html blocks only (logo, QR code and icon lines are dialog furniture)"
                }
            }
        }
    }

    /**
     * The 6.0 stable release notice (`ReleaseNotice`): its content is drawn by the host from string
     * resources, so only the facts it depends on travel here. [sponsorAllowed] is false where the sponsor
     * action must not be offered (iOS). [dontShowAgain] is the checkbox's initial state: the notice is asked again
     * after each action, and the box keeps what the user ticked. Answered [AppDialogResult.ReleaseNoticeAnswer].
     */
    data class ReleaseNotice(
        val version: String,
        val sponsorAllowed: Boolean,
        val computerAllowed: Boolean = true,
        val dontShowAgain: Boolean = false,
    ) : AppDialogRequest {
        override val title: String? = null
    }

    sealed interface NoticeBlock {
        data class Html(val html: String) : NoticeBlock
        /** The app logo centred at 2× size — hidden by the CALLER in discrete mode, as today. */
        data object Logo : NoticeBlock

        /** The AndBible homepage QR code, black on a white rounded box in every theme (so it stays scannable). */
        data object QrCode : NoticeBlock
        /** One HTML line led by an inline icon (the `$` sponsor icon). */
        data class IconLine(val icon: NoticeIcon, val html: String) : NoticeBlock
    }
    enum class NoticeIcon { Money }
}

/**
 * How a [AppDialogRequest.Message], [AppDialogRequest.Confirm] or [AppDialogRequest.Notice] is shown:
 * [Dialog] is the centred dialog; [Page] is the full-screen text page (`AbTextPage`) for long text. A page keeps the
 * request's buttons and answers: a request with a dismiss text is a decision page, one without is read-only.
 *
 * A page has no neutral button, and a [AppDialogRequest.Notice] page shows only [AppDialogRequest.NoticeBlock.Html]
 * blocks and is always cancellable (a notice has no `cancellable` flag); a page request that sets
 * [AppDialogRequest.Message.neutralText] / [AppDialogRequest.Notice.neutralText] or has other blocks fails its
 * constructor's `require`.
 * A null title omits the page heading.
 */
enum class DialogPresentation { Dialog, Page }

sealed interface AppDialogResult {
    data object Ok : AppDialogResult
    /** Cancel button, back, scrim, or a request dropped by [AppDialogController.cancelAll]. */
    data object Cancel : AppDialogResult
    data object Neutral : AppDialogResult
    data class Text(val value: String) : AppDialogResult
    data class Selected(val value: String) : AppDialogResult
    data class SelectedWithCheckbox(val value: String, val checked: Boolean) : AppDialogResult
    data class SelectedMany(val ids: List<String>) : AppDialogResult
    /**
     * The [AppDialogRequest.SyncJoinPlan] answer: each row key mapped to its chosen [DialogAnswer.value]. That request
     * answers [Neutral] for a tap outside it ("ask later": nothing decided) and [Cancel] for its Cancel button.
     */
    data class SyncJoinChoices(val choices: Map<String, String>) : AppDialogResult
    /**
     * The [AppDialogRequest.ReleaseNotice] answer: the chosen [action] (null = Close, back or scrim) and the checkbox
     * state. An action does not end the notice: `ReleaseNotice` runs it and asks again.
     */
    data class ReleaseNoticeAnswer(val action: ReleaseNoticeAction?, val dontShowAgain: Boolean) : AppDialogResult
}

/** The action buttons of the 6.0 release notice; the INSTALL_* actions are its platform pills. */
enum class ReleaseNoticeAction {
    VIDEO, COMPUTER, SHARE, SPONSOR, WEBSITE,
    INSTALL_ANDROID, INSTALL_IOS, INSTALL_WINDOWS, INSTALL_MAC, INSTALL_LINUX,
}

/** The queue head as the host sees it: [id] is what the host passes back to `respond`. */
data class ShownDialog(val id: Long, val request: AppDialogRequest)
