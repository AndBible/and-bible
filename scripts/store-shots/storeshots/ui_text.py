"""UI anchor texts of the drivers, read from the app's own string resources.

A driver finds the app's controls by the text or content description the app shows, which is translated. Each anchor
maps to (source, resource key); the text comes from the same file the app reads for the language:
`app/src/main/res/values[-<code>]/strings.xml` (Android resource, falling back to `values/` like the app) or
`app/bibleview-js/src/lang/<file>.yaml` (BibleView, falling back to `default.yaml`). `plan` writes the resolved
texts into the plan JSON (`ui_text`), from which the Android driver and the XCUITest read them.
Missing translations fall back to English and are recorded in `FALLBACKS` (the sweep lists them; an English UI
string in a localized shot is a translation bug)."""
from __future__ import annotations

import re
import xml.etree.ElementTree as ET
from functools import lru_cache
from pathlib import Path

import yaml

from .errors import ShotError

_REPO = Path(__file__).resolve().parents[3]

# anchor -> (source, key)
ANCHORS: dict[str, tuple[str, str]] = {
    "more_options": ("android", "reading_toolbar_options"),       # content-desc of the toolbar overflow
    "workspaces_entry": ("android", "switch_to_workspace"),       # menu entry "Workspaces…" (prefix match)
    "beta_dismiss": ("android", "beta_notice_dismiss_until_update"),
    "release_dismiss": ("android", "release_notice_dont_show_again"),
    "close": ("android", "close"),
    "edit_labels": ("bibleview", "assignLabelsMenuEntry1"),
    "menu": ("android", "menu"),                                   # drawer button content-desc
    "find": ("android", "search"),                                 # drawer entry / search field
    "create_index": ("android", "index_create"),
    "bookmark_popup": ("bibleview", "addBookmark"),                # first action of the verse popup
    "workspace_current": ("android", "workspace_listing_with_current"),  # "%s (current)" row of the active workspace
    # iOS-only anchors (the XCUITest reads them from the plan too)
    "assign_labels_title": ("android", "assign_labels"),           # title of the label assignment sheet
    "choose_book": ("android", "choosePassageBookName"),           # title of the book chooser sheet (prefix)
    "creating_index": ("android", "creating_index_for"),           # progress sheet title, text before "%s"
    "creating_index_after": ("android", "creating_index_for"),     # ... and the text after "%s" (a short prefix
                                                                   # alone matches verse text, e.g. Chinese "为")
}

# Anchors whose resource is a format string: only the text before the first argument is the anchor.
_BEFORE_ARG = {"creating_index"}
_AFTER_ARG = {"creating_index_after"}

# App resource code -> BibleView yaml file name (lang_codes.py of the update-translations skill)
_VUE_FILE = {"iw": "he", "pt-rBR": "pt-BR", "zh-rCN": "zh-CN", "zh-rTW": "zh"}

FALLBACKS: set[tuple[str, str, str]] = set()  # (lang, source, key) that fell back to English


def _root(repo: Path | None) -> Path:
    return Path(repo) if repo else _REPO


def unescape_android(text: str) -> str:
    """Android resource string syntax: backslash escapes (\\' \\" \\n \\@ \\? \\uXXXX) and surrounding quotes."""
    if len(text) >= 2 and text[0] == '"' and text[-1] == '"':
        text = text[1:-1]
    text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), text)
    return re.sub(r"\\(.)", lambda m: "\n" if m.group(1) == "n" else m.group(1), text)


@lru_cache(maxsize=None)
def _android_strings(path: Path) -> dict[str, str]:
    if not path.exists():
        return {}
    out = {}
    for el in ET.parse(path).getroot().iter("string"):
        out[el.attrib["name"]] = unescape_android("".join(el.itertext()))
    return out


@lru_cache(maxsize=None)
def _yaml(path: Path) -> dict:
    return yaml.safe_load(path.read_text()) if path.exists() else {}


def _android_dir(lang: str) -> str:
    return "values" if lang == "en" else f"values-{lang}"


def lookup(source: str, key: str, lang: str, repo: Path | None = None) -> str:
    root = _root(repo)
    if source == "android":
        res = root / "app/src/main/res"
        text = _android_strings(res / _android_dir(lang) / "strings.xml").get(key)
        english = _android_strings(res / "values" / "strings.xml").get(key)
    elif source == "bibleview":
        lang_dir = root / "app/bibleview-js/src/lang"
        text = _yaml(lang_dir / f"{_VUE_FILE.get(lang, lang)}.yaml").get(key) if lang != "en" else None
        english = _yaml(lang_dir / "default.yaml").get(key)
    else:
        raise ShotError("ui_text", f"unknown source {source!r}")
    if english is None:
        raise ShotError("ui_text", f"{source} resource {key!r} does not exist in English")
    if text is None or text == "":
        if lang != "en":
            FALLBACKS.add((lang, source, key))
        return str(english)
    return str(text)


def ui_text(anchor: str, lang: str, repo: Path | None = None) -> str:
    """The text the app shows for `anchor` in `lang` (app resource code, e.g. de, pt-rBR, iw)."""
    if anchor not in ANCHORS:
        raise ShotError("ui_text", f"unknown anchor {anchor!r}")
    source, key = ANCHORS[anchor]
    text = lookup(source, key, lang, repo)
    if anchor in _BEFORE_ARG:
        text = re.split(r"%(?:\d\$)?s", text)[0].strip()
    elif anchor in _AFTER_ARG:
        text = re.split(r"%(?:\d\$)?s", text)[-1].strip()
    return text


def all_ui_text(lang: str, repo: Path | None = None) -> dict[str, str]:
    return {a: ui_text(a, lang, repo) for a in ANCHORS}


def register(sub) -> None:
    p = sub.add_parser("ui-text", help="print a language's driver anchor texts; exit 1 when one falls back to English")
    p.add_argument("--lang", required=True)
    p.set_defaults(handler=cmd_ui_text)


def cmd_ui_text(args) -> int:
    FALLBACKS.clear()
    for anchor, text in all_ui_text(args.lang).items():
        print(f"{anchor}: {text}")
    for lang, source, key in sorted(FALLBACKS):
        print(f"fallback to English: {lang} {source} {key}")
    return 1 if FALLBACKS else 0
