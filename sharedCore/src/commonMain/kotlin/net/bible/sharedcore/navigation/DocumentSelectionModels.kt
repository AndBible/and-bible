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
package net.bible.sharedcore.navigation

/** A language choice for the language filter. [groupingKey] collapses "eng"/"en"/"en-Latn" etc. */
data class LangOption(val code: String, val displayName: String, val groupingKey: String)

enum class DocCategory { BIBLE, COMMENTARY, DICTIONARY, GENERAL_BOOK, MAPS, AND_BIBLE, OTHER }

enum class DocInstallStatus {
    NOT_INSTALLED, INSTALLED, UPGRADE_AVAILABLE, BEING_INSTALLED, ERROR_DOWNLOADING, INSTALL_CANCELLED
}

/** The seven classic document-type spinner filters, as DocRow predicates. Order == classic spinner order. */
enum class DocTypeFilter(private val predicate: (DocRow) -> Boolean) {
    ALL({ it.category != DocCategory.AND_BIBLE }),          // classic slot 0: all non-addon
    BIBLE({ it.category == DocCategory.BIBLE }),
    COMMENTARY({ it.category == DocCategory.COMMENTARY }),
    DICTIONARY({ it.category == DocCategory.DICTIONARY }),
    GENERAL_BOOK({ it.category == DocCategory.GENERAL_BOOK }),
    MAPS({ it.category == DocCategory.MAPS }),
    ADDON({ it.category == DocCategory.AND_BIBLE });         // classic slot 6: AndBibleAddonFilter
    fun test(row: DocRow): Boolean = predicate(row)
}

/**
 * The document category whose icon represents this filter in the type picker, or null for
 * [DocTypeFilter.ALL] (which spans every non-addon category and therefore has no single icon).
 *
 * The `when` is exhaustive on purpose: adding an eighth filter must fail this build rather than
 * silently render a blank icon slot in the type sheet.
 */
val DocTypeFilter.iconCategory: DocCategory?
    get() = when (this) {
        DocTypeFilter.ALL -> null
        DocTypeFilter.BIBLE -> DocCategory.BIBLE
        DocTypeFilter.COMMENTARY -> DocCategory.COMMENTARY
        DocTypeFilter.DICTIONARY -> DocCategory.DICTIONARY
        DocTypeFilter.GENERAL_BOOK -> DocCategory.GENERAL_BOOK
        DocTypeFilter.MAPS -> DocCategory.MAPS
        DocTypeFilter.ADDON -> DocCategory.AND_BIBLE
    }

/**
 * Flattened, framework-free view of one JSword Book. The host owns the docId->Book map.
 * [docId] = Book.initials (command/result key). [osisId] = Book.osisID (search intersection only).
 *
 * The fields from [initials] on serve the Strong's add-ons ([attachAddons]). On the download page
 * [docId] also names the repository, so the module's own name is [initials].
 *
 * @property addonFor the initials of the Bible this Strong's add-on serves, null for every other document
 * @property addonVersionRank orders the repository copies of one add-on, or of the Bible of one, by version; higher is
 *   newer, -1 is unknown
 * @property installed a copy of the module is installed, from any repository. Unlike [canDelete] also true for the only
 *   installed Bible, and unlike [installStatus] also after a failed update
 * @property installedFromOtherRepo the module is installed, but from another repository than this copy's
 * @property placeholder the row only tells that the translation is not available; it cannot be downloaded
 * @property needsNewerApp a Strong's add-on's copy that this app version does not support; there only because the module is
 *   installed, and never an update
 * @property parentDocId set on a sub-row only: the [docId] of the Bible row it belongs to
 * @property addonLabel set on a sub-row only, and only when its Bible has several Strong's add-ons: what tells this one from
 *   the others
 * @property searchable false for a document that can have no search index
 * @property waiting with [DocInstallStatus.BEING_INSTALLED]: the download waits for its turn or for its Bible, nothing is transferred yet
 */
