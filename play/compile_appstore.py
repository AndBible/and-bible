#  Copyright (c) 2026 Martin Denham, Tuomas Airaksinen and the And Bible contributors.
#
#  This file is part of And Bible (http://github.com/AndBible/and-bible).
#
#  And Bible is free software: you can redistribute it and/or modify it under the
#  terms of the GNU General Public License as published by the Free Software Foundation,
#  either version 3 of the License, or (at your option) any later version.
#
#  And Bible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
#  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
#  See the GNU General Public License for more details.
#
#  You should have received a copy of the GNU General Public License along with And Bible.
#  If not, see http://www.gnu.org/licenses/.
#
"""Render the App Store listing (fastlane `deliver` layout) from the Play sources.

Sibling of compile_description.py: same inputs (playstore-description.yml, description-translations/<play>.yml,
constants.yml, the plaintext template), output fastlane/metadata/ios/<asc-locale>/{name,subtitle,description,
keywords,promotional_text,support_url,marketing_url,privacy_url}.txt. release_notes.txt is not written here
(it comes from the release's changelog). Platform words (Android, Google Play, F-Droid, APK) are rewritten
neutral; scripts/release/check-store-texts.py enforces that none is left.

Only en-US gets the full listing from the English sources. A locale with
play/appstore-translations/<play-locale>.yml (subtitle_1, paragraph_1_1, promotional_text; written by the release
skill's translation step) gets its subtitle, promotional text and description rendered from it, without
neutralize(), which is English-only. Any other locale gets just the language-independent files (name, keywords,
URLs). Exits 1 when a rendered text breaks a limit.

appstore.yml `overrides.<asc-locale>` replaces what must differ on the App Store: `variables` (any
playstore-description.yml key, e.g. the platform sentence of paragraph_1_1, since Apple guideline 2.3.10 bans
other mobile platform names) and `fields` (name, subtitle, promotional_text, description).

Usage: python3 play/compile_appstore.py [--locales en-US,fi,...]   (default: all of store_locales.ASC_LOCALES)
"""
import argparse
import os
import re
import sys

import yaml

DIR = os.path.dirname(os.path.realpath(__file__))
sys.path.insert(0, os.path.join(DIR, "..", "scripts", "release"))
import store_locales  # noqa: E402

VAR = re.compile(r"\{\{\s*(\w+)\s*\}\}")
LIMITS = {"name": 30, "subtitle": 30, "promotional_text": 170, "description": 4000}


def _load(path):
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f.read()) or {}


def _nonempty(d):
    return {k: v for k, v in d.items() if isinstance(v, str) and v.strip() != ""}


def substitute(text, variables):
    """Replace {{var}} (also nested) like the jinja templates of compile_description.py do."""
    for _ in range(5):
        new = VAR.sub(lambda m: variables.get(m.group(1), m.group(0)), text)
        if new == text:
            break
        text = new
    return text


def neutralize(text):
    """Rewrite Android/Google Play/F-Droid/APK mentions so the text reads right on the App Store."""
    text = re.sub(r"\s*\(\s*APK\s*\)", "", text, flags=re.I)
    text = re.sub(r"(,|\s+and|\s+&)\s+F-Droid\b", "", text, flags=re.I)
    text = re.sub(r"\bF-Droid\s+(and|&)\s+", "", text, flags=re.I)
    text = re.sub(r"\s+(for|on)\s+Android\b", "", text, flags=re.I)
    text = re.sub(r"\b(?:the\s+)?Google Play\b", "the App Store", text, flags=re.I)
    text = re.sub(r"\bAndroid\b", "mobile", text, flags=re.I)
    text = re.sub(r"\b(F-Droid|APK)\b", "", text, flags=re.I)
    text = re.sub(r"[ \t]+([,.;:])", r"\1", text)
    text = re.sub(r"[ \t]{2,}", " ", text)
    return text


