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