data class DocRow(
    val docId: String,
    val osisId: String,
    val abbreviation: String,
    val name: String,
    val language: LangOption,
    val repository: String,
    val category: DocCategory,
    val installStatus: DocInstallStatus,
    val percentDone: Int,
    val recommended: Boolean,
    val badWarn: Boolean,
    val locked: Boolean,
    val enciphered: Boolean,
    val canDelete: Boolean,
    val installSizeMb: Double?,
    val initials: String = docId,
    val addonFor: String? = null,
    val addonVersionRank: Int = -1,
    val installed: Boolean = false,
    val installedFromOtherRepo: Boolean = false,
    val placeholder: Boolean = false,
    val needsNewerApp: Boolean = false,
    val parentDocId: String? = null,
    val addonLabel: String? = null,
    val waiting: Boolean = false,
    val searchable: Boolean = true,
) : DocSortable {
    /** Unique in a displayed list, unlike [docId]: one add-on can be a sub-row of several Bible rows. */
    val listKey: String get() = if (parentDocId == null) docId else "$parentDocId>$docId"

    // The row renders "<abbreviation> <name>", so sorting by "name" must lead with the
    // abbreviation or the visible order would not match the chosen criterion.
    override val sortName: String get() = abbreviation
    override val sortSecondaryName: String get() = name
    override val sortCategory: DocCategory? get() = category
    override val sortLanguage: String? get() = language.displayName
    override val sortRepository: String? get() = repository.ifEmpty { null }
    // installSizeMb is MiB (the repo manifest's unit); null means unknown, and must stay null
    // rather than collapsing to 0 — a document of unknown size is not the smallest document.
    override val sortSizeBytes: Long? get() = installSizeMb?.let { (it * 1024 * 1024).toLong() }
    override val sortStatusRank: Int get() = when (installStatus) {
        DocInstallStatus.BEING_INSTALLED -> 0
        DocInstallStatus.UPGRADE_AVAILABLE -> 1
        DocInstallStatus.INSTALLED, DocInstallStatus.ERROR_DOWNLOADING, DocInstallStatus.INSTALL_CANCELLED -> 2
        DocInstallStatus.NOT_INSTALLED -> 3
    }
    override val sortRecommended: Boolean get() = recommended
}

/**
 * Whether the current selection contains at least one deletable document — the rule behind the
 * selection bar's delete action.
 *
 * It lives here rather than in the hosts for two reasons. It used to be the inline host expression
 * `displayed.firstOrNull { it.docId in selectedIds }?.canDelete == true`, which (a) no test could
 * reach and (b) consulted an arbitrary row of a multi-selection, so whether the action appeared
 * depended on set iteration order. Classic showed the menu entry unconditionally and toasted
 * `cant_delete_document` for the ones it could not delete; "at least one deletable" is the closest
 * honest rule that never offers an action that would do nothing at all.
 */
fun anySelectedDeletable(rows: List<DocRow>, selectedIds: Set<String>): Boolean =
    rows.any { it.docId in selectedIds && it.canDelete }

/** As [anySelectedDeletable], for the action that deletes search indexes. */
fun anySelectedSearchable(rows: List<DocRow>, selectedIds: Set<String>): Boolean =
    rows.any { it.docId in selectedIds && it.searchable }

/**
 * The repository copy of ONE Strong's add-on that serves the [bible] row, from its [copies] (all with the same
 * initials): a copy that is being installed or installed wins, then the copy of the Bible's own repository, then the
 * highest version. A copy that needs a newer app is taken only when there is no other. The result shows the add-on's state as the Bible's reader sees it: installed from anywhere counts
 * as installed ([DocRow.installedFromOtherRepo]).
 */
