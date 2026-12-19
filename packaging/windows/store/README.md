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

Folder import layout: put `listing.csv` and the five PNGs side by side in one folder and import
that folder (Store listings -> Import listings -> Import folder). The CSV paths are then file
names relative to that folder. Captions are intentionally empty.

The release flow after the first publication (CI submits production tags, committed, to certification; beta tags go to the public submission or the Beta flight only
when `WINDOWS_STORE_BETA_TARGET` says so, and are not submitted by default) is described in `docs/desktop-release.md`, section "Microsoft Store".

The first submission (beta-1287) was made and is in certification; see
`docs/superpowers/plans/2026-11-28-windows-store-deployment.md` and the status note next to it. Translations remain future work.
