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

Folder import layout: put `listing.csv` and the five PNGs side by side in one folder and import
that folder (Store listings -> Import listings -> Import folder). The CSV paths are then file
names relative to that folder (CSV fallback only). Captions are intentionally empty.
Localized captures go to `windows/<lang>/` (Play code, Store code or short code) and are picked up by the workflow.

The release flow after the first publication (CI submits production tags, committed, to certification; beta tags go to the public submission or the Beta flight only
when `WINDOWS_STORE_BETA_TARGET` says so, and are not submitted by default) is described in `docs/desktop-release.md`, section "Microsoft Store".

The first submission (beta-1287) was published; history in
`docs/superpowers/plans/2026-11-28-windows-store-deployment.md` and the status note next to it.
