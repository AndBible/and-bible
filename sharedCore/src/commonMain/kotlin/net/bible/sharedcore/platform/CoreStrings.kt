package net.bible.sharedcore.platform

/** Strings domain code needs. One member per resource; grows per batch (spec L1a section 3). */
interface CoreStrings {
    /** The BCP-47 tag of the language these strings resolve to; picks the caption language of tutorial video links. */
    val languageTag: String get() = "en"
    val documentSyncActivityTitle: String
    val documentSyncEnabled: String
    val documentSyncDisabled: String
    val documentSyncTransferRunning: String
    fun documentSyncStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress, documentLabel: String?): String
    fun documentSyncNotificationStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress): String
    /** Counts first while running; terminal states retain their localized status for the compact menu. */
    fun documentSyncCompactStatus(progress: net.bible.sharedcore.cloud.DocumentSyncProgress): String

    val errorReport: String // R.string.report_error
    val errorBackup: String // R.string.backup_and_restore
    val errorSkip: String // R.string.error_skip
    val debugTestError: String // R.string.debug_test_error
    val namelessTitle: String
    fun processingEpub(title: String): String
    fun creatingIndexFor(name: String): String
    // JSword progress texts (job and section names of document installs and downloads), see ProgressTexts
    fun installingBook(name: String): String // R.string.installing_book
    fun downloadingJob(name: String): String // R.string.downloading_job
    val downloadingFiles: String // R.string.downloading_files
    val installInitializing: String // R.string.install_initializing
    val installCopyingConfig: String // R.string.install_copying_config
    val progressDone: String // R.string.progress_done
    /** Resolves the stable sync category name; rejects unknown categories. */
    fun syncCategoryContents(category: String): String
    val syncIntroduction: String
    val syncAdapterUnavailable: String
    fun syncDriveIntroduction(discrete: Boolean): String
    fun syncAdapterSummary(adapter: String): String
    fun syncLastUpdated(time: String): String
    val syncWaitingForPass: String
    fun syncCloudInfo(megabytes: String): String
    val documentSyncNothing: String
    fun documentSyncUpload(count: Int): String
    fun documentSyncUploadSize(count: Int, size: String): String
    fun documentSyncDownload(count: Int): String
    fun documentSyncDownloadSize(count: Int, size: String): String
    val documentSyncWifiWaiting: String
    val storageSpaceWarning: String
    val errorDownloading: String
    val errorDownloadingConnection: String // R.string.error_downloading_connection
    val journalDescription: String
    val studypads: String
    val compareDescription: String
    val compareAbbreviation: String
    val memorizeDescription: String
    val memorizeAbbreviation: String
    val multiDescription: String
    val multiAbbreviation: String
    val myNotesDescription: String
    val myNotesAbbreviation: String
    fun httpStatusText(code: Int): String
    fun errorDownloadingStatus(url: String, statusText: String, code: Int): String
    val labelAll: String // R.string.all
    val installZipSuccessful: String // R.string.install_zip_successfull
    val installZipCanceled: String // R.string.install_zip_canceled
    val invalidModule: String // R.string.invalid_module
    val sqliteInvalidFile: String // R.string.sqlite_invalid_file
    fun moduleOpenFailed(names: String): String // R.string.module_open_failed: "Cannot open module: %s" (the module file names)
    val aiUnknownPrompt: String // R.string.ai_unknown_prompt
    val errorPageTooLarge: String // R.string.error_page_too_large
    fun workspaceNumber(n: Int): String // R.string.workspace_number
    val errorOccurred: String // R.string.error_occurred
    val errorNoContent: String // R.string.error_no_content
    fun errorKeyNotInDocument(key: String, initials: String): String // R.string.error_key_not_in_document2
    val verseShareAdvertise: String // R.string.verse_share_advertise, formatted with app_name_long
    fun somethingWithParenthesis(a: String, b: String): String // R.string.something_with_parenthesis: "%1$s (%2$s)"
    fun readingPlanDay(day: String): String // R.string.rdg_plan_day: "Day %s"
    val sortByAlphabetical: String // R.string.sort_by_alphabetical
    val sortByBibleBook: String // R.string.sort_by_bible_book
    fun documentNotInstalled(initials: String): String // R.string.document_not_installed: "Please download '%s'"
    val noIndexedBibleWithStrongsRef: String // R.string.no_indexed_bible_with_strongs_ref
    val wordNotFoundInDictionaries: String // R.string.word_not_found_in_dictionaries
    val speakNoBooksAvailable: String // R.string.speak_no_books_available
    val speakGeneralError: String // R.string.speak_general_error
    val verseRangeModeDisabled: String // R.string.verse_range_mode_disabled
    val rewind: String // R.string.rewind
    val forward: String // R.string.forward
    val pause: String // R.string.pause
    val stop: String // R.string.stop
    val speakStatusStopped: String // R.string.speak_status_stopped
    val aiDocumentsName: String // R.string.ai_documents_name
    val knowledgeGraphDocumentName: String // R.string.knowledge_graph_document_name
    val knowledgeGraphDescription: String // R.string.knowledge_graph_description
    val knowledgeGraphMap: String // R.string.knowledge_graph_map
    val knowledgeGraphTimeline: String // R.string.knowledge_graph_timeline
    val knowledgeGraphTree: String // R.string.knowledge_graph_tree
    fun knowledgeGraphViewOf(view: String, subject: String): String // R.string.knowledge_graph_view_of
    val aiDocumentsDescription: String // R.string.ai_documents_description
    val unsavedPagesName: String // R.string.unsaved_pages_name
    fun myDocumentPageTextKept(documentName: String): String // R.string.my_document_text_kept_in
    val studyPadEntryNotAdded: String // R.string.study_pad_entry_not_added
    fun sleepTimerStarted(minutes: Int): String // R.string.sleep_timer_started
    val webDavUntrustedCertificateTitle: String
    val webDavTrustCertificate: String
    val webDavWrongCredentials: String
    val webDavNotAFolder: String
    val webDavCertificateChanged: String
    val webDavStorageFull: String
    val webDavHttpsRequired: String
    val webDavUrlMissing: String
    val iCloudDrive: String
    fun webDavUntrustedCertificateMessage(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String
    /** H2: device-neutral wording of [webDavUntrustedCertificateMessage] for iOS ("this device" instead of "Android"). */
    fun webDavUntrustedCertificateMessageDevice(host: String, subject: String, issuer: String, from: String, until: String, fingerprint: String): String
    val syncError: String
    val okay: String
    val cancel: String

    fun databaseTitle(dbFileName: String): String
    val share: String
    val backupPhoneStorage: String
    val backupSaveToFiles: String
    val sendBackupFile: String
    val backupBackupTitle: String
    val backupBackupMessage: String
    val backupSuccess2: String
    val pleaseWait: String
    /** R.string.synchronizing: the activity-center row shown while a cloud sync runs. */
    val synchronizing: String
    /** R.string.notification_finished: body of the native notification for a long background job that finished (#4012). */
    val notificationFinished: String
    val downloadWaiting: String
    val restoreBackupSections: String
    val backupModulesTitle: String
    val backupModulesSuccess: String
    val apkFile: String
    val backupApp2: String
    val disablingSync: String
    val downloadingBackup: String
    val loadingBackup: String
    val restoreUnsuccessfull: String
    val restoreSuccess: String
    val restore: String
    val import2: String
    val resetDatabaseSuccess: String
    val selectAll: String
    val selectNone: String
    fun backupEmailSubject2(name: String): String
    fun backupEmailMessage2(name: String): String
    fun backupModulesEmailSubject2(name: String): String
    fun backupModulesEmailMessage2(name: String, modules: String): String
    fun backupModulesConflict(first: String, second: String, file: String): String // R.string.backup_modules_conflict
    fun backupModulesConflictBook(name: String, version: String, folder: String): String // R.string.backup_modules_conflict_book
    fun backupFileInfo(version: Int, size: String): String
    fun backupFileInfoBeforeUpdate(version: Int, size: String): String // R.string.backup_file_info_before_update
    fun bookmarksDbStats(firstLabel: String, labels: String, bookmarks: String): String // R.string.bookmarks_db_stats
    /** The name of the user's copy of an add-on collection label [name] when [name] is taken. */
    fun addonLabelCopyName(name: String): String
    /** An add-on collection label shown with the module it comes from, e.g. "Comfort · Memory verses". */
    fun addonLabelWithModule(label: String, module: String): String
    /** The toast for a refused write to add-on collection content of [module]. */
    fun addonReadOnly(module: String): String
    /** After an import: [count] add-on collection items were not imported. */
    fun addonItemsSkipped(count: Int): String
    /** Toast for a refused write when the owning add-on module is unknown. */
    val addonReadOnlyUnknown: String
    /** Toast when "Copy to my labels" failed. */
    val addonLabelCopyFailed: String
    val exportedStudypadsSubject: String // R.string.exported_studypads_subject
    fun exportedStudypadsMessage(appName: String): String // R.string.exported_studypads_message
    val sendExportFile: String // R.string.send_export_file
    val exportDestinationTitle: String // R.string.export_destination_title
    val exportDestinationMessage: String // R.string.export_destination_message
    fun searchUnsupportedSyntax(syntax: String): String // R.string.search_unsupported_syntax
    fun searchInvalidRegex(engineMessage: String): String // R.string.search_invalid_regex
    val searchRegexTooManyWildcards: String // R.string.search_regex_too_many_wildcards
    val searchRegexNestedRepetition: String // R.string.search_regex_nested_repetition
    val searchRegexBusy: String // R.string.search_regex_busy
    val memorizeWordVisibilityEntries: List<String> // R.array.memorize_word_visibility_entries
    val memorizeWordVisibilityValues: List<String> // R.array.memorize_word_visibility_values
    val cantChangeWholeVerse: String // R.string.cant_change_wholeverse
    val wholeVerseTurnedOn: String // R.string.whole_verse_turned_on

    // --- I2 Stream B (reading) ---
    val help: String // R.string.help
    val helpMemorizeText: String // R.string.help_memorize_text
    val helpReadMoreLink: String // R.string.help_read_more_link
    val helpInUserGuide: String // R.string.help_in_user_guide
    val verseTip: String // R.string.verse_tip
    val helpBookmarksText: String // R.string.help_bookmarks_text
    val watchTutorialVideoPlain: String // R.string.watch_tutorial_video_plain
    val bookmarksAndMyNotesTitle: String // R.string.bookmarks_and_mynotes_title

    val prefsNightModeDescriptionsSystemAutoManual: List<String> // R.array.prefs_night_mode_descriptions_system_auto_manual
    val prefsNightModeValuesSystemAutoManual: List<String> // R.array.prefs_night_mode_values_system_auto_manual
    val prefsNightModeDescriptionsSystemManual: List<String> // R.array.prefs_night_mode_descriptions_system_manual
    val prefsNightModeValuesSystemManual: List<String> // R.array.prefs_night_mode_values_system_manual
    val prefsBibleBookmarkModalActionNames: List<String> // R.array.prefs_bible_bookmark_modal_action_names
    val prefsBibleBookmarkModalActionIds: List<String> // R.array.prefs_bible_bookmark_modal_action_ids
    val prefsGenBookmarkModalActionNames: List<String> // R.array.prefs_gen_bookmark_modal_action_names
    val prefsGenBookmarkModalActionIds: List<String> // R.array.prefs_gen_bookmark_modal_action_ids
    val experimentalFeaturesNames: List<String> // R.array.experimental_features_names
    val experimentalFeaturesValues: List<String> // R.array.experimental_features_values
    val prefsToolbarButtonActionDescriptions: List<String> // R.array.prefs_toolbar_button_action_descriptions
    val prefsToolbarButtonActionValues: List<String> // R.array.prefs_toolbar_button_action_values
    val prefsBibleViewSwipeModeDescriptions: List<String> // R.array.prefs_bible_view_swipe_mode_descriptions
    val prefsBibleViewSwipeModeValues: List<String> // R.array.prefs_bible_view_swipe_mode_values
    val prefsInterfaceLocaleDescriptions: List<String> // R.array.prefs_interface_locale_descriptions
    val prefsInterfaceLocaleValues: List<String> // R.array.prefs_interface_locale_values
    val prefsNotesContentTypeEntries: List<String> // R.array.prefs_notes_content_type_entries
    val prefsNotesContentTypeValues: List<String> // R.array.prefs_notes_content_type_values
    val prefsDisplayColorModeNames: List<String> // R.array.prefs_display_color_mode_names
    val prefsDisplayColorModeValues: List<String> // R.array.prefs_display_color_mode_values

    // dialog copy: B3b
    val cloudReplaceConfirm: String
    val cloudJoinPlanTitle: String
    val cloudJoinPlanLead: String
    val cloudJoinMerge: String
    val cloudJoinMergeDetail: String
    val cloudJoinFetch: String
    val cloudJoinFetchDetail: String
    val cloudJoinCreate: String
    val cloudJoinCreateDetail: String
    val cloudJoinDisable: String
    val cloudJoinDisableDetail: String
    fun cloudJoinUploadNote(contents: String): String
    val cloudJoinConfirmTitle: String
    val cloudJoinConfirmLead: String
    fun cloudJoinOutcomeMerge(contents: String): String
    fun cloudJoinOutcomeFetch(contents: String): String
    fun cloudJoinOutcomeCreate(contents: String): String
    fun cloudJoinOutcomeDisable(contents: String): String
    fun cloudJoinOutcomeUpload(contents: String): String
    val cloudJoinWarning: String
    val cloudJoinNext: String
    val cloudJoinBack: String
    val cloudJoinStart: String
    val cloudJoinReplace: String
    val signInFailedLead: String
    fun syncTooOldLead(contents: String): String
    val syncTooOldDetail: String
    /** A persistent patch gap holds back another device's changes to [contents] (#4294). */
    fun syncPatchGap(contents: String): String
    /** The server refused this device's patch upload of [contents] in several passes in a row (#4294 follow-up). */
    fun syncUploadRefused(contents: String): String
    /** An interrupted cloud merge of [contents] was undone at the next opening of the databases (#4480). */
    fun syncMergeUndone(contents: String): String
    /** Follows [syncMergeUndone] when edits made meanwhile were set aside in the automatic backup [backup]. */
    fun syncMergeEditsKept(backup: String): String
    fun syncMergeOnlyEditsKept(contents: String, backup: String): String
    /** The data of [contents] stayed as it was; what it was before an interrupted merge is in the automatic backup [backup]. */
    fun syncMergeOriginalKept(contents: String, backup: String): String
    fun syncMergePatchGap(contents: String): String
    /**
     * An automatic pass leaves [contents] unjoined because its cloud folder is missing or has no initial file yet
     * (#4075): shown once per incident; Sync now asks what to do.
     */
    fun syncJoinWaits(contents: String): String
    /** A merge met a patch gap (#4294): skip the missing changes and merge, or cancel (the device's data is unchanged). */
    fun syncMergeSkipGapLead(contents: String): String
    val syncMergeSkipGapDetail: String
    val syncMergeSkipGap: String
    /** A fetch join ended in a patch gap (#4294): skip the missing changes now, or not now? */
    fun syncFetchSkipGapLead(contents: String): String
    val syncFetchSkipGapDetail: String
    val syncSkipGapConfirm: String
    val syncSkipGapNotNow: String
    fun backupReplaceLead(contents: String): String
    val backupReplaceDetail: String
    val restoreSomeLeftOutLead: String
    val restoreAllNewerLead: String
    val restoreNothingUsableLead: String
    fun restoreAllNewerDetail(sections: String): String // R.string.restore_all_newer_detail
    val restoreFailedUnchanged: String // R.string.restore_failed_unchanged
    fun restoreFailedSection(section: String): String // R.string.restore_failed_section
    val restoreNotUndone: String // R.string.restore_not_undone
    val storageFullTitle: String // R.string.storage_full_title
    val storageFullMessage: String // R.string.storage_full_message
    val chosenFileIncomplete: String // R.string.chosen_file_incomplete
    fun restoreNewerSections(sections: String): String // R.string.restore_newer_sections
    fun restoreDamagedSections(sections: String): String // R.string.restore_damaged_sections
    val restoreUnknownSection: String
    val restoreTheRest: String
    fun resetDatabaseLead(name: String): String
    val resetDatabaseDetail: String
    val resetDatabaseButton: String
    val restoreAllLead: String
    fun restoreOrImportLead(contents: String): String
    val restoreConsequence: String
    val importConsequence: String
    // end dialog copy: B3b
}
