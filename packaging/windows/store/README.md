# Windows Store listing

The Store listing (description, short description, release notes and desktop screenshots of every language) is updated
by the workflow **Microsoft Store listing** (`.github/workflows/ms-store-listing.yml`) through the Partner Center
submission API; see `docs/desktop-release.md`, "Microsoft Store" -> "Store listing (texts and screenshots)". Its sources:

- `translations/<play-locale>.yaml`: `description`, `short_description`, `release_notes` (`en-US.yaml` is the English
  source, 46 other languages);
- `listing.csv`, English column: the fixed fields (titles, developer, copyright, license terms, search terms, the
  English features), the same in every language;
- `store-screenshots/windows/<lang>/NN-*.png` (submodule): a language without its own folder uses `windows/en/`.

Check the sources offline with `python3 scripts/release/ms_store_listing.py build --dry-run` (writes
`.local/store-listing/listing.json` and `images.zip`).

## CSV import (fallback)

`listing.csv` is derived from the Partner Center export
`listingData-9MZ52K1LQRBZ-1152921505702421518.csv` for Store ID `9MZ52K1LQRBZ`.
It preserves the exported rows and uses an explicit English column; `default`
is intentionally empty. Its Description, ShortDescription and ReleaseNotes rows are not used by the workflow (the
YAML files are). The CSV import in Partner Center (**Store listings -> Import listings -> Import .csv**, or folder
import with the PNGs beside the CSV) kept failing and is only a fallback for English if the API route is unavailable.

Before such an import, validate the CSV with a standard-library CSV reader: check the
header and row widths, exported Field/ID/Type values and order, uniqueness of
populated IDs, preservation of blank source rows, empty default cells, text limits,
asset paths and hardware fields. Check the description survives CSV roundtrip
with its paragraphs intact.

`partner-center.md` holds the answers for the other Partner Center pages (pricing,
properties, age rating, restricted-capability justifications, certification notes).

## Screenshots

Five genuine Windows screenshots (1920x1080, RGB PNG) live in the `store-screenshots` submodule
at `windows/en/`. They were captured by hand from the Store-identity MSIX in the Windows 11 VM
(`windows-vm` skill) with the demo content of `store-screenshots/demo-content/en/` (maximised
window, taskbar auto-hidden, English UI, light theme except `05-night-split`). The listing CSV
rows `DesktopScreenshot1..5` name the files without a directory.

### Capturing them with the script (all languages)

`scripts/store-shots/windows-capture.sh` captures the same five scenes per language in the container's Windows 11 VM
(`windows-vm` skill; never beside the Android emulator) and writes `store-screenshots/windows/<lang>/NN-<shot>.png`
(`<lang>` is the app locale code of `store-screenshots/demo-content/`, e.g. `fi`, `pt-rBR`, `zh-rCN`):

```bash
# the Store-identity MSIX: the andbible-desktop-windows-x64-msix artifact of a Desktop run
mkdir -p .local/store-shots-windows/msix
gh run download <run id> -R AndBible/and-bible -n andbible-desktop-windows-x64-msix -D "$PWD/.local/store-shots-windows/msix"
scripts/store-shots/windows-capture.sh --lang en,fi          # a list, one VM boot
scripts/store-shots/windows-capture.sh --group 2/3           # the 2nd of 3 disjoint groups of the Store languages
scripts/store-shots/run.sh windows-langs [--group k/n]       # which languages a group holds
```

One boot serves the whole list; each language takes about 6 minutes (one app start per shot). A language's PNGs are
written together once all its shots succeeded, and languages already complete in the output are skipped, so a rerun
after a failure continues where it stopped (`--force` recaptures). `--out <dir>` writes elsewhere (for a review run),
`--keep-vm` leaves the VM running. The script logs on at the console, registers the unpacked MSIX under a
`\WindowsApps\` path (developer mode; the app then behaves as the Store build), hides the pointer and the taskbar,
and starts the app once per shot with a fresh profile: the demo databases with the shot's workspace current and
`device-settings.properties` with `locale_pref` (the UI language) and manual night mode for `night-split`. The verse
popup of `bookmarks-labels` is opened by a click on the verse's first word through WebView2's DevTools port. Each PNG
is checked to be 1920x1080 RGB (`run.sh windows-check <dir>`); a shot that fails at the maximise step or the verse click
leaves the VM screen at that moment in `$STORE_SHOTS_WORK/diag/<lang>-<shot>-*.png`; `run.sh windows-contact --left <ref dir> --right <dir>
--out <png>` makes a side-by-side review sheet.

Folder import layout: put `listing.csv` and the five PNGs side by side in one folder and import
that folder (Store listings -> Import listings -> Import folder). The CSV paths are then file
names relative to that folder (CSV fallback only). Captions are intentionally empty.
Localized captures go to `windows/<lang>/` (Play code, Store code or short code) and are picked up by the workflow.

The release flow after the first publication (CI submits production tags, committed, to certification; beta tags go to the public submission or the Beta flight only
when `WINDOWS_STORE_BETA_TARGET` says so, and are not submitted by default) is described in `docs/desktop-release.md`, section "Microsoft Store".

The first submission (beta-1287) was published; history in
`docs/superpowers/plans/2026-11-28-windows-store-deployment.md` and the status note next to it.
