package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.RoborazziComposeFontScaleOption
import com.github.takahirom.roborazzi.RoborazziComposeSizeOption
import net.bible.android.TEST_SDK
import net.bible.sharedcore.navigation.DocArrangement
import net.bible.sharedcore.navigation.DocCategory
import net.bible.sharedcore.navigation.DocGroup
import net.bible.sharedcore.navigation.DocGroupBy
import net.bible.sharedcore.navigation.DocInstallStatus
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedcore.navigation.DocSortKey
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.DocumentSelectionDialog
import net.bible.sharedcore.navigation.DownloadExtra
import net.bible.sharedcore.navigation.LangOption
import net.bible.sharedcore.navigation.attachAddons
import net.bible.sharedcore.navigation.defaultArrangement
import net.bible.sharedcore.navigation.groupDocuments
import net.bible.sharedui.navigation.DocumentSelectionScreen
import net.bible.sharedui.strings.LocalStrings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class DocumentSelectionGoldenTest {
    private val english = LangOption("en", "English", "en")
    private val greek = LangOption("grc", "Greek", "grc")

    private val rows = listOf(
        DocRow(
            docId = "KJV", osisId = "KJV", abbreviation = "KJV", name = "King James Version",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = true, installSizeMb = 4.2,
        ),
        DocRow(
            docId = "MHC", osisId = "MHC", abbreviation = "MHC", name = "Matthew Henry Commentary",
            language = english, repository = "CrossWire", category = DocCategory.COMMENTARY,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 12.5,
        ),
        DocRow(
            docId = "StrongsGreek", osisId = "StrongsGreek", abbreviation = "Strong", name = "Strong's Greek Dictionary",
            language = greek, repository = "CrossWire", category = DocCategory.DICTIONARY,
            installStatus = DocInstallStatus.UPGRADE_AVAILABLE, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = true, installSizeMb = 1.1,
        ),
        DocRow(
            docId = "ESV2011", osisId = "ESV2011", abbreviation = "ESV", name = "English Standard Version",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = true,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 3.8,
        ),
        DocRow(
            docId = "NIV", osisId = "NIV", abbreviation = "NIV", name = "New International Version",
            language = english, repository = "Locked", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = true, enciphered = true, canDelete = true, installSizeMb = 4.0,
        ),
    )

    /**
     * Round 17e-1 final-review fix (I1): a DocCategory.OTHER row, so [chooseDocument_grouped]
     * actually exercises the "uncategorized" header branch. Real-world equivalents are CrossWire's
     * DAILY_DEVOTIONS/GLOSSARY/QUESTIONABLE/ESSAYS/IMAGES documents, which DocCategoryMapping maps
     * to OTHER — grouping by TYPE on a real download list shows this header for that whole bucket.
     */
    private val otherCategoryRow = DocRow(
        docId = "DailyDevo", osisId = "DailyDevo", abbreviation = "Devo", name = "Daily Devotions",
        language = english, repository = "CrossWire", category = DocCategory.OTHER,
        installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
        badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 0.5,
    )

    private val languages = listOf(english, greek)

    private val typeFilters = listOf(
        DocTypeFilter.ALL to "All types",
        DocTypeFilter.BIBLE to "Bibles",
        DocTypeFilter.COMMENTARY to "Commentaries",
        DocTypeFilter.DICTIONARY to "Dictionaries",
        DocTypeFilter.GENERAL_BOOK to "General books",
        DocTypeFilter.MAPS to "Maps",
        DocTypeFilter.ADDON to "Add-ons",
    )

    private val resultCount = "5 documents"

    /**
     * Download-mode fixture: install sizes on every row, a variety of install states including
     * a NOT_INSTALLED row (renders the download affordance) and a BEING_INSTALLED row
     * (determinate progress bar + cancel, and one that waits for its turn, at [downloadInstallingRows]).
     */
    private val downloadRows = listOf(
        DocRow(
            docId = "ESV2011", osisId = "ESV2011", abbreviation = "ESV", name = "English Standard Version",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = true,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 3.8,
        ),
        DocRow(
            docId = "NET", osisId = "NET", abbreviation = "NET", name = "New English Translation",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 5.6,
        ),
        DocRow(
            docId = "KJV", osisId = "KJV", abbreviation = "KJV", name = "King James Version",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = true, installSizeMb = 4.2,
        ),
        DocRow(
            docId = "MHC", osisId = "MHC", abbreviation = "MHC", name = "Matthew Henry Commentary",
            language = english, repository = "CrossWire", category = DocCategory.COMMENTARY,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 12.5,
        ),
        DocRow(
            docId = "StrongsGreek", osisId = "StrongsGreek", abbreviation = "Strong", name = "Strong's Greek Dictionary",
            language = greek, repository = "CrossWire", category = DocCategory.DICTIONARY,
            installStatus = DocInstallStatus.UPGRADE_AVAILABLE, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = true, installSizeMb = 1.1,
        ),
        DocRow(
            docId = "Josephus", osisId = "Josephus", abbreviation = "Jos", name = "Works of Josephus",
            language = english, repository = "CrossWire", category = DocCategory.GENERAL_BOOK,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 8.9,
        ),
        DocRow(
            docId = "Maps", osisId = "Maps", abbreviation = "Maps", name = "Bible Maps",
            language = english, repository = "CrossWire", category = DocCategory.MAPS,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 22.3,
        ),
    )

    /** Same as [downloadRows] but with the first NOT_INSTALLED row switched to a mid-download state. */
    private val downloadInstallingRows = downloadRows.mapIndexed { index, row ->
        when (index) {
            0 -> row.copy(installStatus = DocInstallStatus.BEING_INSTALLED, percentDone = 45)
            1 -> row.copy(installStatus = DocInstallStatus.BEING_INSTALLED, waiting = true)
            else -> row
        }
    }

    private val downloadResultCount = "7 documents"

    /**
     * Round 8b: the marker slot beside the leading icon. Three rows -- recommended-only,
     * bad-only, and both markers on the same row -- all NOT_INSTALLED in download mode.
     */
    private val markerRows = listOf(
        DocRow(
            docId = "REC", osisId = "REC", abbreviation = "REC", name = "English Standard Version",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = true,
            badWarn = false, locked = false, enciphered = false, canDelete = false, installSizeMb = 3.8,
        ),
        DocRow(
            docId = "BAD", osisId = "BAD", abbreviation = "BAD", name = "Suspect Bible Edition",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = false,
            badWarn = true, locked = false, enciphered = false, canDelete = false, installSizeMb = 4.1,
        ),
        DocRow(
            docId = "BOTH", osisId = "BOTH", abbreviation = "BOTH", name = "Recommended But Flagged",
            language = english, repository = "CrossWire", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, percentDone = 0, recommended = true,
            badWarn = true, locked = false, enciphered = false, canDelete = false, installSizeMb = 2.9,
        ),
    )

    @Composable
    private fun screen(
        loading: Boolean = false,
        displayed: List<DocRow> = rows,
        groupBy: DocGroupBy = DocGroupBy.NONE,
        count: String = resultCount,
        selectionMode: Boolean = false,
        selectedIds: Set<String> = emptySet(),
        deleteVisible: Boolean = false,
        unlockVisible: Boolean = false,
        downloadMode: Boolean = false,
        isRefreshing: Boolean = false,
        selectedLanguage: LangOption? = null,
        selectedTypeFilter: DocTypeFilter = DocTypeFilter.ALL,
        query: String = "",
        searchModeActive: Boolean = false,
        dialog: DocumentSelectionDialog = DocumentSelectionDialog.None,
        failedRepositories: List<String> = emptyList(),
    ) = DocumentSelectionScreen(
        title = if (downloadMode) "Download documents" else "Documents",
        downloadMode = downloadMode,
        loading = loading,
        isRefreshing = isRefreshing,
        onRefresh = if (downloadMode) ({}) else null,
        grouped = groupDocuments(displayed, groupBy),
        languages = languages,
        selectedLanguage = selectedLanguage,
        typeFilters = typeFilters,
        selectedTypeFilter = selectedTypeFilter,
        query = query,
        resultCount = count,
        selectionMode = selectionMode,
        selectedIds = selectedIds,
        error = null,
        dialog = dialog,
        topBarActions = {},
        onQueryChange = {},
        searchModeActive = searchModeActive,
        onOpenSearch = {},
        onCloseSearch = {},
        onLanguageChange = {},
        onTypeFilterChange = {},
        arrangement = defaultArrangement(DocSortKey.entries.toSet()).copy(groupBy = groupBy),
        groupKeys = DocGroupBy.entries.toList(),
        repositories = emptyList(),
        rememberArrangement = false,
        arrangementIsDefault = groupBy == DocGroupBy.NONE,
        onMoveSort = { _, _ -> },
        onToggleSortDirection = {},
        onGroupByChange = {},
        onRepositoryChange = {},
        onRememberChange = {},
        onResetArrangement = {},
        onRowClick = {},
        onRowLongClick = {},
        onDownload = {},
        onCancel = {},
        onSelectionAbout = {},
        onSelectionDelete = {},
        onSelectionDeleteIndex = {},
        onSelectionUnlock = {},
        unlockVisible = unlockVisible,
        deleteVisible = deleteVisible,
        onDismissError = {},
        onConfirmDialog = {},
        onDownloadExtraChange = {},
        onDismissDialog = {},
        onConfirmProceed = {},
        onDismissProceed = {},
        onNavigateUp = {},
        onExitSelection = {},
        failedRepositories = failedRepositories,
    )

    @Test fun chooseDocument_populated() {
        captureMatrix("ChooseDocument", "populated") { screen() }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun chooseDocument_populated_rtl() {
        captureRtl("ChooseDocument", "populated") { screen() }
    }

    @Test fun chooseDocument_selection() {
        captureGolden("ChooseDocument", "selection", EDGE_MODE) {
            screen(
                selectionMode = true,
                selectedIds = setOf(rows.first().docId),
                deleteVisible = true,
                unlockVisible = false,
            )
        }
    }

    // Search-mode top app bar: non-empty query (so the clear/close action icon is visible),
    // displayed pre-filtered to what that query would actually match.
    @Test fun chooseDocument_searchMode() {
        captureMatrix("ChooseDocument", "searchMode") {
            screen(
                displayed = rows.filter { it.name.contains("King") },
                count = "1 document",
                query = "King",
                searchModeActive = true,
            )
        }
    }

    @Test fun chooseDocument_empty() {
        captureGolden("ChooseDocument", "empty", EDGE_MODE) {
            screen(displayed = emptyList(), count = "0 documents")
        }
    }

    @Test fun chooseDocument_loading() {
        captureGolden("ChooseDocument", "loading", EDGE_MODE) {
            screen(loading = true, displayed = emptyList())
        }
    }

    /**
     * Grouped by TYPE over a fixture holding three categories (BIBLE, COMMENTARY, OTHER): guards
     * the sticky header rendering added in round 17e-1 — three distinct headers, rows filed under
     * the right one, an opaque header background rather than one that lets scrolled-under row text
     * show through, and (final-review fix I1) the OTHER category's header reading "Other" rather
     * than the misleading "All". `heightDp = 1024` keeps all three headers and their rows in frame.
     */
    @Test fun chooseDocument_grouped() {
        captureGolden("ChooseDocument", "grouped", EDGE_MODE, heightDp = 1024) {
            screen(
                displayed = rows.filter { it.category == DocCategory.BIBLE || it.category == DocCategory.COMMENTARY } +
                    otherCategoryRow,
                groupBy = DocGroupBy.TYPE,
                count = "5 documents",
            )
        }
    }

    /** #4408: the line that names the repositories that could not be updated. */
    @Test fun download_failedRepositories() {
        captureMatrix("Download", "failedRepositories") {
            screen(
                downloadMode = true, displayed = downloadRows, count = downloadResultCount,
                failedRepositories = listOf("CrossWire", "Lockman (CrossWire)"),
            )
        }
    }

    @Test fun download_failedRepository() {
        captureGolden("Download", "failedRepository", EDGE_MODE) {
            screen(
                downloadMode = true, displayed = downloadRows, count = downloadResultCount,
                failedRepositories = listOf("IBT"),
            )
        }
    }

    /** Nothing could be loaded: every name wraps on the narrow phone, above an empty list. */
    @Test fun download_allRepositoriesFailed() {
        captureGolden("Download", "allRepositoriesFailed", EDGE_MODE) {
            screen(downloadMode = true, displayed = emptyList(), count = "0 documents", failedRepositories = allRepositories)
        }
    }

    /** #4408: a wide window, where the action stays beside the text. */
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    @Test fun download_failedRepositoriesWide() {
        val size = listOf(RoborazziComposeSizeOption(900, 600))
        val content: @Composable () -> Unit = {
            screen(
                downloadMode = true, displayed = downloadRows, count = downloadResultCount,
                failedRepositories = listOf("CrossWire", "Lockman (CrossWire)"),
            )
        }
        ALL_MODES.forEach { captureGolden("Download", "failedRepositoriesWide", it, captureOptions = size, content = content) }
        auditMono("Download", "failedRepositoriesWide", 0, size, content)
    }

    private val allRepositories = listOf(
        "AndBible", "AndBible Beta", "AndBible Extra", "CrossWire", "Crosswire Beta", "IBT", "Lockman (CrossWire)",
        "STEP Bible (Tyndale)", "Wycliffe (CrossWire)", "eBible",
    )

    @Test fun download_populated() {
        captureMatrix("Download", "populated") {
            screen(downloadMode = true, displayed = downloadRows, count = downloadResultCount)
        }
    }

    /**
     * Long language name + long type label: the chips must ellipsize and the result count must
     * stay fully visible. The inverse (a trailing weighted Spacer clipping the count) is the
     * layout trap this asserts against.
     */
    @Test fun download_filtersLongLanguageName() {
        captureGolden("Download", "filtersLongLanguageName", EDGE_MODE) {
            screen(
                downloadMode = true,
                displayed = downloadRows,
                count = downloadResultCount,
                selectedLanguage = LangOption("pt-BR", "Portuguese (Brazil)", "pt"),
            )
        }
    }

    /**
     * A non-ALL type selected: the type chip's leading icon is now a real category icon
     * (TypeFilterIcon's non-null branch), not the empty ALL slot. Guards against the icon being
     * sized for the sheet's ListItem (24dp) instead of the chip (AssistChipDefaults.IconSize,
     * 18dp) — nothing else in this suite ever selects a non-ALL type, so without this test the
     * chip-vs-sheet icon-size mismatch was invisible to every check that ran.
     */
    @Test fun download_selectedType() {
        captureGolden("Download", "selectedType", EDGE_MODE) {
            screen(
                downloadMode = true,
                displayed = downloadRows,
                count = downloadResultCount,
                selectedTypeFilter = DocTypeFilter.MAPS,
            )
        }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun download_populated_rtl() {
        captureRtl("Download", "populated") {
            screen(downloadMode = true, displayed = downloadRows, count = downloadResultCount)
        }
    }

    @Test fun download_installing() {
        captureGolden("Download", "installing", EDGE_MODE) {
            screen(downloadMode = true, displayed = downloadInstallingRows, count = downloadResultCount)
        }
    }

    @Test fun download_refreshing() {
        captureGolden("Download", "refreshing", EDGE_MODE) {
            screen(downloadMode = true, displayed = downloadRows, count = downloadResultCount, isRefreshing = true)
        }
    }

    /** Round 8b: the marker slot beside the leading icon. `recommended` was only ever incidental
     *  inside `download_populated`, and `badWarn` had never been captured at all because nothing
     *  rendered it. */
    @Test fun download_markers() {
        captureMatrix("Download", "markers") {
            screen(downloadMode = true, displayed = markerRows, count = "3 documents")
        }
    }

    /** Pins the star's ABSENCE in selection mode -- the reported defect was the star landing on the
     *  checkbox, so this is the golden that would catch a regression of that fix. The bad-document
     *  marker must still be visible here. */
    @Test fun download_markersSelection() {
        captureGolden("Download", "markersSelection", EDGE_MODE) {
            screen(
                downloadMode = true,
                displayed = markerRows,
                count = "3 documents",
                selectionMode = true,
                selectedIds = setOf("REC", "BAD"),
                deleteVisible = false,
            )
        }
    }

    /**
     * Strong's add-on sub-rows (#3576), attached by the production rule: not installed, downloading, installed under
     * an installed Bible, and one add-on under the same Bible of two repositories (its docId is twice in the list).
     */
    private val strongsRows: List<DocRow> = run {
        fun bible(abbreviation: String, name: String, repository: String, status: DocInstallStatus) = DocRow(
            docId = "$repository--$abbreviation", osisId = abbreviation, abbreviation = abbreviation, name = name,
            language = english, repository = repository, category = DocCategory.BIBLE,
            installStatus = status, percentDone = 0, recommended = false,
            badWarn = false, locked = false, enciphered = false, canDelete = status == DocInstallStatus.INSTALLED,
            installSizeMb = 4.2, initials = abbreviation,
        )
        fun addon(target: String, size: Double, status: DocInstallStatus) =
            bible("${target}Strongs", "Numbers for $target", "AndBible", status).copy(
                category = DocCategory.AND_BIBLE, installSizeMb = size, addonFor = target, percentDone = 45,
            )
        val bibles = listOf(
            bible("ORB", "Orchard Bible", "AndBible", DocInstallStatus.NOT_INSTALLED),
            bible("RVB", "Riverside Bible", "AndBible", DocInstallStatus.NOT_INSTALLED),
            bible("HTB", "Hilltop Bible", "AndBible", DocInstallStatus.INSTALLED),
            bible("MDB", "Meadow Bible", "eBible", DocInstallStatus.NOT_INSTALLED),
            bible("MDB", "Meadow Bible", "CrossWire", DocInstallStatus.NOT_INSTALLED),
        )
        attachAddons(
            bibles,
            bibles + listOf(
                addon("ORB", 2.0, DocInstallStatus.NOT_INSTALLED),
                addon("RVB", 1.8, DocInstallStatus.BEING_INSTALLED),
                addon("HTB", 2.3, DocInstallStatus.INSTALLED),
                addon("MDB", 1.6, DocInstallStatus.NOT_INSTALLED),
            ),
        )
    }

    @Test fun download_strongsAddon() {
        captureMatrix("Download", "strongsAddon", heightDp = 1024) {
            screen(downloadMode = true, displayed = strongsRows, count = "5 documents")
        }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun download_strongsAddon_rtl() {
        captureRtl("Download", "strongsAddon", heightDp = 1024) {
            screen(downloadMode = true, displayed = strongsRows, count = "5 documents")
        }
    }

    /** The first add-on waits for its Bible, which is being downloaded; the second one is being downloaded itself. */
    @Test fun download_strongsAddonWaiting() {
        captureMatrix("Download", "strongsAddonWaiting") {
            screen(
                downloadMode = true, count = "5 documents",
                displayed = strongsRows.map {
                    when (it.docId) {
                        "AndBible--ORB" -> it.copy(installStatus = DocInstallStatus.BEING_INSTALLED, percentDone = 45)
                        "AndBible--ORBStrongs" -> it.copy(installStatus = DocInstallStatus.BEING_INSTALLED, percentDone = 0, waiting = true)
                        else -> it
                    }
                },
            )
        }
    }

    @Test fun download_strongsAddonSelection() {
        captureGolden("Download", "strongsAddonSelection", EDGE_MODE, heightDp = 1024) {
            screen(
                downloadMode = true, displayed = strongsRows, count = "5 documents",
                selectionMode = true, selectedIds = setOf("AndBible--HTBStrongs", "AndBible--ORB"), deleteVisible = true,
            )
        }
    }

    /** Choose Document (#3576): the installed add-on under its Bible, beside a Bible without one. */
    private val chosenStrongsRows: List<DocRow> = run {
        val bible = strongsRows.single { it.initials == "HTB" }
        val addon = strongsRows.single { it.initials == "HTBStrongs" }.copy(parentDocId = null)
        val other = bible.copy(docId = "ORB", initials = "ORB", abbreviation = "ORB", name = "Orchard Bible")
        attachAddons(listOf(bible, other), listOf(bible, other, addon))
    }

    @Test fun chooseDocument_strongsAddon() {
        captureMatrix("ChooseDocument", "strongsAddon") { screen(displayed = chosenStrongsRows, count = "2 documents") }
    }

    @Test fun chooseDocument_strongsAddonSelection() {
        captureGolden("ChooseDocument", "strongsAddonSelection", EDGE_MODE) {
            screen(
                displayed = chosenStrongsRows, count = "2 documents",
                selectionMode = true, selectedIds = setOf("AndBible--HTBStrongs"), deleteVisible = true,
            )
        }
    }

    /** Deleting a Bible names the add-on that goes with it (#3576). */
    @Test fun chooseDocument_confirmDeleteStrongs() = captureMatrix("ChooseDocument", "confirmDeleteStrongs") {
        screen(
            displayed = chosenStrongsRows, count = "2 documents",
            dialog = DocumentSelectionDialog.ConfirmDelete(
                LocalStrings.current.deleteDocumentsConfirmation + "\n\nHilltop Bible\nStrong's numbers for Hilltop Bible",
            ),
        )
    }

    /** Two different add-ons of one Bible name themselves; the other sub-rows do not (#3576). */
    @Test fun download_strongsAddonSeveral() = captureGolden("Download", "strongsAddonSeveral", EDGE_MODE) {
        val bible = strongsRows.first { it.parentDocId == null }
        val addon = strongsRows.first { it.parentDocId != null }.copy(parentDocId = null)
        val other = addon.copy(docId = "AndBible--ORBNumbers", initials = "ORBNumbers", abbreviation = "ORBNumbers", installSizeMb = 1.1)
        screen(downloadMode = true, displayed = attachAddons(listOf(bible), listOf(bible, addon, other)), count = "1 documents")
    }

    /** The question for Strong's numbers whose Bible is not installed (#3576), with the reason under it. */
    @Test fun download_confirmStrongsNeedsBible() = captureMatrix("Download", "confirmStrongsNeedsBible") {
        screen(
            downloadMode = true, displayed = strongsRows, count = "5 documents",
            dialog = DocumentSelectionDialog.ConfirmDownload(
                LocalStrings.current.downloadBibleAsWellQuestion("Orchard Bible"),
                detail = LocalStrings.current.downloadBibleAsWellDetail,
            ),
        )
    }

    /** The download question of a Bible with a Strong's add-on (#3576): the checkbox is on by default. */
    @Composable private fun ConfirmWithStrongs() = screen(
        downloadMode = true, displayed = strongsRows, count = "5 documents",
        dialog = DocumentSelectionDialog.ConfirmDownload(
            "Download “Orchard Bible”?",
            DownloadExtra("AndBible--ORBStrongs", LocalStrings.current.downloadStrongsAddonToo, checked = true),
        ),
    )

    @Test fun download_confirmStrongs() = captureMatrix("Download", "confirmStrongs") { ConfirmWithStrongs() }

    /** Tall, to show the whole checkbox row; on a short screen it scrolls (DocumentSelectionScreenDialogTest). */
    @Test fun download_confirmStrongs_ax5() = captureGolden(
        "Download", "confirmStrongsAx5", EDGE_MODE, heightDp = 800, captureOptions = listOf(RoborazziComposeFontScaleOption(3f)),
    ) { ConfirmWithStrongs() }
}
