"""Locale tables for the store text tooling (renderer and validator).

ASC_LOCALES maps App Store Connect locale codes (the folder names of fastlane `deliver`:
fastlane/metadata/ios/<asc-locale>/) to the Play locale folder of fastlane/metadata/android/ that holds
the same language. Only languages that App Store Connect offers for metadata and that the app has a Play
listing for are listed; the others (e.g. Lithuanian, Kazakh, Swahili, Tamil) get no App Store listing.
"""

ASC_LOCALES = {
    "en-US": "en-US",
    "fi": "fi-FI",
    "de-DE": "de-DE",
    "fr-FR": "fr-FR",
    "es-ES": "es-ES",
    "pt-BR": "pt-BR",
    "pt-PT": "pt-PT",
    "it": "it-IT",
    "nl-NL": "nl-NL",
    "da": "da-DK",
    "no": "no-NO",
    "sv": "sv-SE",
    "pl": "pl-PL",
    "ru": "ru-RU",
    "uk": "uk",
    "tr": "tr-TR",
    "cs": "cs-CZ",
    "el": "el-GR",
    "hu": "hu-HU",
    "ro": "ro",
    "sk": "sk",
    "hr": "hr",
    "ca": "ca",
    "ar-SA": "ar",
    "he": "iw-IL",
    "hi": "hi-IN",
    "id": "id",
    "ms": "ms-MY",
    "th": "th",
    "vi": "vi",
    "ja": "ja-JP",
    "ko": "ko-KR",
    "zh-Hans": "zh-CN",
    "zh-Hant": "zh-TW",
}

PLAY_TO_ASC = {play: asc for asc, play in ASC_LOCALES.items()}


def asc_to_play(asc: str) -> str:
    return ASC_LOCALES[asc]


def play_to_asc(play: str) -> str:
    return PLAY_TO_ASC[play]


# Locale codes Google Play accepts for a store listing (Play Console, "Add translations"; the folder names of fastlane
# `supply`). `supply` sends every folder of fastlane/metadata/android/; one unknown code ("yue", "eo") makes Play answer
# "<code> - Invalid request" and drop the whole edit. PLAY_LOCALE_RENAMES maps a translation that Play knows under
# another code; PLAY_UNSUPPORTED lists translations that get no Play listing at all.
PLAY_LISTING_LOCALES = frozenset("""
    af am ar az-AZ be bg bn-BD ca cs-CZ da-DK de-DE el-GR en-AU en-CA en-GB en-IN en-SG en-US en-ZA es-419 es-ES es-US
    et eu-ES fa fa-AE fa-AF fa-IR fi-FI fil fr-CA fr-FR gl-ES gu hi-IN hr hu-HU hy-AM id is-IS it-IT iw-IL ja-JP ka-GE kk
    km-KH kn-IN ko-KR ky-KG lo-LA lt lv mk-MK ml-IN mn-MN mr-IN ms ms-MY my-MM ne-NP nl-NL no-NO pa pl-PL pt-BR pt-PT rm
    ro ru-RU si-LK sk sl sq sr sv-SE sw ta-IN te-IN th tr-TR uk ur vi zh-CN zh-HK zh-TW zu
""".split())

PLAY_LOCALE_RENAMES = {"yue": "zh-HK"}  # Cantonese (traditional script) -> Chinese (Hong Kong)

PLAY_UNSUPPORTED = frozenset({"eo"})


