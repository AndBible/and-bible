"""Automated text checks on captured shots (`run.sh check-shots --lang <lang> [--target T]`).

Per shot the drivers save side files next to the raw capture: Android `<shot>.xml` (uiautomator dump) and
`<shot>.web.txt` (the WebView's `document.body.innerText`), iOS `<shot>.tree.txt` (the app's accessibility tree,
`app.debugDescription`). Checks (hard = error):
- English UI text in a non-English shot: a UI node whose text equals an English string resource that differs in the
  language (strings equal in both languages and short strings are ignored)  -> error naming the string.
- English demo-content (note text) in the WebView text of a non-English shot -> error.
- Clipped text: a node whose bounds leave the screen, or text ending in an ellipsis that is not a resource's own
  -> warning.
- Caption glyph coverage: every caption character exists in the caption font's cmap (no tofu) -> error.
Results go to `.local/store-shots/<lang>/checks.json`."""
from __future__ import annotations

import json
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

import yaml
from fontTools.ttLib import TTCollection, TTFont

from .android_actions import is_index_banner
from .errors import ShotError
from .i18n_check import Problem
from .ui_text import _android_strings, _REPO, _android_dir

# Words/names that stay English in every language (product names, module abbreviations).
PRODUCT_NAMES = {"AndBible", "StudyPad", "Bible Study", "Strong's", "Strongs"}
MIN_LEN = 4  # shorter English strings (Find, Menu, Gen) are too ambiguous to flag


@lru_cache(maxsize=None)
def english_only_strings(lang: str, repo: Path | None = None) -> frozenset[str]:
    """English resource values that the language translates differently: seeing one in a shot means a missing
    translation (or an untranslated resource falling back to English)."""
    res = Path(repo or _REPO) / "app/src/main/res"
    en = _android_strings(res / "values" / "strings.xml")
    tr = _android_strings(res / _android_dir(lang) / "strings.xml")
    out = set()
    for key, value in en.items():
        v = value.strip()
        if len(v) < MIN_LEN or v in PRODUCT_NAMES or "%" in v or tr.get(key, v).strip() == v:
            continue
        out.add(v)
    return frozenset(out)


def _node_texts(xml: str) -> list[ET.Element]:
    return [n for n in ET.fromstring(xml.encode()).iter("node")]


def _bounds(n: ET.Element) -> tuple[int, int, int, int]:
    return tuple(map(int, re.findall(r"-?\d+", n.attrib.get("bounds", "[0,0][0,0]"))))  # type: ignore[return-value]


# App translation gaps seen in shots and reported to the maintainer instead of fixed here (no app changes in this task):
# BibleView's verseMyNotes is still the English "My Notes" in fil.yaml. ca has no Bible of its own: the English NASB
# word "Light" in a Bible window is content, not UI.
KNOWN_GAPS = {("fil", "My Notes"), ("ca", "Light")}


def check_android_dump(xml: str, lang: str, screen: tuple[int, int], repo: Path | None = None) -> list[Problem]:
    out: list[Problem] = []
    english = english_only_strings(lang, repo) if lang != "en" else frozenset()
    own = set(_android_strings(Path(repo or _REPO) / "app/src/main/res" / _android_dir(lang) / "strings.xml").values())
    for n in _node_texts(xml):
        x1, y1, x2, y2 = _bounds(n)
        visible = x2 > x1 and y2 > y1  # a zero-area node (the WebView's hidden action labels) is not on screen
        for attr in ("text", "content-desc"):
            text = n.attrib.get(attr, "").strip()
            if visible and text and text in english and (lang, text) not in KNOWN_GAPS:
                out.append(Problem("error", "dump", f"English UI text {text!r} in a {lang} shot"))
        text = n.attrib.get("text", "").strip()
        x1, y1, x2, y2 = _bounds(n)
        if text and x2 > x1 and y2 > y1 and (x1 < 0 or x2 > screen[0]):
            # only horizontal overflow: text scrolled off the bottom/top of a page is normal
            out.append(Problem("warning", "dump", f"text {text[:40]!r} leaves the screen: [{x1},{y1}][{x2},{y2}]"))
        if text.endswith(("…", "...")) and text not in own and text not in english:
            out.append(Problem("warning", "dump", f"possibly clipped text {text!r}"))
    return out


