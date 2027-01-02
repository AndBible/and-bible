# CSV Import/Export for Bible Bookmarks

AndBible now supports importing and exporting Bible bookmarks in CSV (Comma-Separated Values) format. This feature allows you to:

- **Backup your bookmarks** to external storage or cloud services
- **Share bookmarks** with other AndBible users
- **Migrate bookmarks** between devices
- **Bulk edit bookmarks** using spreadsheet applications
- **Import bookmarks** from other Bible study applications

## Quick Start

### Exporting Bookmarks

1. Open the **Bookmarks** activity from the main menu
2. Tap the **menu** button (three dots) in the action bar
3. Select **Export CSV**
4. Choose a location and filename for your export file
5. Tap **Save** to export your bookmarks

Or

1. Open Studypad
2. From Window menu, find item "Export as CSV"
3. Choose a location and filename for your export file
4. Tap **Save** to export your bookmarks


### Importing Bookmarks

1. Open the **Bookmarks** activity from the main menu
2. Tap the **menu** button (three dots) in the action bar
3. Select **Import CSV**
4. Browse and select your CSV file
5. Review the import results

## CSV Format Specification

AndBible uses **semicolon (`;`) separated** CSV format to handle commas that may appear in bookmark notes. The CSV file includes the following columns:

### Required Fields

