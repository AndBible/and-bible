#!/usr/bin/env python3
"""Validate the store texts of a release (spec 2026-12-05-production-release-pipeline-design.md, 7.1).

Usage: check-store-texts.py --mode beta|production [--platform android|ios|both] [--version-code N] [--root DIR] [--locales asc,asc,...]

Reads fastlane/metadata/android/<play>/{title,short_description,full_description}.txt and
changelogs/<versionCode>.txt, and fastlane/metadata/ios/<asc>/*.txt. Prints one line per problem
`<path>: <problem>` (warnings carry `warning:`), exit 1 when there is an error.

beta: missing translations (locale folders, files) are warnings (English fallback); broken files are errors.
production: every Play locale with a full_description.txt needs the versionCode's changelog, every App Store
locale in store_locales.ASC_LOCALES needs all listing files and release_notes.txt.
"""
import argparse
import csv
import re
import xml.etree.ElementTree as ET
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import store_locales  # noqa: E402

APPLE_FILES = ["name", "subtitle", "description", "keywords", "promotional_text",
               "support_url", "marketing_url", "privacy_url", "release_notes"]
APPLE_LIMITS = {"name": 30, "subtitle": 30, "description": 4000, "promotional_text": 170, "release_notes": 4000}
PLAY_LIMITS = {"title": 30, "short_description": 80, "full_description": 4000}
CHANGELOG_LIMIT = 500
KEYWORDS_BYTES = 100
# Guideline 2.3.10: no names of other mobile platforms or alternative app marketplaces in metadata. Desktop
# systems (Windows, Linux, macOS) are not named by the rule and stay allowed.
APPLE_BANNED = ["Android", "Google Play", "Play Store", "F-Droid", "APK", "Microsoft Store", "Galaxy Store",
                "AppGallery", "Amazon Appstore", "Flathub", "Obtainium", "Accrescent"]
# Flathub quality guidelines and Microsoft Store listing limits (.claude/skills/release/references/stores.md)
FLATHUB_SUMMARY_MAX, FLATHUB_NAME_BELOW = 35, 20
MS_LIMITS = {"Description": 10000, "ShortDescription": 1000, "ReleaseNotes": 1500}
DESKTOP_BANNED = ["Google Play", "App Store", "Play Store", "F-Droid"]
METAINFO = Path("desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml")
MS_LISTING = Path("packaging/windows/store/listing.csv")
PLAY_BANNED = ["iPhone", "iPad", "App Store"]   # the Play changelog, shared with TestFlight/App Store notes
PLAY_LISTING_BANNED = ["App Store"]               # the listing itself may name Apple devices (6.0 is multiplatform)
# App Store guideline 3.1.1: no calls to action towards payment outside in-app purchase in the metadata
DONATION_RE = re.compile(r"github\.com/sponsors|shop\.andbible|paypal\.|patreon\.|buymeacoffee|ko-fi\.|/donate", re.I)
MARKERS = re.compile(r"\bTreasure of Scripture\b|\{\{|\}\}|\bTODO\b|\bTRANSLATE\b|\bFIXME\b|\bUNTRANSLATED\b|\bXXX\b")


# Apple texts must carry no Android wording in any inflection (fi Androidille, cs Androidu, ja Android向け), so
# "Android" is a prefix match; every other word is matched with ASCII-alphanumeric boundaries only, which also
# catches it next to CJK text. Only "Androids" (plural noun) is allowed.
ANDROID_ALLOWED = {"androids"}
ANDROID_RE = re.compile(r"(?<![A-Za-z0-9])android\w*", re.I)


# Android spelled in other scripts (Latin-boundary matching cannot see them; CJK/Indic/Arabic have no word breaks, so
# these match as substrings). Only forms in real use; Greek writes the Latin word.
NATIVE_ANDROID = re.compile("|".join([
    "андроид", "андроїд", "андроід", "アンドロイド", "안드로이드", "安卓", "安桌", "أندرويد", "اندرويد", "اندروید", "اینڈرائیڈ",
    "अँड्रॉइड", "अंड्रॉइड", "एंड्रॉइड", "אנדרואיד", "แอนดรอยด์", "ஆண்ட்ராய்டு", "ఆండ్రాయిడ్", "অ্যান্ড্রয়েড",
    "ანდროიდ", "အန်ဒရွိုက်", "ඇන්ඩ්‍රොයිඩ්", "ആൻഡ്രോയിഡ്", "ಆಂಡ್ರಾಯ್ಡ್", "ਐਂਡਰਾਇਡ", "એન્ડ્રોઇડ"]), re.I)


class Banned:
    def __init__(self, words, prefix=None):
        rest = [w for w in words if w != prefix]
        self.rest = re.compile(r"(?<![A-Za-z0-9])(" + "|".join(re.escape(w).replace(r"\ ", r"\s+") for w in rest) + r")s?(?![A-Za-z0-9])", re.I)
        self.prefix = prefix

    def search(self, text):
        if self.prefix:
            m = NATIVE_ANDROID.search(text)
            if m:
                return m
            for m in ANDROID_RE.finditer(text):
                if m.group(0).lower() not in ANDROID_ALLOWED:
                    return m
        return self.rest.search(text)


