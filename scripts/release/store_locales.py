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
