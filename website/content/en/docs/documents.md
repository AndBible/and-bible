# The document library {#documents}

## Overview

*AndBible* supports various document modules: [Bibles](#bibles), [Commentaries](#commentaries), [Dictionaries](#dictionaries),
[Books](#books), and [Maps](#maps). You can [Download Documents](#download-documents), [Backup and Restore](backup_restore.md)
documents, and [Load Documents](#load-documents) from your device’s filesystem.

## Document Library

The *Document Library* is the list of all downloaded documents. In the app the screen is
titled *Document*. It can be opened in a few different ways:

> - Click the top left main menu (☰).
> - Click *Choose Document*.

Long-pressing the title at the top of the screen, or a toolbar button's *All documents…*
row, also gets you to the document list; see [Opening Documents](navigation.md#opening-documents).

## Bibles

Many Bible modules contain Strong’s numbers, footnotes, cross-references, and study notes.
For some Bibles without Strong’s numbers you can install the numbers separately, see
[Strong’s numbers as an add-on](#strongs-add-ons).

With **Footnotes** enabled in the text options, tap a note marker to read its
contents. Notes at the end of a chapter or book work the same way as other notes;
they are not part of the Bible text. Enable **Footnotes inline** only if you
want the note contents displayed directly in the text.

Error messages that AndBible shows inline in place of missing content (for
example in a view with several references) use the message's own text direction
rather than the module's direction. This keeps messages readable when the
interface and the module use different writing directions.

A window can show a document that is not installed on this device, for example
after [synchronising](cloud_sync.md) your workspaces from another device. It then says
*Please download* with a link. The Bible and Commentary buttons of the toolbar
still work there: they switch to an installed document or open the document list.
If the module is in none of your repositories (a MyBible module, for instance),
the link tells you so. Install such a module manually, or enable
[Document Sync](document_sync.md) so that documents follow your other devices.

<span id="id1"></span>

### Cross-References

Cross-references link related Bible passages together, helping you discover
connections across Scripture.

**Built-in cross-references**

Many Bible modules (such as KJV, ESV, and others) already contain cross-reference
data. To display them:

1. Open the text options for your window or workspace (via the popup menu or the
    kebab menu).
2. Enable **Cross references** to show cross-reference indicators in the text.
3. Optionally enable **Inline cross references** (off by default) to display the references inline
    rather than in a popup dialog.

When enabled, cross-references appear as small orange superscript markers in the
Bible text. Tap a marker to open a dialog listing the related passages. If inline
expansion is enabled, the references are shown directly in the text instead.

Choose **Open all references** to view the listed passages together in the links
window. Its title uses localized abbreviated book names (for example,
**Ecc 7:29, Gen 1:26** in English) and lists each reference only once.

**Treasury of Scripture Knowledge (TSK)**

For comprehensive cross-references covering every verse in the Bible, install the
**TSK** (Treasury of Scripture Knowledge) or **TSKe** (extended edition) module:

1. From the top left main menu (☰), click `Download Documents`.
2. Search for **TSK** and install the module.
3. Open TSK in a separate window (see [Windows](windows.md)) or use the links window to
    view cross-references alongside your Bible text.

## Commentaries

Commentaries have interactive Bible references and can be [navigated](navigation.md) like Bibles.

Some commentaries cover only selected passages. At a passage without a note,
the module may display its own notice instead of commentary. Very long runs of
identical entries are displayed at the selected verse without expanding the
entry's verse range, so these notices do not keep the page loading.
When a commentary window is [synchronized](windows.md) with a Bible, scrolling
updates it to the current verse. If that verse has no commentary entry, a single
not-found notice replaces the previous entry rather than accumulating notices
for earlier verses.

## Dictionaries

*AndBible* supports Greek and Hebrew Strong’s dictionaries, Greek and Hebrew [morphology](#morphology), and others.

Strong’s and Robinson dictionaries can be used as the primary lookup for words
in Strong’s enabled document modules (like KJV, BSB, NASB, NET, etc):

1. From the top left main menu (☰) click *Application preferences*
2. In the *Dictionaries* section, click on *Strongs Greek dictionary* to select the Strong’s Greek dictionary you want to use.
3. Click on *Strongs Hebrew dictionary* to select the Strong’s Hebrew dictionary you want to use.
4. Click on *Robinson Greek morphology* to select the Robinson Greek dictionary you want to use.
5. In the toolbar at the top, press the *Strong’s numbers* button (the Greek/Hebrew icon)
    until dotted lines appear below the words. If the button does not fit on a narrow
    screen, see [The Reading Toolbar](navigation.md#the-reading-toolbar).

To view the Strong’s definition for a word, tap the word in a Strong’s enabled Bible
module. Depending on the Strong’s mode and on whether the word has other actions (for
example a bookmark), the definition either opens straight away, or a menu appears where
you choose *Definition & Morphology*. The definition page has a *Find all occurrences*
link, which searches for every verse that uses the same Strong’s number. This also works
in non-English modules such as SpaRV1909; install and select the Greek and Hebrew
dictionaries you want to use.

To display the Strong’s numbers in the Bible instead of underlines,
click on the Greek or Hebrew icon on the top menu bar (For books in Hebrew,
this icon shows Hebrew letters and for books in Greek the icon shows a Greek letter).

Each press of this icon switches the active window between `Hidden Links`, `Links`
(underlines) and `Text and Links` (Strong’s numbers shown in the text). Long-press the icon to
open the *Strong’s numbers* setting for the window.

The dictionary definitions open in a special window, the links window, when the
*Links window* option is on, which it is by default. With the option off, a link opens in the
same window you tapped it in, replacing what that window shows. To change it:

> - From the top left main menu (☰) click on *Application preferences* and
>     check the *Links window* option.

### Strong’s numbers as an add-on {#strongs-add-ons}

A Bible that has no Strong’s numbers of its own can get them from an add-on made for that Bible. The add-on
contains only the numbers, not the text of the Bible, so you need both. With the add-on installed, the Bible works like any Bible with
Strong’s numbers: the *Strong’s numbers* button appears in the toolbar, you can tap a word to open its
definition, search by number, and use *Find all occurrences*.

- **Installing.** On the [download page](#download-documents) the add-on is the row *Strong’s numbers*,
    indented directly under its Bible. When you download the Bible, the question *Download “…”?* has the checkbox
    *Also download Strong’s numbers*, which is on by default. If you tap the add-on and its Bible is not installed,
    *AndBible* offers to download the Bible as well. The Bible is downloaded first and the add-on after it, and until then
    the row of the add-on shows *Waiting*; if the
    Bible’s download fails or you cancel it, the add-on is not downloaded either.
- **Add-ons in testing** are in a separate repository, which you add under
    [Custom repositories](custom_repositories.md#some-custom-repositories).
- **Finding it.** The add-on is listed with its Bible, not under the document type *Add-ons* (for the exceptions, see
    *Removing* below). If you search for
    the add-on’s name, or choose a repository that has only the add-on, you see its Bible with the add-on under it.
- **Searching.** The numbers are part of the search index. After you install, update or remove an
    add-on, *AndBible* asks to index the Bible again when you next search it.
- **Uncertain numbers.** An add-on can mark a number as uncertain. In `Links` mode the dotted underline of
    the word is then reddish; in monochrome mode it is dashed, and darker than the others. In Hebrew Bibles, words
    with certain numbers have a solid line instead, and only uncertain ones a dotted one (dashes in monochrome
    mode). In `Text and Links` mode the number is followed by a question mark (`1961?`). When you tap the word, the
    line *Uncertain alignment.* is shown above the definition, with a link to the alternative number if the add-on
    gives one. Searches include uncertain numbers and do not mark them.
- **After an update of the Bible.** If the text of a verse has changed since the add-on was made, that verse is shown
    without numbers until the add-on is updated.
- **How the numbers were made** is told in the add-on’s *About* text. In *Choose Document*, tap the add-on’s row
    under its Bible. On the download page, press and hold the row and tap the information (*About*) icon.
- **Removing.** On the download page or in *Choose Document*, press and hold the add-on’s row and tap the trash can. The
    Bible stays, without the numbers. If you delete the Bible, its add-on is deleted too; the question before it names
    both. An installed add-on is listed under the document type *Add-ons*, where you can update and remove it, in two
    cases: its Bible is not installed, or, on the download page, its Bible is installed but none of your repositories
    has it.

If you want to make such an add-on, see the
[author’s guide](https://github.com/AndBible/and-bible/blob/current-stable/docs/addon-modules.md#strongs-numbers).

### Greek numbering {#greek-strongs-numbering}

Bibles number some common Greek words in different ways. KJV and ESV give many inflected forms a number of their
own (“was” is G2258), while NASB uses the number of the dictionary form (“to be”, G1510). With *Greek Strong’s
numbering* in *Application preferences*, in the *Dictionaries* section, you choose what is shown and searched in every
Bible with Strong’s numbers:

| Choice | Shown | Search and *Find all occurrences* |
|---|---|---|
| *As in the Bible* (default) | `2258` | that number only |
| *Dictionary form* | `1510`, or the Bible’s own number where the dictionary form is not known | every number of the same word |
| *Both* | `2258/1510`, or only the Bible’s own number where the dictionary form is not known | every number of the same word |

With *Dictionary form* or *Both*, one search finds the word in KJV, ESV and NASB alike. A search for a phrase of several
numbers always looks for exactly the numbers you gave. Bibles in the MyBible format show their numbers as they are in the
Bible, whatever you choose here.

### Morphology {#morphology}

Some Bibles with Strong’s numbers, and some [add-ons](#strongs-add-ons), also tell the grammatical form of each Greek or
Hebrew word as a code: `V-PAI-3S` in Greek, `HVqp3ms` in Hebrew. Turn on *Morphological codes* in the
[text options](look_and_feel.md#formatting-options). In `Text and Links` mode the code is then shown after the
Strong’s number. In every mode, tapping the word (in `Text and Links` mode, the number after it) opens the explanation of the code
beside the Strong’s definition, also when *Morphological codes* is off.

The explanations come from dictionaries that you install on the [download page](#download-documents):

- **Greek:** *Robinson* (Robinson’s Morphological Analysis Codes).
- **Hebrew and Aramaic:** *OSHM* (Open Scriptures Hebrew Morphology). It explains the codes of the *OSHB* Bible (Open
    Scriptures Hebrew Bible) and of add-ons. There is nothing to choose in the settings: it is used as soon as it is installed.

A Hebrew code describes the whole written word, including a prefix such as “and” or “in” and a suffix such as “his”.
Its parts are separated by slashes: `HC/Vqw3ms` is a conjunction and a verb. A few rare codes have no entry in *OSHM*; then only
the Strong’s definition is shown.

Some Bibles of the King James family have older codes such as `TH8804` for Hebrew verbs. They are shown, but *OSHM* does not
explain them.

### Word lookup dictionaries {#word-lookup-dictionaries}

Other (plain) dictionaries, such as an English dictionary, are used for looking up any word you
select in the text. Select a word and choose *Look up in dictionaries* from the selection menu
(see [verse menu](verse_action_dialog.md#text-selection-menu)); the entries that match
are shown together. The menu row is only offered when at least one lookup dictionary is
enabled, and a message tells you if the word is not found.

By default every installed dictionary is used, except the Strong’s and morphology dictionaries above.
To choose which ones are used:

1. From the top left main menu (☰) click *Application preferences*.
2. In the *Dictionaries* section, click *Word lookup dictionaries* and check the dictionaries you
    want to use for word lookups.

## Books

Various book formats are supported by *AndBible*. Sword modules, EPUB, and
*AndBible* [document backups](backup_restore.md) can all be imported from provided
repositories (Sword) or directly loaded from your device’s filesystem.

Since version 5.0, *AndBible* also supports ePub digital books, which can be loaded from
your device’s filesystem and read as generic books. An EPUB appears in the document
list under the *Book* group. Its table of contents (the list of its chapters) opens as a sheet from the title at the
top of the screen. AndBible keeps the book's table of contents, including its labels and
links within chapters. If it is incomplete, missing readable chapters are added in reading
order; non-linear sections and sections without text are not added. If the table of
contents is missing, readable chapters are listed in reading order, once per chapter even
when a long chapter is split internally. Chapter titles prefer the first heading in the
chapter, then its document title when appropriate. Previously imported EPUBs keep their
existing data; re-import an old EPUB to get the more accurate chapter titles. If the book has no chapters to read, AndBible shows an error
message and stays on the current document rather than returning to the previous document.
EPUBs have their own search modes, including *Raw query syntax*; see
[Searching EPUB books](search.md#searching-epub-books).

The link action menu appears only when a tap has several possible actions; a plain tap
on a link simply follows it. In that menu, links to another location within an EPUB or to
other content inside *AndBible* are labeled **Open internal link**. Links that open
outside the app, such as web or email links, are labeled **Open external link**; on
Android you are asked to confirm before a web link opens in your browser.

There is also experimental support for MyBible, MySword and e-Sword (`.bblx`, `.bbli`)
format modules, which can be loaded from your device’s filesystem.

For newly imported MyBible Bibles, *AndBible* selects the closest supported chapter
and verse numbering from the module's contents and remembers that choice. For example,
German Bibles with Malachi 3:1–24 keep all 24 verses in chapter 3 and do not show a
separate chapter 4. Modules that declare Russian (Synodal) numbering, such as the
New Russian Translation (NRT), use the Synodal Psalm numbering, so they line up with
Synodal Bibles in synchronized windows.

MyBible modules already installed before this update keep their previous KJVA
numbering so that saved bookmarks, highlights, notes, reading positions, and
reading-plan locations are not reinterpreted. To use detected numbering for an
existing module, delete the module from *AndBible* and import it again after updating;
restarting, restoring or installing the same module over the existing one does not
re-detect its numbering: the module must be deleted first and then installed again.
Bookmarks made under the old numbering may shift after re-importing, as may other
previously saved locations. Keep a backup before doing so, and be careful when
syncing with older app versions.

Module backups made with this version preserve the selected MyBible numbering when
restored on another device. Older module backups do not contain that information
and restore with the historical KJVA numbering. A backup that names a numbering
system this app version does not recognize also restores with KJVA. Syncing bookmarks alone does not
transfer a module's numbering choice: use the same module backup on both devices
rather than importing the module independently when retaining saved locations.

Bible verse links in MyBible commentaries work like other Scripture references.
When an entry contains two or more references, **Open all** opens them together.
Web links and Strong's dictionary links remain separate from this reference collection.
In MyBible Bibles, numeric cross-references in section headings and verse text are
shown as named Scripture links, including references that omit a repeated book name.
References to books outside the module's numbering scheme show the book name without
a link when it is known. Section headings can begin with references as well as text.
Paragraph breaks at the start of a verse appear before its verse number, keeping the
number with the verse text.

## Maps

Map modules are installed like other documents.

### Picture modules

Some modules consist of pictures, such as *Lineage* (genealogy charts of the patriarchs) or
Gustave Doré's Bible woodcuts. A picture module that is organised by Bible verse (for example the
commentary form of the Doré woodcuts) is listed and opened as a commentary, so its pictures follow
the verse you read. Other picture modules are listed and opened as books.

## Download Documents

Thousands of different documents can be downloaded from the provided module
repositories.

To download a document from the provided repositories:

1. Click on the top left main menu (☰).
2. Click *Download Documents*.
3. If *AndBible* asks *Download documents?*, choose *Download*
    (*Download, don’t ask again* skips the question in the future, *Cancel* returns).
4. Search for a document and tap it, or tap the download arrow on its row. *AndBible*
    asks *Download “<name>”?*; confirm with *Download*. A progress bar
    with a cross appears on the row while the download runs; the cross cancels it.
    You can start several downloads one after the other: three run at the same time, and the
    others show *Waiting* until it is their turn. The cross cancels a waiting download too.

The list has two chips at the top: the language chip (the globe) and the document type
chip (*All types*, *Bible*, *Commentary*, *Dictionary*, *Book*, *Map*, *Add-ons*). A line
under them tells how many documents match. The *More filters* button opens *Filter and
sort*:

- *Repository*: show documents from *All repositories* or choose one repository.
- *Sort order*: drag the criteria into priority order, with the most important first.
    The choices are *Status*, *Recommended first*, *Document type*, *Name*, *Language*,
    *Repository* and *Size*. Tap the arrow beside a criterion to switch between
    ascending and descending order. Later criteria break ties in earlier ones.
- *Group by*: choose *No grouping*, *Document type*, *Language* or *Repository*.
    Grouping divides the list into sections; the sort order applies within each section.

Tick *Remember these settings* to keep your choices, or use *Reset to defaults*.
Pull down on the list to refresh the catalogue.

If the list of a repository cannot be updated (no connection, the server does not answer, or
a network filter blocks it), a line above the list names it, for example
*Could not update: CrossWire, Lockman (CrossWire).* Until an update succeeds you see the
documents of the list that AndBible loaded earlier; if there is no earlier list, the documents of
that repository are missing. Tap *Try again* to update the lists again. *Download errors* in
the menu (⋮) has more details.

A document that is already installed shows a check mark. When a newer version is in the
catalogue the row shows an upward arrow, and with the default sort the status
*Update available* is listed near the top. Tap the row to update it. If you have bookmarks
or notes for that document, *AndBible* warns you (*There are bookmarks and/or notes for
this document.*) and recommends a backup before you continue.

An add-on that needs a newer version of *AndBible* than yours is not in the list. Update
the app to see it. If you already have the add-on, its row stays, but no update that needs
a newer *AndBible* is offered.

The language filter starts with your last picked language when it is available in
the catalogue, otherwise your system language. If neither is available, it shows
*All*. This also applies after *Easy Start* and when downloading your first Bible.
Use the language filter to choose another language or *All*; refreshing the
catalogue keeps your current choice.

To view a document’s description and module version history, when provided,
press and hold the document to select it and tap the information (*About*) icon in the
bar that appears. Version history is listed newest first, using
numeric version order (for example, 1.10 comes before 1.9).

Repository and module downloads require HTTPS. A repository must not redirect a
secure download to an insecure HTTP address.

A slow connection does not end a download as long as data keeps arriving; a pause of up
to 30 seconds is allowed. If the connection is lost, *AndBible* starts the download again
by itself, at most twice. If that does not help either, it tells you that the connection
was too slow or was lost. You get this message once, even when several documents from the
same server fail together; each of them is marked with an error in the list. If the
connection works again and is then lost once more, you are told again. Check your internet connection
and download them again.

If the app is closed, or the system stops it, before a download has finished, the
document is not installed. The next time you open the app it tells you which
documents were not installed and offers *Download again*. On iOS a download keeps
running for a short while after you switch to another app.

## Load Documents

To load a document from your device’s filesystem:

1. Click on the top left main menu (☰).
2. Click *Choose Document* (or *Download Documents*).
3. Click the three vertical dot menu on the right of the top menu bar.
4. Click *Load Documents From Files*.
5. The dialog asks *Install documents from a file?*. Click *Choose file* and select a document from your device’s file browser.

*Load Documents From Files* is in the three dot menu of both *Choose Document* and
*Download Documents*. It is not shown in *Download Documents* while you are downloading
your first document; the welcome screen has its own *Load Documents From Files* button.

The dialog lists the file types that can be loaded:

- a zip file containing SWORD module(s), or a documents backup file (`.abmd`) created by
    *AndBible* (see [Backup and Restore](backup_restore.md))
- MyBible documents (`*.SQLite3`)
- MySword documents (`*.mybible`)
- e-Sword documents (`*.bblx`, `*.bbli`)
- EPUB documents (`*.epub`)
- TTF fonts (`*.ttf`)
- AI prompt add-ons (`*.csv`, see [AI](ai.md))
- Study Pads from *AndBible* databases (`*.abdb`)

On iPhone, iPad and Mac, zip, EPUB and font files also open with **Open in**. On Windows and Linux you can pass files on the command line or open them from the file manager, and more formats are accepted (see [Platform differences](platform_differences.md)).

When you select an AndBible documents backup, answer *Restore the documents in this backup?* to restore its
documents. If any files already exist, AndBible also asks before overwriting them.

Replacing a SWORD module through a zip file, document backup (`.abmd.zip`), or
document sync makes the new text available for subsequent reads without restarting
the app. The old search index is removed; rebuild the index to search the new version.
Replacing an EPUB through a document backup also reloads its content and styles
without requiring you to force-stop the app.

If an EPUB replacement fails, AndBible restores the previous version. If a storage
error also prevents that recovery, it keeps the previous version separately and
retries recovery on the next startup. The saved version is not discarded just
because the failed replacement's files are still present.

If AndBible is stopped right after an EPUB replacement succeeded but before it was
finalized, the previous version can come back the next time the app starts.
Replace the EPUB again in that case.

On Android, the installation screen keeps the orientation it had when opened,
including landscape. Rotating the device during installation does not change the
screen orientation or restart the installation. The previous orientation setting
is restored when you leave the installation screen.

## Deleting Modules

To delete any of the above module types:

1. From the top left main menu (☰), click on “Choose Document”.
    (Alternatively, long-press the title at the top of the screen and choose *All documents…*.)
2. Search for the document you want to delete, or filter by the document type. *All types* leaves out add-ons: choose the
    type *Add-ons* or search by name.
3. Click and hold on the document you want to delete.
4. Once highlighted, click on the trash can icon in the top menu.
5. Click *Delete* to confirm deletion (the question reads *Delete <name>?*, or *Delete
    these documents?* when several are selected).

Documents can be deleted the same way from *Download Documents*.