fun pickAddonCopy(bible: DocRow, copies: List<DocRow>): DocRow? {
    val copy = copies.minWithOrNull(
        compareBy<DocRow> { it.needsNewerApp }.thenBy {
            when (it.installStatus) {
                DocInstallStatus.BEING_INSTALLED -> 0
                DocInstallStatus.INSTALLED, DocInstallStatus.UPGRADE_AVAILABLE -> 1
                else -> 2
            }
        }.thenBy { it.repository != bible.repository }.thenByDescending { it.addonVersionRank },
    ) ?: return null
    val notInstalled = copy.installStatus == DocInstallStatus.NOT_INSTALLED || copy.installStatus == DocInstallStatus.INSTALL_CANCELLED
    return if (copy.installedFromOtherRepo && notInstalled) copy.copy(installStatus = DocInstallStatus.INSTALLED) else copy
}

/** The Strong's add-on copies in [rows] by the lower-case initials of the Bible they serve. */
private fun addonsByTarget(rows: List<DocRow>): Map<String, List<DocRow>> =
    rows.filter { it.category == DocCategory.AND_BIBLE && it.parentDocId == null }
        .mapNotNull { row -> row.addonFor?.let { it.lowercase() to row } }
        .groupBy({ it.first }, { it.second })

/** A Bible that can have Strong's add-ons: not a [DocRow.placeholder], which stands for a Bible that cannot be had. */
private val DocRow.isRealBible: Boolean get() = category == DocCategory.BIBLE && !placeholder

private fun DocRow.addonsIn(byTarget: Map<String, List<DocRow>>): List<DocRow> =
    if (isRealBible) byTarget[initials.lowercase()].orEmpty() else emptyList()

/**
 * Adds each Strong's add-on directly after every shown row of its Bible; pure, runs after filter, sort and grouping.
 * The copies come from [all], the whole catalogue: the screen's filters do not apply to them. Several add-ons of one
 * Bible are ordered by initials. Which rows are [shown] is the business of [computeDisplayedDocuments].
 */
fun attachAddons(shown: List<DocRow>, all: List<DocRow>): List<DocRow> {
    val byTarget = addonsByTarget(all)
    if (byTarget.isEmpty()) return shown
    return shown.flatMap { row ->
        val copiesByInitials = row.addonsIn(byTarget).groupBy { it.initials.lowercase() }
        val addons = copiesByInitials.entries.sortedBy { it.key }.mapNotNull { (_, copies) -> pickAddonCopy(row, copies) }
        val sameAbbreviation = addons.distinctBy { it.abbreviation }.size < addons.size
        listOf(row) + addons.map {
            val label = if (sameAbbreviation) it.initials else it.abbreviation
            it.copy(parentDocId = row.docId, addonLabel = label.takeIf { addons.size > 1 })
        }
    }
}

/** This very copy is the installed one, as far as the row tells. */
private val DocRow.isInstalledCopy: Boolean
    get() = installStatus == DocInstallStatus.INSTALLED || installStatus == DocInstallStatus.UPGRADE_AVAILABLE ||
        installed && !installedFromOtherRepo

/**
 * How the Strong's add-ons of the list [all] are listed (#3576). An add-on is shown only as a sub-row of its Bible, with one
 * exception: an installed one has a row of its own when no copy of its Bible in the list is installed, so that it can be
 * updated and removed. The Bible is then not installed, or installed but in no enabled repository.
 */
internal class StrongsListing(private val all: List<DocRow>) {
    private val addons = addonsByTarget(all)
    private val bibles: Map<String, List<DocRow>> =
        if (addons.isEmpty()) emptyMap() else all.filter { it.isRealBible }.groupBy { it.initials.lowercase() }.filterKeys { it in addons }

    private fun biblesOf(addon: DocRow): List<DocRow> = bibles[addon.addonFor?.lowercase()].orEmpty()

    fun hasRowOfItsOwn(addon: DocRow): Boolean =
        addon.installed && biblesOf(addon).none { it.isInstalledCopy || it.installed || it.installedFromOtherRepo }

