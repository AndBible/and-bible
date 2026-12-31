# Strong's add-on modules: file format

This is the format of an add-on module that gives Strong's numbers to a Bible module. How to package and publish an
add-on, and a sample to start from, are in [Making add-on modules](addon-modules.md#strongs-numbers).

## What it is

An add-on module gives Strong's numbers to the words of **another, already published Bible module**, without
containing any of that Bible's text. Technically it is a SWORD module of `Category=And Bible`, like fonts and
bookmark collections ([addon-modules.md](addon-modules.md)).

## Hard rule: no text

Nothing derived from the wording of the target Bible may be in the module or its conf: no words, excerpts, lemmas or
per-word hashes (a per-word hash can be reversed with a word list). The only text-derived value is the short per-verse
check below. Look through your database for this before you publish it.

## conf

```
[ExampleBibleStrongs]
DataPath=./modules/genbook/rawgenbook/examplebiblestrongs/
ModDrv=RawGenBook
Category=And Bible
Lang=fi
Version=1.0
Description=Strong's numbers for ExampleBible
About=...method, coverage, "not produced or endorsed by the translation's publisher"...
DistributionLicense=Creative Commons: BY 4.0
TextSource=...source credits, see below...
AndBibleMinimumVersion=<first app build that supports the format>
AndBibleProvidesStrongs=and-bible/strongs.sqlite3
AndBibleStrongsFor=ExampleBible
AndBibleStrongsForVersion=1.3
AndBibleStrongsMethod=manual
```

- `AndBibleStrongsFor`: initials of the target module, compared case-insensitively. The two modules may come from
  different repositories. One module serves exactly one target.
- `AndBibleStrongsForVersion`: the target version it was made from. Informative; the per-verse check decides.
- `AndBibleStrongsMethod`: how the numbers were made, for example `ai` or `manual`. Information only: the app does not
  read it. `About` tells the user in plain words.
- `AndBibleProvidesStrongs`: path relative to `DataPath`, same safety rules as collections.
- Credits required by the sources (for example "Original work of the Open Scriptures Hebrew Bible available at
  https://github.com/openscriptures/morphhb") are in `TextSource`, and `About` repeats them, because users see `About`.

## Database

SQLite, opened read-only.

```sql
CREATE TABLE meta  (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID;
```

- `meta`: `format` = `1` (a reader ignores a file with any other value), `target`, `targetVersion`, `tokenizer` = `1`,
  `createdBy`. Unknown keys are ignored.
- `verse.osisId`: verse id in the **target module's own versification**, e.g. `Gen.1.3`. Verses without tags are absent.
  Two linked verses, stored in the module as two consecutive verses with the same text, need the same row under both ids: a
  chapter shows the text once, under the first id, but a passage that starts at the second verse shows it under that one.
- `verse.chk`: first 4 bytes of SHA-256, as an unsigned big-endian integer, over the verse's tokens encoded as UTF-8 and
  joined with U+001F. If it does not match the installed text, the reader shows that verse **without** numbers.
  It catches text updates and any tokenizer difference alike.

### `tags`

Entries separated by `;`, ascending by token index:

```
entry   = index *("," index) "=" number *("+" number) ["/" morph *("+" morph)]
number  = primary ["~" base] ["?" [alternative *("|" alternative)]]
primary, base, alternative = ("H" / "G") 1*DIGIT        ; no leading zeros, no letter suffix
morph   = robinson                                    ; of a Greek number, e.g. N-NSF
        / oshm                                        ; of a Hebrew number, e.g. HC/Vqw3ms
robinson = 1*(UPPER / DIGIT) *("-" 1*(UPPER / DIGIT)) ; at least 3 characters
oshm    = ("H" / "A") part *("/" part)                ; Hebrew or Aramaic
part    = ("A" / "C" / "D" / "N" / "P" / "R" / "S" / "T") *(LOWER / DIGIT)
        / "V" (UPPER / LOWER) 1*(LOWER / DIGIT)
```

- `index`: 0-based token index. Several indexes mean one source word is spread over several tokens; each of the tokens
  gets the same numbers. A token index occurs in at most one entry.
- Several numbers (`+`): one token renders several source words. Finnish does this constantly (*maahansa* = land + his).
- **Greek numbering.** `primary` follows the KJV and ESV modules, which give some inflected forms their own number (G2258 "was").
  `~` adds the number of the dictionary form when it differs (`G2258~G1510`). Hebrew has no such split.
- `?` marks the preceding number uncertain, optionally with alternatives.
- The `/` part is present only when there is a morph for every number, in the same order. The first `/` after the numbers
  starts it; any later one belongs to a Hebrew code.
- **Hebrew and Aramaic codes** are those of the Open Scriptures Hebrew Bible, as the SWORD dictionary OSHM explains them. A code
  describes the **whole written word**, with its prefixes and suffixes: `HC/Vqw3ms` for "and he said", though the number is that
  of "say" alone. Take the `morph` attribute of the word unchanged. OSHM has no entries for many codes of a main part alone.
  Capital and small letters matter: `HVqp3ms` is qal, `HVQp3ms` qal passive.
- A code of the wrong kind for its number (a Robinson code for `H…`, a Hebrew one for `G…`) breaks the format.

Example, "Lamppu syttyi, ja valo tuli taloon.":
`0=H5216;1,4=H1961?H935;3=H216;5=H1004` (illustrative: it shows the syntax, not a checked alignment).

## Tokenizer 1

Input: the OSIS content of one verse, after the module's source filter and before AndBible adds anything. For a module with
`SourceType=OSIS` and well-formed verses this description is enough: the app repairs a verse that is not well-formed XML, or
drops its markup, before it counts the words. Avoid CDATA sections, whose end also ends a text node. The text of any other
source type (ThML, GBF, TEI, plain text) is first converted to OSIS by the app's filter for that type, and the words are
counted in the result, which is not described here.

1. Walk text nodes in document order. Skip everything inside `note`, `rdg`, `figure`, and `title` unless
   `canonical="true"`. Every other element is read, also `reference`.
2. Each text node is tokenized **on its own**; a token never crosses an element boundary. An XML comment ends a text node in
   the same way: `sun<!-- -->flower` is two tokens.
3. A token is a maximal match of `[\p{L}\p{M}\p{N}]+(['’\-‐‑][\p{L}\p{M}\p{N}]+)*`.
4. No case folding and no Unicode normalization.

## OSIS produced in memory

The reader wraps tokens in `<w>`; nothing is written to disk.

```xml
<w lemma="strong:H0216">valo</w>
<w lemma="strong:H01961 strong.unsure:H01961 strong.alt:H0935">tuli</w>
```

- Numbers are padded as in existing modules: `H` or `G`, and for Hebrew a leading `0` before the number.
- `strong.base:Z` gives the dictionary-form number, directly after the primary number it belongs to.
- `strong.unsure:X` repeats an uncertain primary number; `strong.alt:Y` lists its alternatives, directly after it.
- `morph="robinson:N-NSF"` for a Greek number and `morph="oshm:HC/Vqw3ms"` for a Hebrew one, when present. The OSHB module
  itself writes its codes with `oshm:`.
- JSword's lemma pattern reads only `strong:`, so search and "Find all occurrences" match the primary number, uncertain or
  not, and never an alternative.

## Greek form table

`kotlin-sword/src/embeddedResources/strongs-greek-forms.tsv` lists `form number, base number, Robinson codes`, for example
`G2258  G1510  V-IAI-1S V-IAI-3S`. It is bundled with the app. A form number can have several bases (G1492 is both "know" and
"saw"). The app uses it for the *Greek Strong's numbering* setting in Bibles without `strong.base:`; you can use it to
fill in `~`.

## Test cases

`kotlin-sword/src/commonTest/resources/strongs-addon/fixtures.json` holds verses of an invented text with the expected
tokens, `chk`, `tags` and `<w>` output. Run your own tokenizer against them: a check value that differs from the app's
hides every number of that verse. They cover `divineName` inside a word sequence, two words separated only by an element
boundary, a footnote in mid-sentence, canonical and non-canonical titles, hyphenated words, combining accents, repeated words,
one token with several numbers, uncertain numbers with and without alternatives, `~` alone and with `?`, and
morphology codes of both kinds.
`docs/addon-samples/make_strongs_sample.py` builds a Bible and its add-on from them.

## Details

1. The tag parser is strict and all-or-nothing per verse: indexes ascend strictly within an entry, entries ascend by their first index,
   numbers and indexes have no leading zeros, and the count of morph codes equals the count of numbers.
2. Each alternative gives its own `strong.alt:` item, and each morph code its own `robinson:` or `oshm:` prefix, separated by spaces.
3. Skipping is inherited: a canonical title or a `reference` inside a skipped element is skipped too.
4. A verse is shown without the add-on's numbers if an index is past its last token, or if the Bible gives that verse Strong's
   numbers of its own.

## Limits

An add-on can come from anyone, so the app sets limits:

1. `tags` has at most 10,000 characters. A verse with a longer value has no numbers.
2. The file is at most 16 MiB (a whole Bible needs about 5 MB). A larger one is not used.
3. `meta` and `verse` are ordinary tables: a file where either is a view or a virtual table, or has generated columns, is not
   used.
4. `chk` is stored as an integer and `tags` as text. A row with another type, or beyond the first 1,000 rows of a chapter,
   counts as absent.
5. A part of the file that cannot be read means only that its verses have no numbers. The add-on still counts as installed,
   and a search index made from the damaged file stays valid until the file is installed again.
6. `verse.osisId` has at most 100 bytes and the `format` value at most 20. A longer id counts as absent.