APPLE_RE, PLAY_RE = Banned(APPLE_BANNED, "Android"), Banned(PLAY_BANNED)
PLAY_LISTING_RE = Banned(PLAY_LISTING_BANNED)
LOCALE_DIR = re.compile(r"^[a-z]{2,3}(-[A-Za-z0-9]+)?$")


class Report:
    def __init__(self, root):
        self.root, self.errors, self.warnings = root, [], []

    def rel(self, p):
        return str(Path(p).relative_to(self.root))

    def error(self, p, msg):
        self.errors.append(f"{self.rel(p)}: {msg}")

    def warn(self, p, msg):
        self.warnings.append(f"{self.rel(p)}: warning: {msg}")

    def missing(self, p, msg, strict):
        (self.error if strict else self.warn)(p, msg)


def read_version_code(root):
    props = root / "version.properties"
    if props.exists():
        m = re.search(r"^versionCode=(\d+)\s*$", props.read_text(), re.M)
        if m:
            return int(m.group(1))
    return None


def check_text(rep, path, banned, limit=None, bytes_limit=None, soft=False, no_donation=False):
    """Validate one existing text file; returns its text. soft: problems are warnings, not errors."""
    emit = rep.warn if soft else rep.error
    text = path.read_text(encoding="utf-8")
    if not text.strip():
        emit(path, "empty")
        return text
    if limit is not None and len(text) > limit:
        emit(path, f"{len(text)} characters, limit {limit}")
    if bytes_limit is not None and len(text.encode("utf-8")) > bytes_limit:
        emit(path, f"{len(text.encode('utf-8'))} bytes, limit {bytes_limit}")
    m = banned.search(text)
    if m:
        emit(path, f"contains banned word '{m.group(0)}'")
    m = DONATION_RE.search(text) if no_donation else None
    if m:
        emit(path, f"contains donation link '{m.group(0)}' (not allowed in App Store texts)")
    m = MARKERS.search(text)
    if m:
        emit(path, f"placeholder or untranslated marker '{m.group(0)}'")
    return text


def check_play(rep, root, play_locales, vc, strict):
    base = root / "fastlane" / "metadata" / "android"
    for loc in play_locales:
        d = base / loc
        for name, limit in PLAY_LIMITS.items():
            f = d / f"{name}.txt"
            if f.exists():   # a beta promote uploads no Play listing, so a broken listing only warns there
                check_text(rep, f, PLAY_LISTING_RE, limit, soft=not strict)
        has_listing = (d / "full_description.txt").exists()
        if vc is None:
            continue
        cl = d / "changelogs" / f"{vc}.txt"
        if cl.exists():
            check_text(rep, cl, PLAY_RE, CHANGELOG_LIMIT)
        elif loc == "en-US":
            rep.error(cl, f"English changelog for versionCode {vc} is missing")
        elif has_listing:
            rep.missing(cl, f"changelog missing for locale {loc} (Play falls back to English)", strict)
        elif not d.exists():
            rep.missing(cl, f"locale {loc} has no Play listing", strict)


# App Store Connect refuses any whitespace but U+0020 in the app name and subtitle ("must not contain invalid
# whitespace characters"), e.g. the French narrow no-break space before a colon.
APPLE_PLAIN_SPACE_FILES = ("name", "subtitle")
ODD_WHITESPACE = re.compile(r"[^\S\n ]|[\u200b-\u200d\u2060\ufeff]")


def check_apple_locale(rep, d, strict):
    for name in APPLE_FILES:
        f = d / f"{name}.txt"
        if not f.exists():
            rep.missing(f, "missing", strict)
            continue
        text = check_text(rep, f, APPLE_RE, APPLE_LIMITS.get(name),
                          KEYWORDS_BYTES if name == "keywords" else None, no_donation=True)
        m = ODD_WHITESPACE.search(text.rstrip("\n")) if name in APPLE_PLAIN_SPACE_FILES else None
        if m:
            rep.error(f, f"whitespace U+{ord(m.group(0)):04X} is refused by App Store Connect; use a plain space")


def check_play_folders(rep, root):
    """Every folder supply sends must be a Play listing locale, or Play drops the whole edit."""
    base = root / "fastlane" / "metadata" / "android"
    if not base.is_dir():
        return
    for d in sorted(base.iterdir()):
        if d.is_dir() and d.name not in store_locales.PLAY_LISTING_LOCALES:
            rep.error(d, f"locale folder '{d.name}' is not a Play listing locale (Play refuses the whole edit); "
                         "map it in store_locales.PLAY_LOCALE_RENAMES or list it in PLAY_UNSUPPORTED")


