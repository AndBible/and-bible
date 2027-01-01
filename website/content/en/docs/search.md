# Search

The search form allows searching of Bible and commentaries.

## Overview

Find allows you to search for word(s), phrases, or any combination of words.
Its availability follows the active window's document. If Find is greyed out for a
non-searchable document, select a Bible window or choose a searchable document;
Find becomes available again.

Find belongs to the window where you opened it. Selecting another window hides that
window's search bar and results; returning restores its query, results and position.
You can start a separate Find in each window. Closing Find or closing its window
discards that window's search, and so does switching to another workspace: a Find
left open in the workspace you leave is not there when you come back.

When a result opens in the links window, Find stays with the window you searched
from: its search bar remains, and Back reopens the results.

When you type your search on a hardware keyboard, the results list receives focus
when results appear (with touch input, focus stays where it was unless the list is in full
screen). The
first result is highlighted; use Up and Down to move through results and Enter to
open the highlighted passage. Press Up at the first result or Ctrl+F (Command+F on
Apple hardware) to return to the query. Typing a character in the results starts a
replacement query in the field.

All searches open their results in the reading view's search sheet, including searches
started from selected text, a Strong's link, or another screen. The sheet appears on top of the reading text, like a dialog;
it does not add a bottom margin to the reading windows. Tap a result to hide the sheet
and open the passage. Press Back to return to the results list.

### Full-screen results

To see more results at once, open the ⋮ menu of the results and tick **Full screen**. The list
then fills the whole screen, or the whole app window on a computer. AndBible remembers the
choice for all later searches: Bible searches, Strong's number searches and EPUB searches, in
every window. Untick it to get the smaller sheet back.

A full-screen list covers the search bar. Tap the **X** or press Back to hide the list and
edit your search; **Show search results** in the search bar brings the list back. As with
the sheet, opening a result hides the list and Back returns to it. On a hardware keyboard,
typing a character, Up at the first result or Ctrl+F (Command+F) also takes you back to the
search bar. If you hide the progress of an index being created, the list does not open over
your text when the index is ready: tap **Show search results**.

### Where results open

