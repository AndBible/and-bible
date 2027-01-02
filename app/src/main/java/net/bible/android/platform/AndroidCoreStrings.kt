package net.bible.android.platform

import android.content.Context
import net.bible.android.activity.R
import net.bible.android.view.util.locale.firstLocale
import net.bible.sharedcore.platform.CoreStrings

/** Reads the resource on every access so locale changes take effect. */
class AndroidCoreStrings(private val context: Context) : CoreStrings {
    override val languageTag get() = context.resources.configuration.firstLocale.toLanguageTag()
    override val documentSyncActivityTitle get() = context.getString(R.string.document_sync_activity_title)
    override val documentSyncEnabled get() = context.getString(R.string.document_sync_enabled)
    override val documentSyncDisabled get() = context.getString(R.string.document_sync_disabled)
    override val documentSyncTransferRunning get() = context.getString(R.string.document_sync_transfer_running)
    private fun syncText(key: String, args: List<Any>): String {
        val id = when (key) {
            "document_sync_counts" -> R.string.document_sync_counts
            "document_sync_idle" -> R.string.document_sync_idle
            "document_sync_running" -> R.string.document_sync_running
            "document_sync_finished" -> R.string.document_sync_finished
            "document_sync_failed" -> R.string.document_sync_failed
            "document_sync_incomplete" -> R.string.document_sync_incomplete
            "document_sync_cancelled" -> R.string.document_sync_cancelled
            "document_sync_interrupted" -> R.string.document_sync_interrupted
            "document_sync_operation_push" -> R.string.document_sync_operation_push
            "document_sync_operation_download" -> R.string.document_sync_operation_download
            "document_sync_operation_remove" -> R.string.document_sync_operation_remove
            "document_sync_operation_purge" -> R.string.document_sync_operation_purge
            "document_sync_operation_uninstall" -> R.string.document_sync_operation_uninstall
            "document_sync_operation_label" -> R.string.document_sync_operation_label
            "document_sync_running_detail" -> R.string.document_sync_running_detail
            "document_sync_running_bytes" -> R.string.document_sync_running_bytes
            "document_sync_running_bytes_total" -> R.string.document_sync_running_bytes_total
            "document_sync_finishing" -> R.string.document_sync_finishing
            else -> error("Unknown document sync string key: $key")
        }
        return context.getString(id, *args.toTypedArray())
    }
    override fun documentSyncStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress, documentLabel: String?) =
        net.bible.sharedcore.cloud.documentSyncText(progress, documentLabel, ::syncText)
    override fun documentSyncNotificationStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress) =
        net.bible.sharedcore.cloud.documentSyncNotificationText(progress, ::syncText)
    override fun documentSyncCompactStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress) =
        if (progress.status == net.bible.sharedcore.cloud.DocumentSyncProgressStatus.RUNNING)
            syncText("document_sync_counts", listOf(progress.processed, progress.total))
        else documentSyncNotificationStatus(progress)

    override val errorReport: String get() = context.getString(R.string.report_error)
    override val errorBackup: String get() = context.getString(R.string.backup_and_restore)
    override val errorSkip: String get() = context.getString(R.string.error_skip)
    override val debugTestError: String get() = context.getString(R.string.debug_test_error)
    override val namelessTitle: String get() = context.getString(R.string.nameless)
    override fun processingEpub(title: String): String = context.getString(R.string.processing_epub, title)
    override fun creatingIndexFor(name: String): String = context.getString(R.string.creating_index_for, name)
    override fun downloadingJob(name: String): String = context.getString(R.string.downloading_job, name)
    override fun installingBook(name: String): String = context.getString(R.string.installing_book, name)
    override val downloadingFiles: String get() = context.getString(R.string.downloading_files)
    override val installInitializing: String get() = context.getString(R.string.install_initializing)
    override val installCopyingConfig: String get() = context.getString(R.string.install_copying_config)
    override val progressDone: String get() = context.getString(R.string.progress_done)
    override fun syncCategoryContents(category: String): String = context.getString(when (category) {
        "READINGPLANS" -> R.string.reading_plans_content
        "BOOKMARKS" -> R.string.bookmarks_contents
        "WORKSPACES" -> R.string.workspaces_contents
        "MYDOCUMENTS" -> R.string.my_documents_contents
        "AI_SETTINGS" -> R.string.ai_settings_sync_contents
        "PROGRESS" -> R.string.progress_sync_contents
        else -> throw IllegalArgumentException("Unknown sync category: $category")
    })

    override val syncIntroduction: String get() = context.getString(R.string.prefs_sync_introduction_summary1)
    override val syncAdapterUnavailable: String get() = context.getString(R.string.sync_adapter_unavailable)
    override fun syncDriveIntroduction(discrete: Boolean): String =
        context.getString(R.string.prefs_sync_introduction_summary2, context.getString(syncSummaryAppName(discrete)))
    override fun syncAdapterSummary(adapter: String): String = context.getString(R.string.sync_adapter_summary, adapter)
    override fun syncLastUpdated(time: String): String = context.getString(R.string.last_updated, time)
    override val syncWaitingForPass: String get() = context.getString(R.string.sync_waiting_for_pass)
    override fun syncCloudInfo(megabytes: String): String = context.getString(R.string.cloud_info_summary, megabytes)
    override val documentSyncNothing: String get() = context.getString(R.string.document_sync_enable_dialog_nothing)
    override fun documentSyncUpload(count: Int): String = context.getString(R.string.cloud_doc_summary_upload, count)
    override fun documentSyncUploadSize(count: Int, size: String): String = context.getString(R.string.cloud_doc_summary_upload_size, count, size)
    override fun documentSyncDownload(count: Int): String = context.getString(R.string.cloud_doc_summary_download, count)
    override fun documentSyncDownloadSize(count: Int, size: String): String = context.getString(R.string.cloud_doc_summary_download_size, count, size)
    override val documentSyncWifiWaiting: String get() = context.getString(R.string.cloud_doc_wifi_waiting)
    override val storageSpaceWarning: String get() = context.getString(R.string.storage_space_warning)
    override val errorDownloading: String get() = context.getString(R.string.error_downloading)
    override val errorDownloadingConnection: String get() = context.getString(R.string.error_downloading_connection)
    override val journalDescription: String get() = context.getString(R.string.journal_description)
    override val studypads: String get() = context.getString(R.string.studypads)
    override val compareDescription: String get() = context.getString(R.string.compare_description)
    override val compareAbbreviation: String get() = context.getString(R.string.compare_abbreviation)
    override val memorizeDescription: String get() = context.getString(R.string.memorize_description)
    override val memorizeAbbreviation: String get() = context.getString(R.string.memorize_abbreviation)
    override val multiDescription: String get() = context.getString(R.string.multi_description)
    override val multiAbbreviation: String get() = context.getString(R.string.multi_abbreviation)
    override val myNotesDescription: String get() = context.getString(R.string.my_notes_description)
    override val myNotesAbbreviation: String get() = context.getString(R.string.my_notes_abbreviation)
    override fun httpStatusText(code: Int): String = context.getString(when (code) {
        403 -> R.string.http_forbidden
        404 -> R.string.http_not_found
        else -> R.string.http_unknown
    })
    override fun errorDownloadingStatus(url: String, statusText: String, code: Int): String =
        context.getString(R.string.error_downloading_status, url, statusText, code)
    override val labelAll: String get() = context.getString(R.string.all)
    override val installZipSuccessful: String get() = context.getString(R.string.install_zip_successfull)
    override val installZipCanceled: String get() = context.getString(R.string.install_zip_canceled)
    override val invalidModule: String get() = context.getString(R.string.invalid_module)
    override val sqliteInvalidFile: String get() = context.getString(R.string.sqlite_invalid_file)
    override fun moduleOpenFailed(names: String): String = context.getString(R.string.module_open_failed, names)
    override val aiUnknownPrompt: String get() = context.getString(R.string.ai_unknown_prompt)
    override val errorPageTooLarge: String get() = context.getString(R.string.error_page_too_large)
    override fun workspaceNumber(n: Int): String = context.getString(R.string.workspace_number, n)
    override val errorOccurred: String get() = context.getString(R.string.error_occurred)
    override val errorNoContent: String get() = context.getString(R.string.error_no_content)
    override fun errorKeyNotInDocument(key: String, initials: String): String =
        context.getString(R.string.error_key_not_in_document2, key, initials)
    override val verseShareAdvertise: String get() =
        context.getString(R.string.verse_share_advertise, context.getString(R.string.app_name_long))
    override fun somethingWithParenthesis(a: String, b: String): String = context.getString(R.string.something_with_parenthesis, a, b)
    override fun readingPlanDay(day: String): String = context.getString(R.string.rdg_plan_day, day)
    override val sortByAlphabetical: String get() = context.getString(R.string.sort_by_alphabetical)
    override val sortByBibleBook: String get() = context.getString(R.string.sort_by_bible_book)
    override fun documentNotInstalled(initials: String): String = context.getString(R.string.document_not_installed, initials)
    override val noIndexedBibleWithStrongsRef: String get() = context.getString(R.string.no_indexed_bible_with_strongs_ref)
    override val wordNotFoundInDictionaries: String get() = context.getString(R.string.word_not_found_in_dictionaries)
    override val speakNoBooksAvailable: String get() = context.getString(R.string.speak_no_books_available)
    override val speakGeneralError: String get() = context.getString(R.string.speak_general_error)
    override val verseRangeModeDisabled: String get() = context.getString(R.string.verse_range_mode_disabled)
    override val rewind: String get() = context.getString(R.string.rewind)
    override val forward: String get() = context.getString(R.string.forward)
    override val pause: String get() = context.getString(R.string.pause)
    override val stop: String get() = context.getString(R.string.stop)
    override val speakStatusStopped: String get() = context.getString(R.string.speak_status_stopped)
    override val aiDocumentsName: String get() = context.getString(R.string.ai_documents_name)
    override val knowledgeGraphDocumentName: String get() = context.getString(R.string.knowledge_graph_document_name)
    override val knowledgeGraphDescription: String get() = context.getString(R.string.knowledge_graph_description)
    override val knowledgeGraphMap: String get() = context.getString(R.string.knowledge_graph_map)
    override val knowledgeGraphTimeline: String get() = context.getString(R.string.knowledge_graph_timeline)
    override val knowledgeGraphTree: String get() = context.getString(R.string.knowledge_graph_tree)
    override fun knowledgeGraphViewOf(view: String, subject: String): String = context.getString(R.string.knowledge_graph_view_of, view, subject)
    override val aiDocumentsDescription: String get() = context.getString(R.string.ai_documents_description)
    override val unsavedPagesName: String get() = context.getString(R.string.unsaved_pages_name)
    override val studyPadEntryNotAdded: String get() = context.getString(R.string.study_pad_entry_not_added)
    override fun myDocumentPageTextKept(documentName: String): String = context.getString(R.string.my_document_text_kept_in, documentName)
    override fun sleepTimerStarted(minutes: Int): String = context.getString(R.string.sleep_timer_started, minutes)
    override val webDavUntrustedCertificateTitle: String get() = context.getString(R.string.webdav_untrusted_certificate_title)
    override val webDavTrustCertificate: String get() = context.getString(R.string.webdav_trust_certificate)
    override val webDavWrongCredentials: String get() = context.getString(R.string.webdav_wrong_credentials)
    override val webDavNotAFolder: String get() = context.getString(R.string.webdav_not_a_folder)
    override val webDavCertificateChanged: String get() = context.getString(R.string.webdav_certificate_changed)
    override val webDavStorageFull: String get() = context.getString(R.string.webdav_storage_full)
    override val webDavHttpsRequired: String get() = context.getString(R.string.webdav_https_required)
    override val webDavUrlMissing: String get() = context.getString(R.string.sync_server_url_missing)
    override val iCloudDrive: String get() = context.getString(R.string.adapters_icloud_drive)
    override fun webDavUntrustedCertificateMessage(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String = context.getString(R.string.webdav_untrusted_certificate_message, host, subject, issuer, from, until, fingerprint)
    override fun webDavUntrustedCertificateMessageDevice(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String = context.getString(R.string.webdav_untrusted_certificate_message_device, host, subject, issuer, from, until, fingerprint)
    override val syncError: String get() = context.getString(R.string.sync_error)
    override val okay: String get() = context.getString(R.string.okay)
    override val cancel: String get() = context.getString(R.string.cancel)

    override fun databaseTitle(dbFileName: String): String = context.getString(when (dbFileName) {
        "bookmarks.sqlite3" -> R.string.db_bookmarks
        "readingplans.sqlite3" -> R.string.reading_plans_plural
        "workspaces.sqlite3" -> R.string.help_workspaces_title
        "repositories.sqlite3" -> R.string.db_repositories
        "settings.sqlite3" -> R.string.settings
        "mydocuments.sqlite3" -> R.string.my_documents_title
        "ai_settings.sqlite3" -> R.string.ai_settings_sync_title
        "progress.sqlite3" -> R.string.progress_sync_title
        else -> throw IllegalStateException("Unknown database file: $dbFileName")
    })
    override val share: String get() = context.getString(R.string.share)
    override val backupPhoneStorage: String get() = context.getString(R.string.backup_phone_storage)
    override val backupSaveToFiles: String get() = context.getString(R.string.backup_save_to_files)
    override val sendBackupFile: String get() = context.getString(R.string.send_backup_file)
    override val backupBackupTitle: String get() = context.getString(R.string.backup_backup_title)
    override val backupBackupMessage: String get() = context.getString(R.string.backup_backup_message)
    override val backupSuccess2: String get() = context.getString(R.string.backup_success2)
    override val pleaseWait: String get() = context.getString(R.string.please_wait)
    override val synchronizing: String get() = context.getString(R.string.synchronizing)
    override val notificationFinished: String get() = context.getString(R.string.notification_finished)
    override val downloadWaiting: String get() = context.getString(R.string.download_waiting)
    override val restoreBackupSections: String get() = context.getString(R.string.restore_backup_sections)
    override val backupModulesTitle: String get() = context.getString(R.string.backup_modules_title)
    override val backupModulesSuccess: String get() = context.getString(R.string.backup_modules_success)
    override val apkFile: String get() = context.getString(R.string.apk_file)
    override val backupApp2: String get() = context.getString(R.string.backup_app2)
    override val disablingSync: String get() = context.getString(R.string.disabling_sync)
    override val downloadingBackup: String get() = context.getString(R.string.downloading_backup)
    override val loadingBackup: String get() = context.getString(R.string.loading_backup)
    override val restoreUnsuccessfull: String get() = context.getString(R.string.restore_unsuccessfull)
    override val restoreSuccess: String get() = context.getString(R.string.restore_success)
    override val restore: String get() = context.getString(R.string.restore)
    override val import2: String get() = context.getString(R.string.import2)
    override val resetDatabaseSuccess: String get() = context.getString(R.string.reset_database_success)
    override val selectAll: String get() = context.getString(R.string.select_all)
    override val selectNone: String get() = context.getString(R.string.select_none)
    override fun backupEmailSubject2(name: String): String = context.getString(R.string.backup_email_subject_2, name)
    override fun backupEmailMessage2(name: String): String = context.getString(R.string.backup_email_message_2, name)
    override fun backupModulesEmailSubject2(name: String): String = context.getString(R.string.backup_modules_email_subject_2, name)
    override fun backupModulesEmailMessage2(name: String, modules: String): String = context.getString(R.string.backup_modules_email_message_2, name, modules)
    override fun backupModulesConflict(first: String, second: String, file: String): String =
        context.getString(R.string.backup_modules_conflict, first, second, file)
    override fun backupModulesConflictBook(name: String, version: String, folder: String): String =
        context.getString(R.string.backup_modules_conflict_book, name, version, folder)
    override fun backupFileInfo(version: Int, size: String): String = context.getString(R.string.backup_file_info, version, size)
    override fun backupFileInfoBeforeUpdate(version: Int, size: String): String =
        context.getString(R.string.backup_file_info_before_update, version, size)
    override fun bookmarksDbStats(firstLabel: String, labels: String, bookmarks: String): String = context.getString(R.string.bookmarks_db_stats, firstLabel, labels, bookmarks)
    override fun addonLabelCopyName(name: String): String = context.getString(R.string.addon_label_copy_name, name)
    override fun addonLabelWithModule(label: String, module: String): String = context.getString(R.string.addon_label_with_module, label, module)
    override fun addonReadOnly(module: String): String = context.getString(R.string.addon_read_only, module)
    override fun addonItemsSkipped(count: Int): String =
        context.resources.getQuantityString(R.plurals.addon_items_skipped, count, count)
    override val addonReadOnlyUnknown: String get() = context.getString(R.string.addon_read_only_unknown)
    override val addonLabelCopyFailed: String get() = context.getString(R.string.addon_label_copy_failed)
    override val exportedStudypadsSubject: String get() = context.getString(R.string.exported_studypads_subject)
    override fun exportedStudypadsMessage(appName: String): String = context.getString(R.string.exported_studypads_message, appName)
    override val sendExportFile: String get() = context.getString(R.string.send_export_file)
    override val exportDestinationTitle: String get() = context.getString(R.string.export_destination_title)
    override val exportDestinationMessage: String get() = context.getString(R.string.export_destination_message)
    override fun searchUnsupportedSyntax(syntax: String): String = context.getString(R.string.search_unsupported_syntax, syntax)
    override fun searchInvalidRegex(engineMessage: String): String = context.getString(R.string.search_invalid_regex, engineMessage)
    override val searchRegexTooManyWildcards: String get() = context.getString(R.string.search_regex_too_many_wildcards)
    override val searchRegexNestedRepetition: String get() = context.getString(R.string.search_regex_nested_repetition)
    override val searchRegexBusy: String get() = context.getString(R.string.search_regex_busy)
    override val memorizeWordVisibilityEntries: List<String> get() = context.resources.getStringArray(R.array.memorize_word_visibility_entries).toList()
    override val memorizeWordVisibilityValues: List<String> get() = context.resources.getStringArray(R.array.memorize_word_visibility_values).toList()
    override val cantChangeWholeVerse: String get() = context.getString(R.string.cant_change_wholeverse)
    override val wholeVerseTurnedOn: String get() = context.getString(R.string.whole_verse_turned_on)

    // --- I2 Stream B (reading) ---
    override val help: String get() = context.getString(R.string.help)
    override val helpMemorizeText: String get() = context.getString(R.string.help_memorize_text)
    override val helpReadMoreLink: String get() = context.getString(R.string.help_read_more_link)
    override val helpInUserGuide: String get() = context.getString(R.string.help_in_user_guide)
    override val verseTip: String get() = context.getString(R.string.verse_tip)
    override val helpBookmarksText: String get() = context.getString(R.string.help_bookmarks_text)
    override val watchTutorialVideoPlain: String get() = context.getString(R.string.watch_tutorial_video_plain)
    override val bookmarksAndMyNotesTitle: String get() = context.getString(R.string.bookmarks_and_mynotes_title)

    override val prefsNightModeDescriptionsSystemAutoManual: List<String> get() = context.resources.getStringArray(R.array.prefs_night_mode_descriptions_system_auto_manual).toList()
    override val prefsNightModeValuesSystemAutoManual: List<String> get() = context.resources.getStringArray(R.array.prefs_night_mode_values_system_auto_manual).toList()
    override val prefsNightModeDescriptionsSystemManual: List<String> get() = context.resources.getStringArray(R.array.prefs_night_mode_descriptions_system_manual).toList()
    override val prefsNightModeValuesSystemManual: List<String> get() = context.resources.getStringArray(R.array.prefs_night_mode_values_system_manual).toList()
    override val prefsBibleBookmarkModalActionNames: List<String> get() = context.resources.getStringArray(R.array.prefs_bible_bookmark_modal_action_names).toList()
    override val prefsBibleBookmarkModalActionIds: List<String> get() = context.resources.getStringArray(R.array.prefs_bible_bookmark_modal_action_ids).toList()
    override val prefsGenBookmarkModalActionNames: List<String> get() = context.resources.getStringArray(R.array.prefs_gen_bookmark_modal_action_names).toList()
    override val prefsGenBookmarkModalActionIds: List<String> get() = context.resources.getStringArray(R.array.prefs_gen_bookmark_modal_action_ids).toList()
    override val experimentalFeaturesNames: List<String> get() = context.resources.getStringArray(R.array.experimental_features_names).toList()
    override val experimentalFeaturesValues: List<String> get() = context.resources.getStringArray(R.array.experimental_features_values).toList()
    override val prefsToolbarButtonActionDescriptions: List<String> get() = context.resources.getStringArray(R.array.prefs_toolbar_button_action_descriptions).toList()
    override val prefsToolbarButtonActionValues: List<String> get() = context.resources.getStringArray(R.array.prefs_toolbar_button_action_values).toList()
    override val prefsBibleViewSwipeModeDescriptions: List<String> get() = context.resources.getStringArray(R.array.prefs_bible_view_swipe_mode_descriptions).toList()
    override val prefsBibleViewSwipeModeValues: List<String> get() = context.resources.getStringArray(R.array.prefs_bible_view_swipe_mode_values).toList()
    override val prefsInterfaceLocaleDescriptions: List<String> get() = context.resources.getStringArray(R.array.prefs_interface_locale_descriptions).toList()
    override val prefsInterfaceLocaleValues: List<String> get() = context.resources.getStringArray(R.array.prefs_interface_locale_values).toList()
    override val prefsNotesContentTypeEntries: List<String> get() = context.resources.getStringArray(R.array.prefs_notes_content_type_entries).toList()
    override val prefsNotesContentTypeValues: List<String> get() = context.resources.getStringArray(R.array.prefs_notes_content_type_values).toList()
    override val prefsDisplayColorModeNames: List<String> get() = context.resources.getStringArray(R.array.prefs_display_color_mode_names).toList()
    override val prefsDisplayColorModeValues: List<String> get() = context.resources.getStringArray(R.array.prefs_display_color_mode_values).toList()

    // dialog copy: B3b
    override val cloudReplaceConfirm: String get() = context.getString(R.string.cloud_replace_confirm)
    override val cloudJoinPlanTitle: String get() = context.getString(R.string.cloud_join_plan_title)
    override val cloudJoinPlanLead: String get() = context.getString(R.string.cloud_join_plan_lead)
    override val cloudJoinMerge: String get() = context.getString(R.string.cloud_join_merge)
    override val cloudJoinMergeDetail: String get() = context.getString(R.string.cloud_join_merge_detail)
    override val cloudJoinFetch: String get() = context.getString(R.string.cloud_join_fetch)
    override val cloudJoinFetchDetail: String get() = context.getString(R.string.cloud_join_fetch_detail)
    override val cloudJoinCreate: String get() = context.getString(R.string.cloud_join_create)
    override val cloudJoinCreateDetail: String get() = context.getString(R.string.cloud_join_create_detail)
    override val cloudJoinDisable: String get() = context.getString(R.string.cloud_join_disable)
    override val cloudJoinDisableDetail: String get() = context.getString(R.string.cloud_join_disable_detail)
    override fun cloudJoinUploadNote(contents: String): String = context.getString(R.string.cloud_join_upload_note, contents)
    override val cloudJoinConfirmTitle: String get() = context.getString(R.string.cloud_join_confirm_title)
    override val cloudJoinConfirmLead: String get() = context.getString(R.string.cloud_join_confirm_lead)
    override fun cloudJoinOutcomeMerge(contents: String): String = context.getString(R.string.cloud_join_outcome_merge, contents)
    override fun cloudJoinOutcomeFetch(contents: String): String = context.getString(R.string.cloud_join_outcome_fetch, contents)
    override fun cloudJoinOutcomeCreate(contents: String): String = context.getString(R.string.cloud_join_outcome_create, contents)
    override fun cloudJoinOutcomeDisable(contents: String): String = context.getString(R.string.cloud_join_outcome_disable, contents)
    override fun cloudJoinOutcomeUpload(contents: String): String = context.getString(R.string.cloud_join_outcome_upload, contents)
    override val cloudJoinWarning: String get() = context.getString(R.string.cloud_join_warning)
    override val cloudJoinNext: String get() = context.getString(R.string.cloud_join_next)
    override val cloudJoinBack: String get() = context.getString(R.string.cloud_join_back)
    override val cloudJoinStart: String get() = context.getString(R.string.cloud_join_start)
    override val cloudJoinReplace: String get() = context.getString(R.string.cloud_join_replace)
    override val signInFailedLead: String get() = context.getString(R.string.sign_in_failed_lead)
    override fun syncTooOldLead(contents: String): String = context.getString(R.string.sync_too_old_lead, contents)
    override val syncTooOldDetail: String get() = context.getString(R.string.sync_too_old_detail)
    override fun syncPatchGap(contents: String): String = context.getString(R.string.sync_patch_gap, contents)
    override fun syncUploadRefused(contents: String): String = context.getString(R.string.sync_upload_refused_report, contents)
    override fun syncMergeUndone(contents: String): String = context.getString(R.string.sync_merge_undone, contents)
    override fun syncMergeEditsKept(backup: String): String = context.getString(R.string.sync_merge_edits_kept, backup)
    override fun syncMergeOnlyEditsKept(contents: String, backup: String): String = context.getString(R.string.sync_merge_only_edits_kept, contents, backup)
    override fun syncMergeOriginalKept(contents: String, backup: String): String = context.getString(R.string.sync_merge_original_kept, contents, backup)
    override fun syncMergePatchGap(contents: String): String = context.getString(R.string.sync_merge_patch_gap, contents)
    override fun syncJoinWaits(contents: String): String = context.getString(R.string.sync_join_waits, contents)
    override fun syncMergeSkipGapLead(contents: String): String = context.getString(R.string.sync_merge_skip_gap_lead, contents)
    override val syncMergeSkipGapDetail: String get() = context.getString(R.string.sync_merge_skip_gap_detail)
    override val syncMergeSkipGap: String get() = context.getString(R.string.sync_merge_skip_gap)
    override fun syncFetchSkipGapLead(contents: String): String = context.getString(R.string.sync_fetch_skip_gap_lead, contents)
    override val syncFetchSkipGapDetail: String get() = context.getString(R.string.sync_fetch_skip_gap_detail)
    override val syncSkipGapNotNow: String get() = context.getString(R.string.sync_skip_gap_not_now)
    override val syncSkipGapConfirm: String get() = context.getString(R.string.sync_skip_gap_confirm)
    override fun backupReplaceLead(contents: String): String = context.getString(R.string.backup_replace_lead, contents)
    override val backupReplaceDetail: String get() = context.getString(R.string.backup_replace_detail)
    override val restoreSomeLeftOutLead: String get() = context.getString(R.string.restore_some_left_out_lead)
    override val restoreAllNewerLead: String get() = context.getString(R.string.restore_all_newer_lead)
    override val restoreNothingUsableLead: String get() = context.getString(R.string.restore_nothing_usable_lead)
    override fun restoreAllNewerDetail(sections: String): String = context.getString(R.string.restore_all_newer_detail, sections)
    override val storageFullTitle: String get() = context.getString(R.string.storage_full_title)
    override val storageFullMessage: String get() = context.getString(R.string.storage_full_message)
    override val chosenFileIncomplete: String get() = context.getString(R.string.chosen_file_incomplete)
    override val restoreFailedUnchanged: String get() = context.getString(R.string.restore_failed_unchanged)
    override fun restoreFailedSection(section: String): String = context.getString(R.string.restore_failed_section, section)
    override val restoreNotUndone: String get() = context.getString(R.string.restore_not_undone)
    override fun restoreNewerSections(sections: String): String = context.getString(R.string.restore_newer_sections, sections)
    override fun restoreDamagedSections(sections: String): String = context.getString(R.string.restore_damaged_sections, sections)
    override val restoreUnknownSection: String get() = context.getString(R.string.restore_unknown_section)
    override val restoreTheRest: String get() = context.getString(R.string.restore_the_rest)
    override fun resetDatabaseLead(name: String): String = context.getString(R.string.reset_database_lead, name)
    override val resetDatabaseDetail: String get() = context.getString(R.string.reset_database_detail)
    override val resetDatabaseButton: String get() = context.getString(R.string.reset_database_button)
    override val restoreAllLead: String get() = context.getString(R.string.restore_all_lead)
    override fun restoreOrImportLead(contents: String): String = context.getString(R.string.restore_or_import_lead, contents)
    override val restoreConsequence: String get() = context.getString(R.string.restore_consequence)
    override val importConsequence: String get() = context.getString(R.string.import_consequence)
    // end dialog copy: B3b
}