def check_android_pages(xml: str, web_text: str, lang: str, search: bool, initials: set[str],
                        repo: Path | None = None) -> list[Problem]:
    """Error pages and transient states a store shot must not show: the BibleView "passage not found in <module>" notice
    (its text names the module's initials), and, for the search shot, the index prompt or the index progress banner."""
    from .ui_text import ui_text
    out: list[Problem] = []
    prefix = ui_text("creating_index", lang, repo)
    suffix = ui_text("creating_index_after", lang, repo)
    create = ui_text("create_index", lang, repo).strip()
    for n in _node_texts(xml):
        x1, y1, x2, y2 = _bounds(n)
        text = n.attrib.get("text", "").strip()
        if not text or not (x2 > x1 and y2 > y1) or text.startswith("BibleView-"):
            continue
        if len(text) < 200 and any(i in text and len(text) > len(i) + 12 for i in initials):  # a sentence, not a module pill
            out.append(Problem("error", "dump", f"passage-not-found notice: {text[:60]!r}"))
        if search and is_index_banner(text, prefix, suffix):
            out.append(Problem("error", "dump", "search shot shows the index progress banner"))
        if search and text == create and len(create) >= 2:
            out.append(Problem("error", "dump", "search shot shows the index-creation prompt"))
    if search and len(prefix) >= 4 and prefix in web_text:
        out.append(Problem("error", "webview", "search shot shows the index progress banner"))
    return out


def check_ios_tree(tree: str, lang: str, repo: Path | None = None) -> list[Problem]:
    """`app.debugDescription` lines carry `label: 'Text'`; same English-string rule as the Android dump, but the
    descendants of a WebView are skipped (they are the Bible text and notes: KJV words like 'Light' are content)."""
    out: list[Problem] = []
    if lang == "en":
        return out
    english = english_only_strings(lang, repo)
    web_indent: int | None = None
    for line in tree.splitlines():
        indent = len(line) - len(line.lstrip(" "))
        if web_indent is not None and indent > web_indent:
            continue
        web_indent = indent if line.lstrip(" →").startswith("WebView") else None
        m = re.search(r"label: '([^']*)'", line)
        if m and m.group(1).strip() in english:
            out.append(Problem("error", "tree", f"English UI text {m.group(1).strip()!r} in a {lang} shot"))
    return out


def plain_note_texts(content: dict) -> list[str]:
    texts = []
    for b in content.get("bookmarks", []):
        if b.get("note"):
            texts.append(_plain(b["note"]))
    for pad in content.get("studypads", []):
        for e in pad.get("entries", []):
            if "text" in e:
                texts.append(_plain(e["text"]))
    return [t for t in texts if len(t) >= 20]