In the results' ⋮ menu, **Open result in links window** controls where an
individual result opens. When checked, the result opens in the links window; when unchecked,
it opens in the active window. This choice takes precedence over the general Links window
setting. Strong's-link searches default to the links window, while searches you type default
to the active window (including a Strong's number you type yourself). AndBible remembers your
choice separately for these two kinds of search.

The separate **Open results in a window** action opens the Bible results as one page
in a reading window; it does not change the destination of individual result taps. The
page holds at most 1000 passages (a verse found in two translations counts as two).
When there are more, a message tells how many of the results the window shows; the
results list still has them all.

Tap the **X in the results
sheet** to hide the results without leaving search mode; the **X in the search
toolbar** leaves search mode. You can also swipe down on the results header to
hide the sheet (not when the results are in full screen). Swiping inside the results list scrolls the list without moving the
sheet, even at the top. The results sheet has no drag bar: it fits its content rather than offering
multiple sizes. Search options have their own close button too. While an index is
being created, the progress sheet's **X** hides progress without cancelling indexing.

## Bible searches

To search for a specific word in any Bible module tap on the burger menu located at the top left, then tap on **Find**
(or the Find button in the toolbar; on a computer with a keyboard, press Ctrl+F, or ⌘F on a Mac). A search bar opens
on top of the reading text. Enter the word you are looking to find, then tap the **Search** button
(the magnifying glass at the right of the text) or press the search key on the keyboard. The button is there while the
field has text that has not been searched yet; after the search it turns into **Show search results**.

Tap the sliders button (**Search settings**) in the search bar to choose:

- **Search Where**: `Whole Bible`, `Old Testament`, `New Testament` or the book you are currently viewing (shown by its name).
- The search type: `All words` (every word must be in the verse), `Any word` (at least one of the words) or `Phrase`
  (the words next to each other in that order). The search type is not used when you search for a Strong's number.
- **Translations**: the Bible translations to search; see [Translation selection](#translation-selection).

Tap **Show search results** (the list icon at the right of the search field) to return to the results of your last search.
After you edit or clear the text, or change the document, the same command is in the search bar's ⋮ menu until you search again.
Tap **Close search** (the back arrow at the left of the search bar) to leave search mode.

The search bar's ⋮ menu has **Rebuild index**, which creates the search index of the document again, and **Help**.
**Help** explains how to start a search and the search syntax briefly and links to this page's [Advanced Search](#advanced-search) section.

If you enter a Bible reference (for example "John 3:16" or "1 joh 3 16"), Find takes you to that passage instead of searching. Abbreviated book names work when the chapter and verse follow, and a reference works before the Bible has a search index: you can type it while Find asks to create the index. A single word is searched as a word, even when it is also a book name such as "Job" or "Mark": type a chapter (for example "Job 1") to jump to the book.

For modules that include the letters of Clement, the English alternative book names are
`iclement` for 1 Clement and `iiclement` for 2 Clement.

For Bible modules that contain Strong's numbers, you can enter the following to find any verses where that number appears:

Note: the word strong must be in lower case.

strong:h3068

strong:G11

### Recent searches

When the search field is empty and you have searched before, a history icon appears at the right of the search field.
Tap it to see your **Recent searches** and tap one of them to run that search again. While the field
has text, the **Search** button or **Show search results** takes the icon's place. Clear the field with the **Clear search text** button (the X in the field).

## Translation selection

When you open a Bible search, the active Bible is always selected, together with any
previously selected translations that have a usable search index. Saved translations without
an index are left out of this search without changing your saved selection. This prevents an
unrelated translation from asking to be indexed just because it was selected in an earlier search.

If the active Bible needs an index, AndBible asks to create it. You can also deliberately add
another unindexed translation in the translation selector; AndBible then asks to index it
before searching it. Confirming a translation choice saves that selection for future searches.

## Commentary searches

Commentaries can also be searched using the same search dialog. To search a commentary,
select the commentary as the active document in the current window, then open the search
dialog from the burger menu. The search will be performed against the text of the
commentary entries, even if you previously selected several Bible translations to search.
Your saved Bible selection is kept for the next Bible search.

The results header names the commentary and the number of results. Each result shows the
verse reference and a short excerpt of the commentary entry around the matching words. A
commentary entry often covers several verses, so the same excerpt can appear for each verse
of the entry.

## Advanced Search

It is possible to do advanced searches using the special syntax described below. This section describes
searching Bibles and commentaries. Searching an EPUB uses a different search engine; see [Searching EPUB books](#searching-epub-books).

### Wildcards

Use `*` to match any number of characters and `?` to match exactly one character. Both can be
used anywhere in a term, at the start, in the middle or at the end:

- `bless*` finds words such as "blessed" and "blessing"
- `*ness` finds words that end in "ness", such as "goodness"
- `b?ess` finds "bless" and other words with one character in place of the `?`

### Combining words

Use `AND`, `OR` and `NOT` to combine terms, and parentheses to group them. These operators, the
symbols below and the parentheses only work when the search mode is 'Any word'. In the 'All words'
mode every word you type is required, so `grace OR faith` is searched as the three required words
"grace", "OR" and "faith" and finds nothing:

- `grace AND faith` finds verses that contain both words
- `grace OR faith` finds verses that contain either word
- `grace NOT faith` finds verses that contain "grace" but not "faith"
- `(grace OR mercy) AND faith` finds verses that contain "faith" together with "grace" or "mercy"

In 'Any word' mode the symbols `&&` (AND), `||` (OR) and `!` (NOT) work as well. A `+` in front of a word means the
word must be present, and a `-` means it must not be present: `+grace -faith`.

Put words in double quotes to search for them as a phrase, that is, next to each other in that
order: `"hope of glory"`. (The 'Phrase' search mode does the same for everything you type.)

### Which search type each syntax needs

The three search types treat what you type differently:

- `Any word` passes your text on unchanged, so all the syntax on this page works there: operators, parentheses,
  quoted phrases, proximity (`"God light"~10`), fuzzy (`believe~0.6`) and wildcards.
- `All words` makes every word you type required. Wildcards and a single fuzzy word still work, but operators,
  quoted phrases and proximity searches do not behave as written, so use `Any word` for them.
- `Phrase` searches everything you type as one phrase. Use it for plain words only.

### Regular expressions

**Experimental.** Regular-expression search is experimental. A pattern that the safety check described below misses
can, on Android, keep computing in the background until you restart the app, and regular-expression search is refused
while it does.

In the search settings of the reading screen, the **Regular expression (experimental)** switch (below the search type row) makes
AndBible read what you type as a regular expression instead of search words. While the switch is on, the three search
types (`Phrase`, `All words`, `Any word`) are disabled, because they do not apply; the settings summary shows `Regex`.
The older search form that some menus and links open does not have this switch yet.

The expression is matched against the written verse text of the selected Bibles. Regular-expression search covers
Bible translations only: commentaries, dictionaries and other documents among the selected ones are skipped. It does
not match Strong's numbers or notes. Matches are highlighted in the results.

- The match is case-insensitive by default. Start the expression with `(?-i)` to make it case-sensitive.
- Accents and other diacritics are not folded: `e` does not match `é`.
- The verse text is searched as it is written, so punctuation follows the word without a space: use `said:`, not `said :`.
  The stored text is reconstructed from the module's markup, so in rare cases its spacing can still differ from what
  the reading screen shows; a `\s*` in the expression tolerates that.
- Spaces at the very start and end of what you type are ignored, as in every other search. To match a space there, use
  `\s` or `[ ]` inside the expression.

Examples:

- `Lord\s+God` finds "Lord" followed by whitespace and "God"
- `colou?r` finds both "color" and "colour"
- `said:` finds "said" followed by a colon

A blank expression does nothing. An invalid expression shows "Invalid regular expression:" and the reason. An
expression that can match the empty string (for example `x*`) matches every verse; the results are capped at 5000 per
translation.

A regular-expression search has a time limit of 3 seconds for the whole search, across all selected translations. When
it runs out, you get the results found so far and the notice "The search took too long and was stopped. Results are
incomplete; try a simpler expression." The same notice appears when a verse could not be matched or one of the
selected translations could not be read, because the list may then be incomplete; if every selected translation fails,
the search shows an error instead of an empty list. Highlighting the matches has its own short time limit; results it
does not reach are shown without highlights.

An expression that repeats a group which itself contains a repetition, such as `(\w+\s?)+:`, `(a*)*b` or `(.*a){20}`,
can take practically forever to match, so it is refused with a message before it runs; write it without the nesting
(`[\w\s]+:`). The same goes for a repeated group of alternatives where one alternative is empty, optional or broad
(`.`, `\S`, a negated class) or where two alternatives can match the same character, such as `(.|\s)*q`, `(\w|\d)+x`
or `(a?){30}a{30}`; alternatives of distinct words such as `(said|spake)+` are fine, as are `\s+` or `\s*` between
words. An expression with more than six open-ended wildcards (`.*`, `\w+`, `[^,]*`) is refused with its own message.
Small bounded repeats such as `(\d{1,3}\.){3}` are fine. This check is not a proof, and a slow expression
that it lets through is still stopped at the time limit. On Android the regular-expression engine cannot be
interrupted: such an expression is abandoned after about 3 seconds, but its computation keeps running in the
background until it finishes, which may be never (AndBible gives that background work the lowest thread priority, so it
disturbs the rest of the app as little as possible, but it still uses a processor core). While one is running, a new regular-expression search is refused
with a message that asks you to try again in a moment or restart the app. Desktop and iOS stop the match itself at the
time limit.

Each platform uses its own regular-expression engine: Android uses Android's own (ICU-based) engine, desktop uses
Java's, and iOS uses Kotlin/Native's. They agree on common syntax, but small differences in dialect are possible. On
iOS (checked on the simulator), `(?-i)`, case-insensitive matching of Greek letters, the time limit and very long
repetitions such as `(a|b)*` over a 100,000-character text behave as on the other platforms. Other non-Latin scripts
and exotic syntax (lookbehind, Unicode properties) have not been compared engine by engine.

After updating to the version that adds this feature, the existing search indexes are rebuilt once (the search screen
shows the usual state that the index is not built). The index grows by about 25 %: for example the KJV index grows
from 16.7 MB to 21.1 MB.

### Proximity Search

Find words that are within a specific distance of each other. To do a proximity search, put the
words in double quotes and add the tilde, "~", symbol and a number after the closing quote.
For example to search for "God" and "light" within 10 words of each other use the search:

!!! example

    "God light"~10

The words may appear in either order. The number is the maximum distance between the words,
counted in word positions:

- When the words are in the order you typed them, the number must be at least the number of
  words between the two terms.
- When the words are in reverse order, the number must be at least that number plus 2.

### Fuzzy Search

Fuzzy searches find words that are similar in spelling to the search words.
To do a fuzzy search use the tilde, "~", symbol at the end of a single word term followed by a number between 0 and 1.
For example to search for a term similar in spelling to "believe" use the fuzzy search:

!!! example

    believe~0.6

This search will find terms like 'believes', 'believed' etc.

To narrow the search use a larger number. A value of 0.9 is a very near match. A value of 0.3 is a very, very broad match.
The default that is used if the parameter is not given is 0.5, so `believe~` is the same as `believe~0.5`.

### Strong's numbers

Use `strong:` followed by a Strong's number to find verses where that number appears. For example
`strong:h7225` finds Hebrew word H7225, and `strong:g746` finds Greek word G746.

Some Greek words have several numbers, one for the dictionary form and others for inflected forms. The *Greek
Strong's numbering* setting decides whether a search finds only the number you gave or all numbers of the word; see
[Greek numbering](documents.md#greek-strongs-numbering). A phrase of several numbers, such as
`"strong:g2258 strong:g3056"`, always finds exactly those numbers.

You can also choose **Find all occurrences** from a Strong's definition or dictionary link.
The results open in the same reading-view search sheet, even if the active window displays a
dictionary, an EPUB, or a different Bible. The search uses the selected Strong's-enabled Bible
translations, not the document you happen to be reading. The sheet opens automatically with the
matching verses; you do not need to submit the query again in the toolbar.

If a selected translation needs a usable Strong's search index, the sheet asks to index that
translation by name and shows its progress. With several selected translations, it asks for
any remaining indexes before running the waiting search automatically. Hiding progress does
not cancel indexing. A failed build stays in the search sheet so you can retry; cancelling an
index prompt leaves search without opening a separate results screen.
The error message names the translation, and says so if its index was built but the translation turns out to have no
Strong's numbers.

### Searching EPUB books

When the open document is an EPUB, the search bar's settings have a **Search type** list with four choices:
`All words`, `Any word`, `Phrase` and `Raw query syntax`. `All words` is selected until you choose another one, and
AndBible remembers your choice. EPUB search uses SQLite's FTS5 engine, not the engine used for Bibles.

In `All words`, `Any word` and `Phrase`, punctuation is safe to type: you can search for `8:18` or `don't`. In
`All words` and `Any word`, end a word with `*` to find every word that starts with it, for example `bless*`.
Operators such as `AND` or `OR` are searched as ordinary words.

`Raw query syntax` is **not** the same thing as the [Advanced Search](#advanced-search) section above: it passes
your text to the search engine unchanged, so you can write your own query, for example `grace AND faith`,
`grace OR faith`, `grace NOT faith`, `"hope of glory"`, `bless*`, or `grace NEAR faith` to find words close together.
In the EPUB search bar, **Help** links to the SQLite *FTS5 Full-text Query Syntax* page. Bible searches have no
`Raw query syntax` type.

### Not supported

Some syntax is not supported. If you use it, the search does not run and a message says that the
search uses syntax that is not supported. The following are not supported:

- boosting a term with `^`, for example `grace^2`
- range queries such as `[grace TO hope]`

In the search screen a colon is treated as a space, so `book:john` simply searches for the two words
"book" and "john". Only `strong:` followed by a Strong's number is recognised as a field.

### Search index

After updating the app, searches ask once to create the search index again. Indexing runs in the
background and shows a notification until it has finished. You can leave Search while indexing
continues. Opening Search again for the same document shows the indexing progress rather than
asking you to create the index again. This also applies when the document's index is queued behind
another build, or when you start a search from selected text. If the index has already finished,
Search continues to the search form or runs the query you were waiting for. The progress sheet
shows only running search-index jobs and updates as they progress; unrelated downloads and
finished jobs are not listed.

An empty, damaged or outdated SWORD search index is treated as needing a rebuild, including when
searching from links or AI tools. If a few entries of a document cannot be read during indexing
(up to 5, or 1% of the document when it is large), the index is still created and AndBible tells you
once which entries are not searchable (the first ten, then the number of the rest). If more cannot be read, the
incomplete index is not used, any earlier index stays in place and the affected references are
reported (the first twenty, then the number of the rest). Try reinstalling the document before
building its index again if the read errors persist.

<span id="fallback"></span><span id="search-results"></span>