A new bookmark needs a verse reference: one of these, or one of the other [methods](#verse-reference-methods).

| Column | Description | Example |
|--------|-------------|---------|
| `osisRef` | OSIS scripture reference (primary method) | `Gen.1.1-Gen.1.3` |
| `bibleRef` | Human-readable Bible reference | `Genesis 1:1-3` |

### Optional Fields

| Column          | Description                                     | Example                        |
|-----------------|-------------------------------------------------|--------------------------------|
| `id`            | Unique bookmark identifier                      | `12345`                        |
| `document`      | Bible translation/version                       | `ESV`                          |
| `book`          | OSIS book abbreviation                          | `Gen`                          |
| `document`      | Bible document initials                         | `KJV`                          |
| `chapterStart`  | Starting chapter number                         | `1`                            |
| `verseStart`    | Starting verse number                           | `1`                            |
| `chapterEnd`    | Ending chapter number                           | `1`                            |
| `verseEnd`      | Ending verse number                             | `3`                            |
| `ordinalStart`  | Starting verse ordinal number (KJVA)            | `4`                            |
| `ordinalEnd`    | Ending verse ordinal number (KJVA)              | `6`                            |
| `createdAt`     | Creation timestamp (ISO format)                 | `2025-01-15T10:30:00Z`         |
| `lastUpdatedOn` | Last modification timestamp                     | `2025-01-15T10:30:00Z`         |
| `startOffset`   | Text selection start position                   | `0`                            |
| `endOffset`     | Text selection end position                     | `25`                           |
| `labels`        | Label names separated by `;`, the field in quotes | `"Favorite;Study Notes"`     |
| `notes`         | Bookmark notes/comments                         | `Important passage for prayer` |
| `customIcon`    | Custom icon identifier                          | `star`                         |
| `wholeVerse`    | Bookmark covers whole verses (`true`) or a text selection (`false`) | `true`   |
| `versification` | Verse numbering system of the reference columns | `KJVA`                         |

`versification` is the last column of an export. It names the numbering that `osisRef`, `bibleRef` and the book/chapter/verse
columns are in; `ordinalStart` and `ordinalEnd` are KJVA whatever it says. Without it, or with an unknown name, the references
of a new bookmark are read as KJVA. There is one exception, for exports of older app versions: some verse mappings have been
corrected since, and when the ordinals of a row are the old ones of its reference in the versification of its `document`, the
reference is read in that versification. An existing bookmark keeps its own versification unless the row moves it (see
[below](#importing-over-existing-bookmarks)). Keep the column in an export you mean
to import again: without it, a psalm title that is a verse of its own can come back as the next verse, and a file cannot always
tell which verse an old ordinal means.

A row is imported as a text selection only when it has both `startOffset` and
`endOffset` and `wholeVerse` is not `true`. Without both offsets there is no selection to mark, so the bookmark covers whole
verses whatever the column says. If the column is missing, empty or not `true`/`false` (case is ignored), the offsets decide
for a new bookmark, and an existing bookmark (see below) keeps its setting.

### Importing over existing bookmarks

A row whose `id` is already in the app changes that bookmark; any other row creates a new one. A change touches only what the
file holds:

- A field whose column is not in the file stays as it is. Things that have no column (the place, indent and expanded state in
  Study Pads, playback settings, the format of the note) always stay. A file may even leave out the verse reference.
- A cell that is the same as in an export of the bookmark changes nothing. Importing a fresh export on the same device
  therefore changes nothing. A row that changes nothing is not counted as updated.
- An empty `notes` or `customIcon` cell removes the value. Empty `startOffset` and `endOffset` cells remove the text
  selection, and the bookmark then covers whole verses. So does a new verse reference in a file that has neither offset
  column: the old offsets do not fit another verse. An empty date, reference or `labels` cell is ignored.
- An empty `document` cell, or a document that is not installed on the device, is ignored: the bookmark keeps the one it has.
- `osisRef`, `bibleRef` and the book/chapter/verse columns are read in the bookmark's own versification, as the export writes
  them. In a new bookmark they are read in the versification the row names, or as KJVA.
- Changed ordinals move the bookmark. It then gets the reference in the versification the row names, when that is the same verse
  as the ordinals; otherwise it becomes a KJVA bookmark.
- `ordinalStart` and `ordinalEnd` win over the other reference columns when they mean another verse. To move a bookmark to another verse, change the ordinal
  columns or leave them out of the file; if they still have the old verse, a change in `osisRef` or `bibleRef` has no effect.
  The same goes for the other columns, in the order of the [methods](#verse-reference-methods): an unchanged `osisRef` wins
  over an edited `bibleRef`.
- To make a text selection of a whole-verse bookmark, set `wholeVerse` to `false` and fill both offsets. Offsets alone do not
  change it.
- `labels` is the full list: labels missing from it are removed from the bookmark and new ones are added. Labels that stay keep
  their place in the Study Pad. If the file has no `wholeVerse` column (exports of older app versions), the order of the labels
  means nothing: the bookmark keeps its primary label if that is still in the list.
- Labels are found by name. A label that was renamed in the app after the export is therefore created again under its old name,
  and replaces the renamed one on the bookmark.

## Verse Reference Methods

AndBible supports multiple ways to specify verse references in your CSV file. The import process tries these methods in order:

### 1. Ordinal Numbers (Recommended)
Use `ordinalStart` and `ordinalEnd` columns for the most reliable import:
```csv
ordinalStart;ordinalEnd
4;6
```
The example is Genesis 1:1-3. An ordinal is the position of the verse in the KJVA versification, in which the introductions of
the Bible, the testaments, the books and the chapters have a number too. If you write a file by hand, leave these columns out
and use a reference: when a row has both and they disagree, the ordinals win. When they agree and the row names its
`versification`, the bookmark gets the reference in that versification; otherwise an ordinal gives a KJVA bookmark. In a row for a
new bookmark, the ordinals that the reference had before a correction of the verse mappings count as agreeing too.

### 2. OSIS References
Use the `osisRef` column for standard OSIS format:
```csv
osisRef
Gen.1.1-Gen.1.3
```

### 3. Discrete Book/Chapter/Verse
Use separate columns for each component:
```csv
book;chapterStart;verseStart;chapterEnd;verseEnd
Gen;1;1;1;3
```

### 4. Bible References
Use the `bibleRef` column for human-readable references:
```csv
bibleRef
Genesis 1:1-3
```

## Labels and Categories

### Exporting Labels
- Labels are exported in the `labels` column, separated by semicolons (`;`). The semicolon also separates the columns, so a
  field with several labels is in double quotes
- Example: `"Favorite;Prayer;Study Notes"`
- The bookmark's primary label (the one that decides its highlight style) is written first

### Importing Labels
- Separate several labels with `;` and put the field in double quotes. A comma does not separate labels:
  `Favorite,Prayer` is one label with that name
- Labels that don't exist will be created automatically
- Label names are case-sensitive
- The first label in the field becomes the bookmark's primary label (for an existing bookmark, see also
  the file without a `wholeVerse` column above)
- Empty or whitespace-only labels are ignored, and an empty field leaves the labels of an existing bookmark alone
- New labels are assigned the default system color

## Sample CSV File

Here's an example of a complete CSV file:

```csv
osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon;wholeVerse;versification
Gen.1.1;Genesis 1:1;ESV;Gen;1;1;1;1;1;4;4;2025-01-15T10:30:00Z;2025-01-15T10:30:00Z;;;"Creation;Favorite";The first verse;;true;KJVA
John.3.16;John 3:16;ESV;John;3;16;3;16;2;33095;33095;2025-01-15T11:00:00Z;2025-01-15T11:00:00Z;;;"Salvation;Love";My favorite verse;;true;KJVA
```

## Tips and Best Practices

### For Exporting
- **Regular backups**: Export your bookmarks regularly to prevent data loss
- **Cloud storage**: Save exports to Google Drive, Dropbox, or other cloud services
- **Naming convention**: Use descriptive filenames like `andbible-bookmarks-2025-01-15.csv`

### For Importing
- **Backup first**: Always export existing bookmarks before importing
- **Test with small files**: Try importing a few bookmarks first to verify format
- **Check encoding**: Ensure your CSV file is saved in UTF-8 encoding
- **Review results**: Check the import summary for any errors or warnings

### For Editing
- **Use proper tools**: Excel, LibreOffice Calc, or Google Sheets work well
- **Preserve semicolons**: Don't change the semicolon separators to commas
- **Quote fields**: Enclose fields containing semicolons or quotes in double quotes
- **Date format**: Use ISO format (YYYY-MM-DDTHH:MM:SSZ) for timestamps

## Troubleshooting

### Common Import Errors

| Error | Cause | Solution |
|-------|-------|----------|
| "Could not determine verse range" | Missing or invalid verse reference | Ensure at least one verse reference method is provided |
| "Invalid OSIS reference" | Malformed OSIS format | Check OSIS reference syntax (e.g., `Gen.1.1`) |
| "Empty CSV file" | File has no content | Verify file contains headers and data |
| "Invalid data on line X" | Malformed CSV row | Check row formatting and field count |

### File Format Issues

- **Encoding problems**: Save CSV files in UTF-8 encoding
- **Separator issues**: Use semicolons (`;`) not commas (`,`) as separators
- **Quote handling**: Escape quotes in text fields by doubling them (`""`)
- **Line endings**: Use standard line endings (CRLF or LF)

### Performance Considerations

- **Large files**: Import may take longer for files with thousands of bookmarks
- **Memory usage**: Very large imports may require closing other apps
- **Storage space**: Ensure sufficient storage for both CSV file and bookmark data

## Technical Details

### Character Encoding
- CSV files must be UTF-8 encoded
- Supports international characters and symbols
- Handles special characters in notes and labels

### Date Format
- Timestamps use ISO 8601 format: `YYYY-MM-DDTHH:MM:SSZ`
- All times are stored in UTC timezone
- Missing timestamps default to current date/time in a new bookmark; an existing bookmark keeps its own

### Field Escaping
- Fields containing semicolons, quotes, or newlines are automatically quoted
- Quotes within fields are escaped by doubling: `"He said ""Hello"""`
- Newlines in notes are preserved within quoted fields

## Integration with Other Applications

### Spreadsheet Applications
- **Microsoft Excel**: Open CSV files directly, mind the semicolon separator
- **Google Sheets**: Import CSV and specify semicolon as delimiter
- **LibreOffice Calc**: Choose semicolon separator during import

### Bible Study Software
- Format may be compatible with other applications using OSIS references
- May require column mapping or format conversion
- Check target application's CSV import requirements

## Privacy and Security

- **Local processing**: All import/export operations happen locally on your device
- **No cloud transmission**: AndBible doesn't send your data to external servers
- **File permissions**: Choose secure storage locations for sensitive bookmarks
- **Backup encryption**: Consider encrypting exported files if they contain sensitive notes

## Support and Feedback

If you encounter issues with CSV import/export:

1. Check this documentation for troubleshooting tips
2. Visit the [AndBible Wiki](https://github.com/andbible/and-bible/wiki)
3. Report bugs on [GitHub Issues](https://github.com/AndBible/and-bible/issues)
4. Join discussions on the [AndBible Community](https://github.com/AndBible/and-bible/discussions)

---

*This feature was introduced in AndBible version 5.0.882. For older versions, consider using the backup/restore functionality in Settings.*