def check_apple(rep, root, asc_locales, strict):
    base = root / "fastlane" / "metadata" / "ios"
    for asc in asc_locales:
        d = base / asc
        if d.is_dir():
            check_apple_locale(rep, d, strict)
        else:
            rep.missing(d, f"App Store locale {asc} missing", strict)
    if base.is_dir():  # extra locale folders are validated too, leniently; review_information etc. are ignored
        for d in sorted(base.iterdir()):
            if d.is_dir() and d.name not in asc_locales and LOCALE_DIR.match(d.name):
                check_apple_locale(rep, d, False)


def _word_problems(rep, path, label, text, banned):
    for hit, msg in ((banned.search(text), "banned word"), (MARKERS.search(text), "placeholder marker")):
        if hit:
            rep.error(path, f"{label} contains {msg} '{hit.group(0)}'")


def check_desktop(rep, root):
    """Flathub metainfo and Microsoft Store listing text; a file that does not exist is skipped."""
    banned = Banned(DESKTOP_BANNED)
    mi = root / METAINFO
    if mi.exists():
        try:
            comp = ET.parse(mi).getroot()
        except ET.ParseError as e:
            rep.error(mi, f"not well-formed XML: {e}")
            comp = None
    if mi.exists() and comp is not None:
        name = (comp.findtext("name") or "").strip()
        summary = (comp.findtext("summary") or "").strip()
        if len(summary) > FLATHUB_SUMMARY_MAX:
            rep.error(mi, f"summary is {len(summary)} characters, limit {FLATHUB_SUMMARY_MAX}")
        if summary.endswith("."):
            rep.error(mi, "summary ends with a full stop")
        if name and name.lower() in summary.lower():
            rep.error(mi, f"summary repeats the app name '{name}'")
        if len(name) >= FLATHUB_NAME_BELOW:
            rep.error(mi, f"name is {len(name)} characters, must be shorter than {FLATHUB_NAME_BELOW}")
        for tag in ("summary", "description"):
            el = comp.find(tag)
            text = "".join(el.itertext()) if el is not None else ""
            if not text.strip():
                rep.error(mi, f"{tag} is empty")
            _word_problems(rep, mi, tag, text, banned)
    ls = root / MS_LISTING
    if ls.exists():
        with open(ls, encoding="utf-8-sig", newline="") as f:
            for row in csv.DictReader(f):
                field, text = row.get("Field", ""), row.get("en", "")
                if field in MS_LIMITS and len(text) > MS_LIMITS[field]:
                    rep.error(ls, f"{field} is {len(text)} characters, limit {MS_LIMITS[field]}")
                if field in ("Description", "ShortDescription", "ReleaseNotes", "Title") and text:
                    _word_problems(rep, ls, field, text, banned)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["beta", "production"], required=True)
    ap.add_argument("--platform", choices=["android", "ios", "both", "desktop"], default="both",
                    help="android: Play texts only; ios: App Store texts and the English changelog (TestFlight What to Test); "
                         "desktop: Flathub metainfo and Microsoft Store listing (both runs these too when the files exist)")
    ap.add_argument("--version-code", type=int)
    ap.add_argument("--root", default=str(Path(__file__).resolve().parents[2]))
    ap.add_argument("--locales", help="App Store locales to require (default: store_locales.ASC_LOCALES)")
    args = ap.parse_args()
    root = Path(args.root)
    strict = args.mode == "production"
    vc = args.version_code or read_version_code(root)
    asc = args.locales.split(",") if args.locales else list(store_locales.ASC_LOCALES)
    required_play = {store_locales.ASC_LOCALES.get(a, a) for a in asc}
    android = root / "fastlane" / "metadata" / "android"
    play = set(required_play)
    if android.is_dir():
        play |= {d.name for d in android.iterdir() if (d / "full_description.txt").exists()}
    if args.locales:  # explicit locale set: do not demand the other Play listings
        play = required_play
    rep = Report(root)
    if args.platform in ("desktop", "both"):
        check_desktop(rep, root)
    if args.platform in ("android", "both"):
        check_play_folders(rep, root)
        check_play(rep, root, sorted(play), vc, strict)
    if args.platform in ("ios", "both"):
        check_apple(rep, root, asc, strict)
    if args.platform in ("ios", "both"):  # "What to Test" is the English changelog: it must also pass the Apple word ban
        cl = android / "en-US" / "changelogs" / f"{vc}.txt"
        if cl.exists():
            check_text(rep, cl, APPLE_RE, CHANGELOG_LIMIT)
        elif args.platform == "ios":
            rep.error(cl, f"English changelog for versionCode {vc} is missing (TestFlight What to Test)")
    for line in rep.warnings + rep.errors:
        print(line)
    print(f"check-store-texts ({args.mode}, {args.platform}, versionCode {vc}): "
          f"{len(rep.errors)} error(s), {len(rep.warnings)} warning(s)")
    return 1 if rep.errors else 0


if __name__ == "__main__":
    sys.exit(main())
