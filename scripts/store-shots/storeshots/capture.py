"""Glue between the platform capture drivers and the run state: the `plan` and `record` subcommands.

`plan` writes the JSON a driver walks through (the iOS XCUITest reads it from tmp/store-shots/plan.json):
the shots of one target, optionally only the light or only the dark ones, with the language as a BCP-47 tag.
`record` imports a driver's output folder (`<shot id>.png` files) into the per-language RunState after checking
each raw's pixel size; `--also` records the same raw for targets framed from the same capture (iPhone 6.5")."""
from __future__ import annotations

import html
import json
import re
import shutil
from pathlib import Path

from .errors import ShotError
from .locales import locale_for
from .manifest import Shot, for_lang, load_manifest
from .state import RunState, work_root
from .targets import TARGETS
from .validate import validate_raw


BOOKMARK_ACTIONS = ("verse_menu", "note", "label_dialog")


def _plain(note_html: str) -> str:
    text = re.sub(r"</?(i|b|em|strong|u|span|a)\b[^>]*>", "", note_html or "")
    text = re.sub(r"<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", html.unescape(text)).strip()


def note_prefix(plain_text: str, n: int = 24) -> str:
    """The note's first `n` characters for matching its card line. A block boundary in the note (a list after a
    sentence) is a space in the plain text but no space in the rendered card of a CJK note: stop at the first space
    between two non-ASCII characters when that leaves at least 6 characters."""
    head = plain_text[:n]
    m = re.search(r"(?<=[^\x00-\x7f])\s(?=[^\x00-\x7f])", head)
    return head[:m.start()] if m and m.start() >= 6 else head


def _resolve(shot: Shot, content: dict) -> dict:
    """For bookmark actions: the verse number to tap, the note's first characters and the primary label's name,
    taken from the language's content.yaml so the drivers need no knowledge of the Bible text or UI language."""
    bookmarks = {b["id"]: b for b in content.get("bookmarks", [])}
    labels = {l["id"]: l for l in content.get("labels", [])}
    b = bookmarks.get(shot.action_arg or "")
    if b is None:
        raise ShotError(shot.id, f"action {shot.action} names unknown bookmark {shot.action_arg!r}")
    label_id = b.get("primaryLabel") or (b.get("labels") or [None])[0]
    return {"verse": int(b["ref"].split("-")[0].split(".")[-1]),
            "note_prefix": note_prefix(_plain(b.get("note", ""))),
            "label": labels[label_id]["name"] if label_id in labels else None}


def workspace_key(workspace_name: str, content: dict | None) -> tuple[int, int] | None:
    """(chapter, verse) of the first window's key of the workspace in content.yaml (KJV numbering), for the drivers
    to learn how the language's Bible numbers verses: they compare it with the reference the toolbar shows."""
    if content is None:
        return None
    for ws in content.get("workspaces", []):
        if ws["name"] == workspace_name:
            for w in ws.get("windows", []):
                parts = str(w.get("key", "")).split(".")
                if len(parts) >= 3 and parts[1].isdigit() and parts[2].isdigit():
                    return int(parts[1]), int(parts[2])
    return None


def localized_workspace(name: str, content: dict | None, en_content: dict | None) -> str:
    """shots.yaml names workspaces in English; a translated content.yaml may rename them. The workspace is the
    one at the same position in the language's file as the English name has in the English file."""
    if content is None or en_content is None:
        return name
    names = [w["name"] for w in en_content.get("workspaces", [])]
    if name not in names:
        return name
    translated = content.get("workspaces", [])
    i = names.index(name)
    if i >= len(translated):
        raise ShotError("plan", f"workspace {name!r} (#{i}) missing from the language's content.yaml")
    return translated[i]["name"]