    /** False for a Strong's add-on that is in no list at all: neither a row of its own nor a Bible to be under. */
    fun isEverListed(row: DocRow): Boolean = row.addonFor == null || biblesOf(row).isNotEmpty() || hasRowOfItsOwn(row)

    /**
     * Whether [row], which the filters let through, is listed as an ordinary row. For a Strong's add-on with a row of its own
     * that is under the type Add-ons ([addonsOnly]); elsewhere its Bible stands for it, if the list has one.
     */
    fun isOrdinaryRow(row: DocRow, addonsOnly: Boolean): Boolean =
        row.addonFor == null || hasRowOfItsOwn(row) && (addonsOnly || biblesOf(row).isEmpty())

    /**
     * The Bibles that are shown only because a Strong's add-on of theirs matches what they do not: the [repository] filter or
     * the search ([matchesQuery]). Of the copies that pass [admits] (type and language) one per Bible: a copy of the filtered
     * repository if there is one, then the installed one, then the newest.
     */
    fun biblesBroughtIn(
        repository: String?,
        matchesQuery: (DocRow) -> Boolean,
        admits: (DocRow) -> Boolean,
    ): Set<String> = bibles.mapNotNullTo(mutableSetOf()) { (target, copies) ->
        fun inRepository(row: DocRow) = repository == null || row.repository == repository
        val candidates = copies.filter(admits)
        if (candidates.any { inRepository(it) && matchesQuery(it) }) return@mapNotNullTo null
        val ofBible = addons.getValue(target)
        candidates.filter { bible ->
            ofBible.any { (inRepository(it) || inRepository(bible)) && (matchesQuery(it) || matchesQuery(bible)) }
        }.minWithOrNull(
            compareBy<DocRow> { !inRepository(it) }.thenBy { !it.isInstalledCopy }.thenByDescending { it.addonVersionRank },
        )?.docId
    }
}

/** Installed from any repository or on its way. A copy whose update failed is told by [DocRow.installed]. */
private val DocRow.isInstalledOrComing: Boolean
    get() = when (installStatus) {
        DocInstallStatus.BEING_INSTALLED, DocInstallStatus.INSTALLED, DocInstallStatus.UPGRADE_AVAILABLE -> true
        else -> installedFromOtherRepo || installed
    }

/**
 * The Strong's add-on to offer when [bible] is downloaded, or null: of its add-ons the one that would be used (first by
 * initials), as the copy its sub-row shows. When that one is installed or on its way, no other one is offered instead.
 */
internal fun addonToOffer(bible: DocRow, all: List<DocRow>): DocRow? {
    val copies = bible.addonsIn(addonsByTarget(all)).groupBy { it.initials.lowercase() }.minByOrNull { it.key }?.value
    if (copies == null || copies.any { it.isInstalledOrComing }) return null
    return pickAddonCopy(bible, copies)
}

/**
 * The Bible that the Strong's add-on [addon] needs and no repository's copy of which is installed or on its way, or null
 * when it is not needed or not in the catalogue [all]. An add-on that is itself installed asks for none. Of several
 * copies it is the row [parentDocId] the add-on was tapped under, else the one in the add-on's own repository, else the
 * newest.
 */
internal fun missingBible(addon: DocRow, parentDocId: String?, all: List<DocRow>): DocRow? {
    val target = addon.addonFor ?: return null
    if (all.any { it.addonFor != null && it.installed && it.initials.equals(addon.initials, ignoreCase = true) }) return null
    val copies = all.filter {
        it.isRealBible && it.initials.equals(target, ignoreCase = true)
    }
    if (copies.any { it.isInstalledOrComing }) return null
    return copies.minWithOrNull(
        compareBy<DocRow> { it.docId != parentDocId }.thenBy { it.repository != addon.repository }
            .thenByDescending { it.addonVersionRank },
    )
}