# Microsoft Store listing languages (Partner Center) for the Play locales of
# packaging/windows/store/translations/<play>.yaml: Play locale -> (listing key the submission API gets for a new
# listing, other codes of the same language). Every key is in Microsoft's supported-language table
# (learn.microsoft.com/windows/apps/publish/publish-your-app/msix/app-package-requirements, "Supported languages",
# checked 2026-12-19); all 47 Play locales have one. An existing listing under any of the codes (for example `en`
# instead of `en-us`) is updated in place instead of getting a second listing. Serbian is the Cyrillic translation,
# Norwegian is Bokmål, Play's iw-IL is Hebrew (he).
MS_STORE_LOCALES = {
    "af": ("af-za", ("af",)),
    "ar": ("ar-sa", ("ar",)),
    "bg": ("bg-bg", ("bg",)),
    "bn-BD": ("bn-bd", ("bn",)),
    "ca": ("ca-es", ("ca",)),
    "cs-CZ": ("cs-cz", ("cs",)),
    "da-DK": ("da-dk", ("da",)),
    "de-DE": ("de-de", ("de",)),
    "el-GR": ("el-gr", ("el",)),
    "en-US": ("en-us", ("en",)),
    "es-ES": ("es-es", ("es",)),
    "et": ("et-ee", ("et",)),
    "fi-FI": ("fi-fi", ("fi",)),
    "fil": ("fil-ph", ("fil", "fil-latn")),
    "fr-FR": ("fr-fr", ("fr",)),
    "hi-IN": ("hi-in", ("hi",)),
    "hr": ("hr-hr", ("hr",)),
    "hu-HU": ("hu-hu", ("hu",)),
    "id": ("id-id", ("id",)),
    "it-IT": ("it-it", ("it",)),
    "iw-IL": ("he-il", ("he",)),
    "ja-JP": ("ja-jp", ("ja",)),
    "ko-KR": ("ko-kr", ("ko",)),
    "lt": ("lt-lt", ("lt",)),
    "ms-MY": ("ms-my", ("ms",)),
    "ne-NP": ("ne-np", ("ne",)),
    "nl-NL": ("nl-nl", ("nl",)),
    "no-NO": ("nb-no", ("nb", "no", "no-no")),
    "pl-PL": ("pl-pl", ("pl",)),
    "pt-BR": ("pt-br", ()),
    "pt-PT": ("pt-pt", ("pt",)),
    "ro": ("ro-ro", ("ro",)),
    "ru-RU": ("ru-ru", ("ru",)),
    "sk": ("sk-sk", ("sk",)),
    "sl": ("sl-si", ("sl",)),
    "sr": ("sr-cyrl-rs", ("sr-cyrl",)),
    "sv-SE": ("sv-se", ("sv",)),
    "sw": ("sw-ke", ("sw",)),
    "ta-IN": ("ta-in", ("ta",)),
    "te-IN": ("te-in", ("te",)),
    "th": ("th-th", ("th",)),
    "tr-TR": ("tr-tr", ("tr",)),
    "uk": ("uk-ua", ("uk",)),
    "ur": ("ur-pk", ("ur",)),
    "vi": ("vi-vn", ("vi",)),
    "zh-CN": ("zh-cn", ("zh-hans", "zh-hans-cn")),
    "zh-TW": ("zh-tw", ("zh-hant", "zh-hant-tw")),
}


# Play folder -> Android resource code the Windows screenshot capture names its folders after (iw-IL -> iw,
# pt-BR -> pt-rBR, sr -> b+sr+RS, in -> id). Kept here so the credentialed workflow job, which checks out only
# scripts/release, needs nothing from scripts/store-shots; tests/test_ms_store_listing.py keeps it in sync with
# storeshots.locales.ANDROID_LOCALES.
ANDROID_FOLDER = {
    "en-US": "en",
    "ar": "ar",
    "bg": "bg",
    "ca": "ca",
    "cs-CZ": "cs",
    "da-DK": "da",
    "de-DE": "de",
    "el-GR": "el",
    "es-ES": "es",
    "fi-FI": "fi",
    "fr-FR": "fr",
    "hi-IN": "hi",
    "hr": "hr",
    "hu-HU": "hu",
    "it-IT": "it",
    "iw-IL": "iw",
    "ja-JP": "ja",
    "ko-KR": "ko",
    "nl-NL": "nl",
    "pl-PL": "pl",
    "pt-PT": "pt",
    "pt-BR": "pt-rBR",
    "ro": "ro",
    "ru-RU": "ru",
    "sv-SE": "sv",
    "th": "th",
    "tr-TR": "tr",
    "uk": "uk",
    "vi": "vi",
    "zh-CN": "zh-rCN",
    "zh-TW": "zh-rTW",
    "af": "af",
    "sr": "b+sr+RS",
    "bn-BD": "bn",
    "eo": "eo",
    "et": "et",
    "fil": "fil",
    "id": "in",
    "lt": "lt",
    "ms-MY": "ms",
    "no-NO": "nb",
    "ne-NP": "ne",
    "sk": "sk",
    "sl": "sl",
    "sw": "sw",
    "ta-IN": "ta",
    "te-IN": "te",
    "ur": "ur",
}
