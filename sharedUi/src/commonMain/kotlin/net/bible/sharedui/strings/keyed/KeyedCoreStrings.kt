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

package net.bible.sharedui.strings.keyed

import net.bible.sharedcore.platform.CoreStrings

/**
 * [CoreStrings] over a [StringTable]: the same resource keys as `AndroidCoreStrings`, so the two cannot drift apart.
 * Misspelt keys are caught by `KeyedStringsTest` (a missing key answers itself).
 */
class KeyedCoreStrings(private val table: () -> StringTable) : CoreStrings {
    constructor(table: StringTable) : this({ table })
    override val languageTag get() = t.tag
    override val documentSyncActivityTitle get() = t.text("document_sync_activity_title")
    override val documentSyncEnabled get() = t.text("document_sync_enabled")
    override val documentSyncDisabled get() = t.text("document_sync_disabled")
    override val documentSyncTransferRunning get() = t.text("document_sync_transfer_running")
    private fun syncText(key: String, args: List<Any>) = t.fmt(key, *args.toTypedArray())
    override fun documentSyncStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress, documentLabel: String?) =
        net.bible.sharedcore.cloud.documentSyncText(progress, documentLabel, ::syncText)
    override fun documentSyncNotificationStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress) =
        net.bible.sharedcore.cloud.documentSyncNotificationText(progress, ::syncText)
    override fun documentSyncCompactStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress) =
        if (progress.status == net.bible.sharedcore.cloud.DocumentSyncProgressStatus.RUNNING)
            syncText("document_sync_counts", listOf(progress.processed, progress.total))
        else documentSyncNotificationStatus(progress)

    private val t: StringTable get() = table()

    override val errorReport: String get() = t.text("report_error")
    override val errorBackup: String get() = t.text("backup_and_restore")
    override val errorSkip: String get() = t.text("error_skip")
    override val debugTestError: String get() = t.text("debug_test_error")
    override val namelessTitle: String get() = t.text("nameless")
    override fun processingEpub(title: String): String = t.fmt("processing_epub", title)
    override fun creatingIndexFor(name: String): String = t.fmt("creating_index_for", name)
    override fun downloadingJob(name: String): String = t.fmt("downloading_job", name)
    override fun installingBook(name: String): String = t.fmt("installing_book", name)
    override val downloadingFiles: String get() = t.text("downloading_files")
    override val installInitializing: String get() = t.text("install_initializing")
    override val installCopyingConfig: String get() = t.text("install_copying_config")
    override val progressDone: String get() = t.text("progress_done")
    override fun syncCategoryContents(category: String): String = t.text(when (category) {
        "READINGPLANS" -> "reading_plans_content"
        "BOOKMARKS" -> "bookmarks_contents"
        "WORKSPACES" -> "workspaces_contents"
        "MYDOCUMENTS" -> "my_documents_contents"
        "AI_SETTINGS" -> "ai_settings_sync_contents"
        "PROGRESS" -> "progress_sync_contents"
        else -> throw IllegalArgumentException("Unknown sync category: $category")
    })

    override val syncIntroduction: String get() = t.text("prefs_sync_introduction_summary1")
    override val syncAdapterUnavailable: String get() = t.text("sync_adapter_unavailable")
    override fun syncDriveIntroduction(discrete: Boolean): String =
        t.fmt("prefs_sync_introduction_summary2", t.text(if (discrete) "app_name_calculator" else "app_name_medium"))
    override fun syncAdapterSummary(adapter: String): String = t.fmt("sync_adapter_summary", adapter)
    override fun syncLastUpdated(time: String): String = t.fmt("last_updated", time)
    override val syncWaitingForPass: String get() = t.text("sync_waiting_for_pass")
    override fun syncCloudInfo(megabytes: String): String = t.fmt("cloud_info_summary", megabytes)
    override val documentSyncNothing: String get() = t.text("document_sync_enable_dialog_nothing")
    override fun documentSyncUpload(count: Int): String = t.fmt("cloud_doc_summary_upload", count)
    override fun documentSyncUploadSize(count: Int, size: String): String = t.fmt("cloud_doc_summary_upload_size", count, size)
    override fun documentSyncDownload(count: Int): String = t.fmt("cloud_doc_summary_download", count)
    override fun documentSyncDownloadSize(count: Int, size: String): String = t.fmt("cloud_doc_summary_download_size", count, size)
    override val documentSyncWifiWaiting: String get() = t.text("cloud_doc_wifi_waiting")
    override val storageSpaceWarning: String get() = t.text("storage_space_warning")
    override val errorDownloading: String get() = t.text("error_downloading")
    override val errorDownloadingConnection: String get() = t.text("error_downloading_connection")
    override val journalDescription: String get() = t.text("journal_description")
    override val studypads: String get() = t.text("studypads")
    override val compareDescription: String get() = t.text("compare_description")
    override val compareAbbreviation: String get() = t.text("compare_abbreviation")
    override val memorizeDescription: String get() = t.text("memorize_description")
    override val memorizeAbbreviation: String get() = t.text("memorize_abbreviation")
    override val multiDescription: String get() = t.text("multi_description")
    override val multiAbbreviation: String get() = t.text("multi_abbreviation")
    override val myNotesDescription: String get() = t.text("my_notes_description")
    override val myNotesAbbreviation: String get() = t.text("my_notes_abbreviation")
    override fun httpStatusText(code: Int): String = t.text(when (code) {
        403 -> "http_forbidden"
        404 -> "http_not_found"
        else -> "http_unknown"
    })
    override fun errorDownloadingStatus(url: String, statusText: String, code: Int): String =
        t.fmt("error_downloading_status", url, statusText, code)
    override val labelAll: String get() = t.text("all")
    override val installZipSuccessful: String get() = t.text("install_zip_successfull")
    override val installZipCanceled: String get() = t.text("install_zip_canceled")
    override val invalidModule: String get() = t.text("invalid_module")
    override val sqliteInvalidFile: String get() = t.text("sqlite_invalid_file")
    override fun moduleOpenFailed(names: String): String = t.fmt("module_open_failed", names)
    override val aiUnknownPrompt: String get() = t.text("ai_unknown_prompt")
    override val errorPageTooLarge: String get() = t.text("error_page_too_large")
    override fun workspaceNumber(n: Int): String = t.fmt("workspace_number", n)
    override val errorOccurred: String get() = t.text("error_occurred")
    override val errorNoContent: String get() = t.text("error_no_content")
    override fun errorKeyNotInDocument(key: String, initials: String): String =
        t.fmt("error_key_not_in_document2", key, initials)
    override val verseShareAdvertise: String get() =
        t.fmt("verse_share_advertise", t.text("app_name_long"))
    override fun somethingWithParenthesis(a: String, b: String): String = t.fmt("something_with_parenthesis", a, b)
    override fun readingPlanDay(day: String): String = t.fmt("rdg_plan_day", day)
    override val sortByAlphabetical: String get() = t.text("sort_by_alphabetical")
    override val sortByBibleBook: String get() = t.text("sort_by_bible_book")
    override fun documentNotInstalled(initials: String): String = t.fmt("document_not_installed", initials)
    override val noIndexedBibleWithStrongsRef: String get() = t.text("no_indexed_bible_with_strongs_ref")
    override val wordNotFoundInDictionaries: String get() = t.text("word_not_found_in_dictionaries")
    override val speakNoBooksAvailable: String get() = t.text("speak_no_books_available")
    override val speakGeneralError: String get() = t.text("speak_general_error")
    override val verseRangeModeDisabled: String get() = t.text("verse_range_mode_disabled")
    override val rewind: String get() = t.text("rewind")
    override val forward: String get() = t.text("forward")
    override val pause: String get() = t.text("pause")
    override val stop: String get() = t.text("stop")
    override val speakStatusStopped: String get() = t.text("speak_status_stopped")
    override val aiDocumentsName: String get() = t.text("ai_documents_name")
    override val knowledgeGraphDocumentName: String get() = t.text("knowledge_graph_document_name")
    override val knowledgeGraphDescription: String get() = t.text("knowledge_graph_description")
    override val knowledgeGraphMap: String get() = t.text("knowledge_graph_map")
    override val knowledgeGraphTimeline: String get() = t.text("knowledge_graph_timeline")
    override val knowledgeGraphTree: String get() = t.text("knowledge_graph_tree")
    override fun knowledgeGraphViewOf(view: String, subject: String): String = t.fmt("knowledge_graph_view_of", view, subject)
    override val aiDocumentsDescription: String get() = t.text("ai_documents_description")
    override val unsavedPagesName: String get() = t.text("unsaved_pages_name")
    override val studyPadEntryNotAdded: String get() = t.text("study_pad_entry_not_added")
    override fun myDocumentPageTextKept(documentName: String): String = t.fmt("my_document_text_kept_in", documentName)
    override fun sleepTimerStarted(minutes: Int): String = t.fmt("sleep_timer_started", minutes)
    override val webDavUntrustedCertificateTitle: String get() = t.text("webdav_untrusted_certificate_title")
    override val webDavTrustCertificate: String get() = t.text("webdav_trust_certificate")
    override val webDavWrongCredentials: String get() = t.text("webdav_wrong_credentials")
    override val webDavNotAFolder: String get() = t.text("webdav_not_a_folder")
    override val webDavCertificateChanged: String get() = t.text("webdav_certificate_changed")
    override val webDavStorageFull: String get() = t.text("webdav_storage_full")
    override val webDavHttpsRequired: String get() = t.text("webdav_https_required")
    override val webDavUrlMissing: String get() = t.text("sync_server_url_missing")
    override val iCloudDrive: String get() = t.text("adapters_icloud_drive")
    override fun webDavUntrustedCertificateMessage(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String = t.fmt("webdav_untrusted_certificate_message", host, subject, issuer, from, until, fingerprint)
    override fun webDavUntrustedCertificateMessageDevice(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String = t.fmt("webdav_untrusted_certificate_message_device", host, subject, issuer, from, until, fingerprint)
    override val syncError: String get() = t.text("sync_error")
    override val okay: String get() = t.text("okay")
    override val cancel: String get() = t.text("cancel")

    override fun databaseTitle(dbFileName: String): String = t.text(when (dbFileName) {
        "bookmarks.sqlite3" -> "db_bookmarks"
        "readingplans.sqlite3" -> "reading_plans_plural"
        "workspaces.sqlite3" -> "help_workspaces_title"
        "repositories.sqlite3" -> "db_repositories"
        "settings.sqlite3" -> "settings"
        "mydocuments.sqlite3" -> "my_documents_title"
        "ai_settings.sqlite3" -> "ai_settings_sync_title"
        "progress.sqlite3" -> "progress_sync_title"
        else -> throw IllegalStateException("Unknown database file: $dbFileName")
    })
    override val share: String get() = t.text("share")
    override val backupPhoneStorage: String get() = t.text("backup_phone_storage")
    override val backupSaveToFiles: String get() = t.text("backup_save_to_files")
    override val sendBackupFile: String get() = t.text("send_backup_file")
    override val backupBackupTitle: String get() = t.text("backup_backup_title")
    override val backupBackupMessage: String get() = t.text("backup_backup_message")
    override val backupSuccess2: String get() = t.text("backup_success2")
    override val pleaseWait: String get() = t.text("please_wait")
    override val synchronizing: String get() = t.text("synchronizing")
    override val notificationFinished: String get() = t.text("notification_finished")
    override val downloadWaiting: String get() = t.text("download_waiting")
    override val restoreBackupSections: String get() = t.text("restore_backup_sections")
    override val backupModulesTitle: String get() = t.text("backup_modules_title")
    override val backupModulesSuccess: String get() = t.text("backup_modules_success")
    override val apkFile: String get() = t.text("apk_file")
    override val backupApp2: String get() = t.text("backup_app2")
    override val disablingSync: String get() = t.text("disabling_sync")
    override val downloadingBackup: String get() = t.text("downloading_backup")
    override val loadingBackup: String get() = t.text("loading_backup")
    override val restoreUnsuccessfull: String get() = t.text("restore_unsuccessfull")
    override val restoreSuccess: String get() = t.text("restore_success")
    override val restore: String get() = t.text("restore")
    override val import2: String get() = t.text("import2")
    override val resetDatabaseSuccess: String get() = t.text("reset_database_success")
    override val selectAll: String get() = t.text("select_all")
    override val selectNone: String get() = t.text("select_none")
    override fun backupEmailSubject2(name: String): String = t.fmt("backup_email_subject_2", name)
    override fun backupEmailMessage2(name: String): String = t.fmt("backup_email_message_2", name)
    override fun backupModulesEmailSubject2(name: String): String = t.fmt("backup_modules_email_subject_2", name)
    override fun backupModulesEmailMessage2(name: String, modules: String): String = t.fmt("backup_modules_email_message_2", name, modules)
    override fun backupModulesConflict(first: String, second: String, file: String): String =
        t.fmt("backup_modules_conflict", first, second, file)
    override fun backupModulesConflictBook(name: String, version: String, folder: String): String =
        t.fmt("backup_modules_conflict_book", name, version, folder)
    override fun backupFileInfo(version: Int, size: String): String = t.fmt("backup_file_info", version, size)
    override fun backupFileInfoBeforeUpdate(version: Int, size: String): String = t.fmt("backup_file_info_before_update", version, size)
    override fun bookmarksDbStats(firstLabel: String, labels: String, bookmarks: String): String = t.fmt("bookmarks_db_stats", firstLabel, labels, bookmarks)
    override fun addonLabelCopyName(name: String): String = t.fmt("addon_label_copy_name", name)
    override fun addonLabelWithModule(label: String, module: String): String = t.fmt("addon_label_with_module", label, module)
    override fun addonReadOnly(module: String): String = t.fmt("addon_read_only", module)
    override fun addonItemsSkipped(count: Int): String = t.pluralFormat("addon_items_skipped", count, count)
    override val addonReadOnlyUnknown: String get() = t.text("addon_read_only_unknown")
    override val addonLabelCopyFailed: String get() = t.text("addon_label_copy_failed")
    override val exportedStudypadsSubject: String get() = t.text("exported_studypads_subject")
    override fun exportedStudypadsMessage(appName: String): String = t.fmt("exported_studypads_message", appName)
    override val sendExportFile: String get() = t.text("send_export_file")
    override val exportDestinationTitle: String get() = t.text("export_destination_title")
    override val exportDestinationMessage: String get() = t.text("export_destination_message")
    override fun searchUnsupportedSyntax(syntax: String): String = t.fmt("search_unsupported_syntax", syntax)
    override fun searchInvalidRegex(engineMessage: String): String = t.fmt("search_invalid_regex", engineMessage)
    override val searchRegexTooManyWildcards: String get() = t.text("search_regex_too_many_wildcards")
    override val searchRegexNestedRepetition: String get() = t.text("search_regex_nested_repetition")
    override val searchRegexBusy: String get() = t.text("search_regex_busy")
    override val memorizeWordVisibilityEntries: List<String> get() = t.array("memorize_word_visibility_entries")
    override val memorizeWordVisibilityValues: List<String> get() = t.array("memorize_word_visibility_values")
    override val cantChangeWholeVerse: String get() = t.text("cant_change_wholeverse")
    override val wholeVerseTurnedOn: String get() = t.text("whole_verse_turned_on")
    override val help: String get() = t.text("help")
    override val helpMemorizeText: String get() = t.text("help_memorize_text")
    override val helpReadMoreLink: String get() = t.text("help_read_more_link")
    override val helpInUserGuide: String get() = t.text("help_in_user_guide")
    override val verseTip: String get() = t.text("verse_tip")
    override val helpBookmarksText: String get() = t.text("help_bookmarks_text")
    override val watchTutorialVideoPlain: String get() = t.text("watch_tutorial_video_plain")
    override val bookmarksAndMyNotesTitle: String get() = t.text("bookmarks_and_mynotes_title")

    override val prefsNightModeDescriptionsSystemAutoManual: List<String> get() = t.array("prefs_night_mode_descriptions_system_auto_manual")
    override val prefsNightModeValuesSystemAutoManual: List<String> get() = t.array("prefs_night_mode_values_system_auto_manual")
    override val prefsNightModeDescriptionsSystemManual: List<String> get() = t.array("prefs_night_mode_descriptions_system_manual")
    override val prefsNightModeValuesSystemManual: List<String> get() = t.array("prefs_night_mode_values_system_manual")
    override val prefsBibleBookmarkModalActionNames: List<String> get() = t.array("prefs_bible_bookmark_modal_action_names")
    override val prefsBibleBookmarkModalActionIds: List<String> get() = t.array("prefs_bible_bookmark_modal_action_ids")
    override val prefsGenBookmarkModalActionNames: List<String> get() = t.array("prefs_gen_bookmark_modal_action_names")
    override val prefsGenBookmarkModalActionIds: List<String> get() = t.array("prefs_gen_bookmark_modal_action_ids")
    override val experimentalFeaturesNames: List<String> get() = t.array("experimental_features_names")
    override val experimentalFeaturesValues: List<String> get() = t.array("experimental_features_values")
    override val prefsToolbarButtonActionDescriptions: List<String> get() = t.array("prefs_toolbar_button_action_descriptions")
    override val prefsToolbarButtonActionValues: List<String> get() = t.array("prefs_toolbar_button_action_values")
    override val prefsBibleViewSwipeModeDescriptions: List<String> get() = t.array("prefs_bible_view_swipe_mode_descriptions")
    override val prefsBibleViewSwipeModeValues: List<String> get() = t.array("prefs_bible_view_swipe_mode_values")
    override val prefsInterfaceLocaleDescriptions: List<String> get() = t.array("prefs_interface_locale_descriptions")
    override val prefsInterfaceLocaleValues: List<String> get() = t.array("prefs_interface_locale_values")
    override val prefsNotesContentTypeEntries: List<String> get() = t.array("prefs_notes_content_type_entries")
    override val prefsNotesContentTypeValues: List<String> get() = t.array("prefs_notes_content_type_values")
    override val prefsDisplayColorModeNames: List<String> get() = t.array("prefs_display_color_mode_names")
    override val prefsDisplayColorModeValues: List<String> get() = t.array("prefs_display_color_mode_values")

    // dialog copy: B3b
    override val cloudReplaceConfirm: String get() = t.text("cloud_replace_confirm")
    override val cloudJoinPlanTitle: String get() = t.text("cloud_join_plan_title")
    override val cloudJoinPlanLead: String get() = t.text("cloud_join_plan_lead")
    override val cloudJoinMerge: String get() = t.text("cloud_join_merge")
    override val cloudJoinMergeDetail: String get() = t.text("cloud_join_merge_detail")
    override val cloudJoinFetch: String get() = t.text("cloud_join_fetch")
    override val cloudJoinFetchDetail: String get() = t.text("cloud_join_fetch_detail")
    override val cloudJoinCreate: String get() = t.text("cloud_join_create")
    override val cloudJoinCreateDetail: String get() = t.text("cloud_join_create_detail")
    override val cloudJoinDisable: String get() = t.text("cloud_join_disable")
    override val cloudJoinDisableDetail: String get() = t.text("cloud_join_disable_detail")
    override fun cloudJoinUploadNote(contents: String): String = t.fmt("cloud_join_upload_note", contents)
    override val cloudJoinConfirmTitle: String get() = t.text("cloud_join_confirm_title")
    override val cloudJoinConfirmLead: String get() = t.text("cloud_join_confirm_lead")
    override fun cloudJoinOutcomeMerge(contents: String): String = t.fmt("cloud_join_outcome_merge", contents)
    override fun cloudJoinOutcomeFetch(contents: String): String = t.fmt("cloud_join_outcome_fetch", contents)
    override fun cloudJoinOutcomeCreate(contents: String): String = t.fmt("cloud_join_outcome_create", contents)
    override fun cloudJoinOutcomeDisable(contents: String): String = t.fmt("cloud_join_outcome_disable", contents)
    override fun cloudJoinOutcomeUpload(contents: String): String = t.fmt("cloud_join_outcome_upload", contents)
    override val cloudJoinWarning: String get() = t.text("cloud_join_warning")
    override val cloudJoinNext: String get() = t.text("cloud_join_next")
    override val cloudJoinBack: String get() = t.text("cloud_join_back")
    override val cloudJoinStart: String get() = t.text("cloud_join_start")
    override val cloudJoinReplace: String get() = t.text("cloud_join_replace")
    override val signInFailedLead: String get() = t.text("sign_in_failed_lead")
    override fun syncTooOldLead(contents: String): String = t.fmt("sync_too_old_lead", contents)
    override val syncTooOldDetail: String get() = t.text("sync_too_old_detail")
    override fun syncPatchGap(contents: String): String = t.fmt("sync_patch_gap", contents)
    override fun syncUploadRefused(contents: String): String = t.fmt("sync_upload_refused_report", contents)
    override fun syncMergeUndone(contents: String): String = t.fmt("sync_merge_undone", contents)
    override fun syncMergeEditsKept(backup: String): String = t.fmt("sync_merge_edits_kept", backup)
    override fun syncMergeOnlyEditsKept(contents: String, backup: String): String = t.fmt("sync_merge_only_edits_kept", contents, backup)
    override fun syncMergeOriginalKept(contents: String, backup: String): String = t.fmt("sync_merge_original_kept", contents, backup)
    override fun syncMergePatchGap(contents: String): String = t.fmt("sync_merge_patch_gap", contents)
    override fun syncJoinWaits(contents: String): String = t.fmt("sync_join_waits", contents)
    override fun syncMergeSkipGapLead(contents: String): String = t.fmt("sync_merge_skip_gap_lead", contents)
    override val syncMergeSkipGapDetail: String get() = t.text("sync_merge_skip_gap_detail")
    override val syncMergeSkipGap: String get() = t.text("sync_merge_skip_gap")
    override fun syncFetchSkipGapLead(contents: String): String = t.fmt("sync_fetch_skip_gap_lead", contents)
    override val syncFetchSkipGapDetail: String get() = t.text("sync_fetch_skip_gap_detail")
    override val syncSkipGapNotNow: String get() = t.text("sync_skip_gap_not_now")
    override val syncSkipGapConfirm: String get() = t.text("sync_skip_gap_confirm")
    override fun backupReplaceLead(contents: String): String = t.fmt("backup_replace_lead", contents)
    override val backupReplaceDetail: String get() = t.text("backup_replace_detail")
    override val restoreSomeLeftOutLead: String get() = t.text("restore_some_left_out_lead")
    override val restoreAllNewerLead: String get() = t.text("restore_all_newer_lead")
    override val restoreNothingUsableLead: String get() = t.text("restore_nothing_usable_lead")
    override fun restoreAllNewerDetail(sections: String): String = t.fmt("restore_all_newer_detail", sections)
    override val restoreFailedUnchanged: String get() = t.text("restore_failed_unchanged")
    override fun restoreFailedSection(section: String): String = t.fmt("restore_failed_section", section)
    override val restoreNotUndone: String get() = t.text("restore_not_undone")
    override val storageFullTitle: String get() = t.text("storage_full_title")
    override val storageFullMessage: String get() = t.text("storage_full_message")
    override val chosenFileIncomplete: String get() = t.text("chosen_file_incomplete")
    override fun restoreNewerSections(sections: String): String = t.fmt("restore_newer_sections", sections)
    override fun restoreDamagedSections(sections: String): String = t.fmt("restore_damaged_sections", sections)
    override val restoreUnknownSection: String get() = t.text("restore_unknown_section")
    override val restoreTheRest: String get() = t.text("restore_the_rest")
    override fun resetDatabaseLead(name: String): String = t.fmt("reset_database_lead", name)
    override val resetDatabaseDetail: String get() = t.text("reset_database_detail")
    override val resetDatabaseButton: String get() = t.text("reset_database_button")
    override val restoreAllLead: String get() = t.text("restore_all_lead")
    override fun restoreOrImportLead(contents: String): String = t.fmt("restore_or_import_lead", contents)
    override val restoreConsequence: String get() = t.text("restore_consequence")
    override val importConsequence: String get() = t.text("import_consequence")
    // end dialog copy: B3b
}
