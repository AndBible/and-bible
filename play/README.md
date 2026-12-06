# play/

Store listing sources and renderers.

- `compile_description.py`: renders the Play listing (`fastlane/metadata/android/<locale>/`) from
  `playstore-description.yml` and `description-translations/<locale>.yml`.
- `compile_appstore.py`: renders the App Store listing (`fastlane/metadata/ios/<asc-locale>/`) from the same
  sources plus `appstore.yml` (URLs, keywords). Only en-US gets name, subtitle, description and promotional text;
  other locales get just the language-independent files (name, keywords, URLs). Their translated subtitle,
  description and promotional text come from the AI translation step of the release skill, not from this script.
  `release_notes.txt` is never rendered here.
- `make release-texts` renders en-US and runs `scripts/release/check-store-texts.py --mode production`.
