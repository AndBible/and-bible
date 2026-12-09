"""Text checks for translated captions and demo content (`run.sh check-text --lang <lang>`).

The English files are the source of truth for structure; a translation may only change human text: caption words,
label names, workspace names, note and StudyPad bodies (with the same HTML tags), and the search word.
Errors make `check-text` exit 1; warnings (a label or workspace name equal to English, which is legitimate for
cognates) are listed only."""
from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

import yaml

from .errors import ShotError
from .frame import caption_metrics, layout_caption
from .targets import TARGETS

# Captions that may equal the English text (product names).
CAPTION_ALLOWED_SAME = {"StudyPad", "StudyPads", "AndBible"}


@dataclass(frozen=True)
class Problem:
    severity: str  # "error" | "warning"
    where: str
    message: str

    def __str__(self) -> str:
        return f"{self.severity}: {self.where}: {self.message}"


def _sub(sub: Path | None) -> Path:
    if sub is not None:
        return Path(sub)
    from .pipeline import submodule_dir
    return submodule_dir()


def _load(path: Path) -> dict:
    if not path.exists():
        raise ShotError("check-text", f"{path} not found")
    return yaml.safe_load(path.read_text())


def _tags(html: str | None) -> list[str]:
    return re.findall(r"</?[a-zA-Z][a-zA-Z0-9]*", html or "")


def check_captions(lang: str, sub: Path | None = None) -> list[Problem]:
    sub = _sub(sub)
    en = _load(sub / "captions" / "en.yaml")["captions"]
    tr = _load(sub / "captions" / f"{lang}.yaml")["captions"]
    out: list[Problem] = []
    where = f"captions/{lang}.yaml"
    for key in en:
        if key not in tr:
            out.append(Problem("error", where, f"missing key {key!r}"))
    for key in tr:
        if key not in en:
            out.append(Problem("error", where, f"extra key {key!r}"))
    for key, text in tr.items():
        if key not in en:
            continue
        if not str(text).strip():
            out.append(Problem("error", where, f"{key}: empty caption"))
            continue
        if lang != "en" and text == en[key] and text not in CAPTION_ALLOWED_SAME:
            out.append(Problem("error", where, f"{key}: identical to English {text!r}"))
        for tid, target in TARGETS.items():
            box, max_font, min_font = caption_metrics(target)
            try:
                layout_caption(text, lang, box, max_font, min_font)
            except ShotError as e:
                out.append(Problem("error", where, f"{key}: does not fit on {tid} (box {box}px, min font {min_font}px): {e}"))
    return out


def _plain_text(html: str | None) -> str:
    return re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", html or "")).strip()


def _cmp_same(out: list[Problem], where: str, what: str, en_v, tr_v) -> None:
    if en_v != tr_v:
        out.append(Problem("error", where, f"{what} differs from English: {tr_v!r} != {en_v!r}"))


def check_content(lang: str, sub: Path | None = None) -> list[Problem]:
    sub = _sub(sub)
    en = _load(sub / "demo-content" / "en" / "content.yaml")
    tr = _load(sub / "demo-content" / lang / "content.yaml")
    out: list[Problem] = []
    base = f"demo-content/{lang}"

    en_labels, tr_labels = en.get("labels", []), tr.get("labels", [])
    _cmp_same(out, base, "label ids", [l["id"] for l in en_labels], [l["id"] for l in tr_labels])
    for e, t in zip(en_labels, tr_labels):
        if e["id"] != t["id"]:
            continue
        for k in ("color", "favourite"):
            _cmp_same(out, f"{base} label {e['id']}", k, e.get(k), t.get(k))
        if not str(t.get("name", "")).strip():
            out.append(Problem("error", f"{base} label {e['id']}", "empty name"))
        elif lang != "en" and t["name"] == e["name"]:
            out.append(Problem("warning", f"{base} label {e['id']}", f"name equal to English {t['name']!r}"))

    en_b, tr_b = en.get("bookmarks", []), tr.get("bookmarks", [])
    _cmp_same(out, base, "bookmark ids", [b["id"] for b in en_b], [b["id"] for b in tr_b])
    tr_by = {b["id"]: b for b in tr_b}
    for e in en_b:
        t = tr_by.get(e["id"])
        if t is None:
            continue
        where = f"{base} bookmark {e['id']}"
        for k in ("module", "ref", "labels", "primaryLabel"):
            _cmp_same(out, where, k, e.get(k), t.get(k))
        _check_html(out, lang, where, "note", e.get("note"), t.get("note"))

    en_s, tr_s = en.get("studypads", []), tr.get("studypads", [])
    _cmp_same(out, base, "studypad labels", [s["label"] for s in en_s], [s["label"] for s in tr_s])
    for e, t in zip(en_s, tr_s):
        where = f"{base} studypad {e['label']}"
        ee, te = e["entries"], t["entries"]
        if len(ee) != len(te):
            out.append(Problem("error", where, f"{len(te)} entries, English has {len(ee)}"))
            continue
        for i, (a, b) in enumerate(zip(ee, te)):
            if ("bookmark" in a) != ("bookmark" in b) or a.get("bookmark") != b.get("bookmark"):
                out.append(Problem("error", where, f"entry {i} kind or bookmark differs from English"))
            elif "text" in a:
                _check_html(out, lang, f"{where} entry {i}", "text", a["text"], b.get("text"))

    en_w, tr_w = en.get("workspaces", []), tr.get("workspaces", [])
    if len(en_w) != len(tr_w):
        out.append(Problem("error", base, f"{len(tr_w)} workspaces, English has {len(en_w)}"))
    for e, t in zip(en_w, tr_w):
        where = f"{base} workspace {e['name']!r}"
        for k in ("windows", "textDisplaySettings"):
            _cmp_same(out, where, k, e.get(k), t.get(k))
        if not str(t.get("name", "")).strip():
            out.append(Problem("error", where, "empty name"))
        elif lang != "en" and t["name"] == e["name"]:
            out.append(Problem("warning", where, "name equal to English"))
    if lang != "en" and not str(tr.get("search_query", "")).strip():
        out.append(Problem("error", base, "search_query missing (the word to search in this language's Bible)"))
    return out


def _check_html(out: list[Problem], lang: str, where: str, what: str, en_v: str | None, tr_v: str | None) -> None:
    if not en_v:
        if tr_v:
            out.append(Problem("error", where, f"{what} present, English has none"))
        return
    if not tr_v or not str(tr_v).strip():
        out.append(Problem("error", where, f"{what} missing"))
        return
    if _tags(en_v) != _tags(tr_v):
        out.append(Problem("error", where, f"{what} HTML tags differ: {_tags(tr_v)} != {_tags(en_v)}"))
    if lang != "en" and _plain_text(en_v) == _plain_text(tr_v):
        out.append(Problem("error", where, f"{what} identical to English"))


def register(sub) -> None:
    p = sub.add_parser("check-text", help="check a language's captions and demo content against English")
    p.add_argument("--lang", required=True)
    p.set_defaults(handler=cmd_check_text)


def cmd_check_text(args) -> int:
    problems = check_captions(args.lang) + check_content(args.lang)
    for p in problems:
        print(p)
    errors = [p for p in problems if p.severity == "error"]
    print(f"{args.lang}: {len(errors)} errors, {len(problems) - len(errors)} warnings")
    return 1 if errors else 0