def render_locale(play_dir, play_locale, base, appstore, asc_locale):
    constants = _load(os.path.join(play_dir, "constants.yml"))
    template = open(os.path.join(play_dir, "full_description_template_plaintext.txt"), encoding="utf-8").read()
    variables = dict(base)
    fixes = os.path.join(play_dir, "description-translations", f"{play_locale}.yml")
    if os.path.exists(fixes):
        variables.update(_nonempty(_load(fixes)))
    variables.update(constants)
    ov = (appstore.get("overrides") or {}).get(asc_locale) or {}
    tr_path = os.path.join(play_dir, "appstore-translations", f"{play_locale}.yml")
    translated = _nonempty(_load(tr_path)) if os.path.exists(tr_path) else {}
    own_keys = ("subtitle", "promotional_text")
    if translated:   # the AI translation step's Apple wording: fields subtitle/promotional_text/keywords, rest = variables
        ov = {"variables": {k: v for k, v in translated.items() if k not in own_keys + ("keywords",)},
              "fields": {k: v for k, v in translated.items() if k in own_keys}}
    variables.update({k: v for k, v in (ov.get("variables") or {}).items() if isinstance(v, str)})   # "" allowed: blanks a key
    variables = {k: str(v).strip() for k, v in variables.items()}
    variables = {k: substitute(v, variables) for k, v in variables.items()}
    keywords = appstore.get("keywords", {})
    out = {
        "name": variables["title"],
        "subtitle": variables.get("subtitle_1", ""),
        "promotional_text": variables.get("short_description", ""),
        "description": re.sub(r"\n{3,}", "\n\n", substitute(template, variables)).strip(),
        "keywords": translated.get("keywords") or keywords.get(asc_locale) or keywords["en-US"],
        "support_url": appstore["support_url"],
        "marketing_url": appstore["marketing_url"],
        "privacy_url": appstore["privacy_url"],
    }
    for key in ("name", "subtitle", "promotional_text", "description"):
        if translated:   # translated text: neutralize() is English-only and would corrupt it
            if key in (ov.get("fields") or {}):
                out[key] = str(ov["fields"][key]).strip()
            continue
        if key in (ov.get("fields") or {}):   # an own App Store text (e.g. promotional_text: not the Play short text)
            out[key] = str(ov["fields"][key]).strip()
        out[key] = neutralize(out[key]).strip()
    if asc_locale != "en-US" and not translated:
        out = {k: v for k, v in out.items() if k not in ("subtitle", "promotional_text", "description")}
    for key in ("subtitle", "promotional_text"):
        if "subtitle" in out and (not out[key] or (translated and key not in (ov.get("fields") or {}))):
            raise RuntimeError(f"No {key} for {asc_locale}: set overrides.{asc_locale}.fields.{key} in appstore.yml")
    for key, text in out.items():
        if "{{" in text or "}}" in text:
            raise RuntimeError(f"Unresolved placeholder in {asc_locale}/{key}: {text}")
    return out


def render_appstore(play_dir, out_dir, asc_locales):
    """Write the listing files for each App Store locale; returns the problems found (limits)."""
    play_dir, out_dir = str(play_dir), str(out_dir)
    base = _nonempty(_load(os.path.join(play_dir, "playstore-description.yml")))
    base.update(_nonempty(_load(os.path.join(play_dir, "description-translations", "en-US.yml"))))
    appstore = _load(os.path.join(play_dir, "appstore.yml"))
    problems = []
    for asc in asc_locales:
        play = store_locales.ASC_LOCALES.get(asc, asc)
        texts = render_locale(play_dir, play, base, appstore, asc)
        os.makedirs(os.path.join(out_dir, asc), exist_ok=True)
        for key, text in texts.items():
            with open(os.path.join(out_dir, asc, f"{key}.txt"), "w", encoding="utf-8") as f:
                f.write(text)
            if key in LIMITS and len(text) > LIMITS[key]:
                problems.append(f"{asc}/{key}: {len(text)} > {LIMITS[key]}")
        if len(texts["keywords"].encode("utf-8")) > 100:
            problems.append(f"{asc}/keywords: over 100 bytes")
    return problems


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--locales", default=",".join(store_locales.ASC_LOCALES), help="comma-separated App Store locales (default: all)")
    ap.add_argument("--play-dir", default=DIR)
    ap.add_argument("--out", default=os.path.join(DIR, "..", "fastlane", "metadata", "ios"))
    args = ap.parse_args()
    locales = [x for x in args.locales.split(",") if x]
    problems = render_appstore(args.play_dir, args.out, locales)
    for p in problems:
        print("Too long:", p)
    print(f"Rendered App Store listing for: {', '.join(locales)}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