def _plain(html: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", html)).strip()


def check_web_text(web_text: str, lang: str, en_content: dict, content: dict) -> list[Problem]:
    """English note/StudyPad text in the WebView text of a non-English shot (a language whose translation
    equals the English text is excluded: nothing to tell apart)."""
    if lang == "en":
        return []
    squash = lambda t: re.sub(r"\s+", " ", t)
    page = squash(web_text)
    own = {squash(t) for t in plain_note_texts(content)}
    out = []
    for text in plain_note_texts(en_content):
        t = squash(text)
        if t in own:
            continue
        # compare a stable prefix: the page may cut or reflow the end of a long note
        if t[:40] in page:
            out.append(Problem("error", "webview", f"English demo text in a {lang} shot: {t[:50]!r}"))
    return out


def _unmarked(text: str) -> str:
    """Lower case without combining marks (Arabic and Hebrew Bibles are vocalized, the typed search word is not)."""
    import unicodedata
    return "".join(c for c in unicodedata.normalize("NFD", text.lower()) if unicodedata.category(c) != "Mn")


def dump_texts_without_search_field(xml: str, query: str | None) -> str:
    """The text and content-desc of every node of an Android dump except the search field (an EditText, or a node whose
    text is exactly the query): the field always holds the query, so it proves nothing about the results."""
    out = []
    for n in ET.fromstring(xml.encode()).iter("node"):
        text = n.attrib.get("text", "")
        if n.attrib.get("class", "").endswith("EditText") or (query and text.strip() == query):
            continue
        out += [text, n.attrib.get("content-desc", "")]
    return "\n".join(out)


def check_search_results(web_text: str, query: str | None, field_hits: int = 0) -> list[Problem]:
    """The search shot must show results: the search word occurs in the page text (the Bible text of the language's
    module contains it). A word that is not in the Bible gives an empty result page. `field_hits` is how many of the
    occurrences in `web_text` are the search field itself (an iOS tree lists it once; the Android dump text is
    passed without the field)."""
    if not query:
        return []
    if _unmarked(web_text).count(_unmarked(query)) - field_hits < 1:
        return [Problem("error", "webview", f"search word {query!r} not found in the results (not in the language's Bible?)")]
    return []


def _cmap(font_path: Path, index: int) -> set[int]:
    if font_path.suffix.lower() == ".ttc":
        return set(TTCollection(str(font_path)).fonts[index].getBestCmap())
    return set(TTFont(str(font_path), fontNumber=0).getBestCmap())


def check_caption_glyphs(lang: str, captions: dict[str, str], cmap: set[int] | None = None) -> list[Problem]:
    """Every caption character exists in the caption font (tofu otherwise). `cmap` is injectable for tests."""
    if cmap is None:
        from .frame import font_for
        spec = font_for(lang)
        if not spec.path.exists():
            raise ShotError("caption", f"font {spec.path} missing: run store-screenshots/style/fetch-fonts.sh")
        cmap = _cmap(spec.path, spec.index)
    out = []
    for key, text in captions.items():
        missing = sorted({c for c in str(text) if not c.isspace() and ord(c) not in cmap
                          and ord(c) not in (0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF)})
        if missing:
            out.append(Problem("error", f"caption {key}", f"glyphs missing in the caption font: {''.join(missing)!r}"))
    return out


def check_lang(lang: str, work: Path, sub: Path, target: str | None = None) -> dict:
    """Runs every check for the raws recorded under work/<lang>; returns the JSON document written to checks.json."""
    from .pipeline import load_captions
    results: dict[str, list[str]] = {}
    captions = load_captions(lang, sub)
    results["captions"] = [str(p) for p in check_caption_glyphs(lang, captions)]
    en = yaml.safe_load((sub / "demo-content" / "en" / "content.yaml").read_text())
    content = yaml.safe_load((sub / "demo-content" / lang / "content.yaml").read_text())
    from .manifest import for_lang, load_manifest
    modules = yaml.safe_load((sub / "demo-content" / "modules.yaml").read_text())
    initials = {m for m in (modules.get(lang) or {}).get("slots", {}).values()}
    # No Bible of its own (ca), or one that lacks books kept in English (english_books): English NASB text shows in the
    # scenes by design, so the English demo-text check cannot tell it from untranslated notes.
    english_bible = lang not in modules or bool((modules.get(lang) or {}).get("english_books"))
    wanted = {s.id for s in for_lang(load_manifest(sub / "shots.yaml"), lang)}
    for raws in sorted((work / lang).glob("android-*-raw")) + sorted((work / lang).glob("ios-*-attachments")):
        tid = raws.name.split("-raw")[0].replace("-attachments", "")
        if target and target not in raws.name:
            continue
        for png in sorted(raws.glob("*.png")):
            if png.stem not in wanted:
                continue
            problems: list[Problem] = []
            xml = png.with_suffix(".xml")
            if xml.exists():
                from PIL import Image
                with Image.open(png) as im:
                    problems += check_android_dump(xml.read_text(), lang, im.size)
                web_for_pages = png.with_suffix(".web.txt")
                problems += check_android_pages(
                    xml.read_text(), web_for_pages.read_text() if web_for_pages.exists() else "", lang,
                    png.stem == "search", initials)
            tree = png.with_suffix(".tree.txt")
            if tree.exists():
                problems += check_ios_tree(tree.read_text(), lang)
            web = png.with_suffix(".web.txt")
            if web.exists() and not english_bible:
                problems += check_web_text(web.read_text(), lang, en, content)
            if png.stem == "search" and (web.exists() or xml.exists() or tree.exists()):
                # the results list is native (in the dump / tree) on some platforms and WebView text on others
                query = content.get("search_query")
                text = (web.read_text() if web.exists() else "") + (
                    dump_texts_without_search_field(xml.read_text(), query) if xml.exists() else "") + (
                    tree.read_text() if tree.exists() else "")
                problems += check_search_results(text, query, field_hits=1 if tree.exists() else 0)
            results[f"{tid}/{png.stem}"] = [str(p) for p in problems]
    (work / lang).mkdir(parents=True, exist_ok=True)
    path = work / lang / "checks.json"
    # Merge into the earlier results: a scoped run (one target, or a batch whose raws dir holds only the latest shots)
    # must not erase the failures recorded for shots it did not look at.
    try:
        merged = json.loads(path.read_text())
    except (OSError, ValueError):
        merged = {}
    merged.update(results)
    path.write_text(json.dumps(merged, indent=1, ensure_ascii=False))
    return results


def register(sub) -> None:
    p = sub.add_parser("check-shots", help="text checks on a language's captured shots (dumps, WebView text, glyphs)")
    p.add_argument("--lang", required=True)
    p.add_argument("--target")
    p.set_defaults(handler=cmd_check_shots)


def cmd_check_shots(args) -> int:
    from .pipeline import submodule_dir
    from .state import work_root
    results = check_lang(args.lang, work_root(), submodule_dir(), args.target)
    errors = warnings = 0
    for where, problems in results.items():
        for line in problems:
            print(f"{where}: {line}")
            errors += line.startswith("error")
            warnings += line.startswith("warning")
    print(f"{args.lang}: {len(results)} items checked, {errors} errors, {warnings} warnings")
    return 1 if errors else 0