def plan_for(shots: list[Shot], lang: str, target_id: str, night: bool | None, content: dict | None = None,
             en_content: dict | None = None) -> dict:
    if target_id not in TARGETS:
        raise ShotError("plan", f"unknown target {target_id}")
    chosen = [s for s in shots if target_id in s.targets and (night is None or s.night == night)]
    out = []
    for s in chosen:
        arg = s.action_arg
        if s.action == "search" and content is not None and content.get("search_query"):
            arg = content["search_query"]  # the word for the English query, in the language's Bible
        entry = {"id": s.id, "workspace": localized_workspace(s.workspace, content, en_content),
                 "action": s.action, "action_arg": arg, "night": s.night}
        key = workspace_key(entry["workspace"], content)
        if key:
            entry["key_chapter"], entry["key_verse"] = key
        if content is not None and s.action in BOOKMARK_ACTIONS:
            entry.update(_resolve(s, content))
        out.append(entry)
    from .ui_text import all_ui_text
    return {"lang": locale_for(lang).bcp47, "app_lang": lang, "ui_text": all_ui_text(lang), "shots": out}


def import_raws(state: RunState, shots: list[Shot], target_id: str, src: Path,
                also: list[str] | None = None) -> list[str]:
    """Record every `<shot>.png` in src that belongs to target_id; returns the recorded shot ids.
    A raw of the wrong size raises ShotError before anything is recorded for it."""
    target = TARGETS[target_id]
    for tid in [target_id, *(also or [])]:
        if TARGETS[tid].raw_size != target.raw_size:
            raise ShotError(tid, f"{tid} is not framed from {target_id} raws (raw sizes differ)")
    wanted = {s.id for s in shots if target_id in s.targets}
    candidates = [png for png in sorted(Path(src).glob("*.png")) if png.stem in wanted]
    for png in candidates:  # validate everything first: a bad file records nothing
        validate_raw(png, target)
    got = []
    for png in candidates:
        for tid in [target_id, *(also or [])]:
            dest = state.raw_path(tid, png.stem)
            dest.parent.mkdir(parents=True, exist_ok=True)
            if dest.resolve() != png.resolve():
                shutil.copyfile(png, dest)
            state.record(png.stem, tid, dest)
        got.append(png.stem)
    return got


def _manifest():
    from .pipeline import submodule_dir
    return load_manifest(submodule_dir() / "shots.yaml")


def cmd_plan(args) -> int:
    night = {"any": None, "light": False, "dark": True}[args.mode]
    import yaml
    from .pipeline import submodule_dir
    content_path = submodule_dir() / "demo-content" / args.lang / "content.yaml"
    content = yaml.safe_load(content_path.read_text()) if content_path.exists() else None
    en_path = submodule_dir() / "demo-content" / "en" / "content.yaml"
    en_content = yaml.safe_load(en_path.read_text()) if en_path.exists() else None
    plan = plan_for(for_lang(_manifest(), args.lang), args.lang, args.target, night, content, en_content)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(plan, indent=1, ensure_ascii=False))
    print(f"{out}: {len(plan['shots'])} shots ({', '.join(s['id'] for s in plan['shots'])})")
    return 0


def cmd_record(args) -> int:
    state = RunState(work_root(), args.lang)
    got = import_raws(state, for_lang(_manifest(), args.lang), args.target, Path(args.dir), args.also or [])
    print(f"recorded {len(got)} raws for {args.target}: {', '.join(got)}")
    return 0


def register(sub) -> None:
    p = sub.add_parser("plan", help="write the shot plan of one target as JSON")
    p.add_argument("--lang", required=True)
    p.add_argument("--target", required=True)
    p.add_argument("--mode", choices=["any", "light", "dark"], default="any")
    p.add_argument("--out", required=True)
    p.set_defaults(handler=cmd_plan)
    p = sub.add_parser("record", help="import a driver's <shot>.png raws into the run state")
    p.add_argument("--lang", required=True)
    p.add_argument("--target", required=True)
    p.add_argument("--dir", required=True)
    p.add_argument("--also", action="append", help="another target framed from the same raws")
    p.set_defaults(handler=cmd_record)
