# Windows Store listing draft

`listing.csv` is derived from the Partner Center export
`listingData-9MZ52K1LQRBZ-1152921505702421518.csv` for Store ID `9MZ52K1LQRBZ`.
It preserves the exported rows and uses an explicit `en-us` column; `default`
is intentionally empty. English is the only authored Store locale. Other app UI
languages remain usable. Future translations should add locale columns based on
the reviewed English text.

This is a text draft, not a complete submission. In Partner Center, use
**Store listings -> Import listings -> Import .csv** to import the text. Once
screenshots exist, use folder import for the listing and its assets. A full
listing needs at least one genuine Windows screenshot; do not substitute Android
screenshots. First publication still takes place in Partner Center. Import and
acceptance have not been verified.

Before import, validate the CSV with a standard-library CSV reader: check the
header and row widths, exported Field/ID/Type values and order, uniqueness of
populated IDs, preservation of blank source rows, empty default cells, text limits,
and intentionally empty release notes,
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
is checked to be 1920x1080 RGB (`run.sh windows-check <dir>`); `run.sh windows-contact --left <ref dir> --right <dir>
--out <png>` makes a side-by-side review sheet.

Folder import layout: put `listing.csv` and the five PNGs side by side in one folder and import
that folder (Store listings -> Import listings -> Import folder). The CSV paths are then file
names relative to that folder. Captions are intentionally empty.

The release flow after the first publication (CI submits beta tags to the public submission or the Beta flight, as
`WINDOWS_STORE_BETA_TARGET` says, and production tags as an uncommitted submission) is described in `docs/desktop-release.md`, section "Microsoft Store".

The first submission (beta-1287) was made and is in certification; see
`docs/superpowers/plans/2026-11-28-windows-store-deployment.md` and the status note next to it. Translations remain future work.
