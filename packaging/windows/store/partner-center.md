# Partner Center answer sheet

Answers for the Microsoft Store product `9MZ52K1LQRBZ` ("AndBible: Bible Study", publisher Sykerö Software), in the
order of the submission pages. The maintainer enters them in Partner Center; items marked **confirm** are proposals
that need the maintainer's decision. Partner Center page names change over time; match by content.

## Pricing and availability

- Markets: all markets.
- Visibility: public, discoverable in the Store.
- Pricing: free. No free trial, no sale pricing, no add-ons.
- Schedule: release as soon as the submission passes certification (manual publish is set per submission when we want
  to hold one).
- Organizational licensing: Store-managed (online) licensing on (default); organization-managed (offline) licensing
  off, so organizations get updates through the Store. Base price: Free.

## Properties

- Category: Books + reference, subcategory Reference. Secondary category: Education.
- Privacy policy URL: `https://andbible.org/privacy/`
- Website: `https://andbible.org`
- Support contact info: `https://andbible.org/docs/support/` (email on that page: help.andbible@gmail.com). Phone and
  address: empty (optional for a free product).
- Product declarations:
  - OneDrive backup of app data, record/broadcast clips, alternate drives: Partner Center defaults (package data is not
    where AndBible keeps its data; `%APPDATA%\AndBible` is outside the package).
  - Accessibility tested, purchases outside Store commerce, pen and ink: unchecked.
  - Generative AI features: checked. The optional AI assistant is off by default; the user enables it with their own
    API key for an external provider they choose, which generates the content.
- System requirements: leave empty (no measured minimums). Touch/pen/keyboard/mouse: none required.
- Display mode / input: defaults.

## Age ratings (IARC questionnaire)

Category: reference/educational app, not a game. Proposed answers (**confirm** each):

- Violence, fear, sexuality, nudity, drugs, alcohol, tobacco, gambling, crude humor: no. Bible text itself is
  reference content; if the questionnaire asks about historical or religious texts describing violence, answer that
  the app displays published religious texts (ratings usually stay low for reference apps).
- Users interact or communicate with each other: no. Sharing content with other users: no (sync is between the
  user's own devices through a storage service the user chooses).
- Shares the user's location: no.
- Digital purchases: no.
- Unrestricted internet access / web browser: no general browser. The app downloads documents from module
  repositories and can open links in the system browser.
- Generated / uncontrolled content: the optional AI assistant generates text with an external AI provider that the
  user configures with their own API key. Answer "yes" only if the questionnaire asks about AI-generated or
  uncontrolled content; describe it as above.

## Packages

- Upload the MSIX from the GitHub Actions artifact `andbible-desktop-windows-x64-msix` of a `beta-*` or
  `production-*` tag built after the Store identity change (Identity `SykerSoftware.AndBibleBibleStudy`, Publisher
  `CN=0BD0F79B-515F-4A81-8416-B8A107ED0154`).
- Device families: Windows 10/11 Desktop only, x64.

## Restricted capabilities justification

- `runFullTrust`: AndBible is a Win32 desktop application (Kotlin/JVM with Compose Multiplatform, packaged with
  jpackage) and runs as a full-trust desktop process. It uses the system WebView2 runtime to render Bible text.
- `unvirtualizedResources`: the Store edition reads and writes the same user data folder
  (`%APPDATA%\AndBible`) as AndBible's MSI and portable editions, so users who move between editions keep their
  downloaded Bibles, notes, bookmarks and settings. File system write virtualization is disabled for that reason. The
  app writes only its own folder.

## Store listing

- Start from a fresh Partner Center export (Store listings -> Export listings): the import accepts only its own format
  (UTF-8 with BOM, CRLF, language column `en`). Copy our values from `listing.csv` into the export and import the CSV.
- The import refused the CSV with screenshot paths (bare file names next to the CSV, 2026-11-28; text-only import of
  the same file succeeded). Add the screenshots from `store-screenshots/windows/en/` by hand under Store listings ->
  English -> Screenshots -> Desktop, in file-name order, captions empty.
- Language: English only for now.
- Short title `AndBible`, voice title `And Bible`, copyright, "Developed by" (AndBible Open Source Project) and the GPLv3
  additional license terms: values in `listing.csv`. "What's new" stays empty for the first release.

## Notes for certification

```
AndBible is an offline-first Bible study app. No account or sign-in is needed.

On first start the app offers to download documents (Bibles, commentaries, dictionaries) from public module
repositories; please download at least one Bible (for example the King James Version, "KJV") to see the reading
view. After that, reading works offline.

The AI assistant is optional and inactive by default. It needs the user's own API key for an external provider;
no key is included.

The app shares its data folder (%APPDATA%\AndBible) with the MSI edition of the same app, which is why
file system write virtualization is disabled (unvirtualizedResources).
```
