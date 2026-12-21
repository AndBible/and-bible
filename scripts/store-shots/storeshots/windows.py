"""Microsoft Store screenshots of the Windows desktop app: the pure part (no VM).

The capture itself (`windows_driver.py`, started by `scripts/store-shots/windows-capture.sh`) launches the app once per
shot with a freshly staged profile: the demo databases with the shot's workspace as the current one, and
`device-settings.properties` with the UI language and, for the night shot, manual night mode. This module computes
those inputs, the language lists the sibling runs split, and checks the results.
"""
from __future__ import annotations

import re
import sqlite3
import uuid
import zipfile
from dataclasses import dataclass
from pathlib import Path

from .capture import localized_workspace, workspace_key
from .errors import ShotError
from .locales import ANDROID_LOCALES, locale_for
from .manifest import Shot

WIDTH, HEIGHT = 1920, 1080
STORE_IDENTITY = "SykerSoftware.AndBibleBibleStudy"

# The five Store shots, in listing order (file stem, shots.yaml id). Same scenes as the hand-made English set of
# 2026-11-28; a shot that shots.yaml skips for a language is left out and the others are renumbered.
WINDOWS_SHOTS = [
    ("strongs-parallel", "strongs-parallel"),
    ("studypad", "studypad"),
    ("bookmarks-labels", "bookmarks-labels"),
    ("crossrefs", "crossrefs"),
    ("night-split", "night-split"),
]

# Android values qualifier -> the UI language tag the shared string table uses (strings-gen `qualifierToTag`); a
# `locale_pref` must name one of those tags, or the app falls back to English.
_UI_TAG = {
    "iw": "he", "in": "id", "b+sr": "sr", "b+sr+Latn": "sr-Latn", "b+sr+RS": "sr-RS",
    "pt-rBR": "pt-BR", "zh-rCN": "zh-Hans", "zh-rTW": "zh-Hant",
}


def ui_tag(app_code: str) -> str:
    """The `locale_pref` value that selects app locale `app_code` (an Android resource code, e.g. `zh-rCN`)."""
    return _UI_TAG.get(app_code, app_code)


def store_langs(translations: Path) -> list[str]:
    """App codes of the Store listing languages (`packaging/windows/store/translations/<Play folder>.yaml`), in file
    name order, without English (the source). A file whose name is no Play folder of `locales.py` is an error."""
    by_play = {l.play: l.app for l in ANDROID_LOCALES if l.play}
    out = []
    for f in sorted(translations.glob("*.yaml")):
        if f.stem == "en-US":
            continue
        if f.stem not in by_play:
            raise ShotError("langs", f"{f.name}: no app locale has Play folder {f.stem!r}")
        out.append(by_play[f.stem])
    return out


def group(langs: list[str], spec: str) -> list[str]:
    """Group `k/n` (1-based) of `langs` split into n contiguous, near-equal parts: disjoint, together all of them."""
    m = re.fullmatch(r"(\d+)/(\d+)", spec)
    if not m or not 1 <= int(m.group(1)) <= int(m.group(2)):
        raise ShotError("langs", f"group must be k/n with 1 <= k <= n: {spec!r}")
    k, n = int(m.group(1)), int(m.group(2))
    size, extra = divmod(len(langs), n)
    start = (k - 1) * size + min(k - 1, extra)
    return langs[start:start + size + (1 if k <= extra else 0)]


@dataclass(frozen=True)
class WinShot:
    file: str             # "03-bookmarks-labels"
    id: str               # shots.yaml id
    workspace: str        # workspace name in the language's content.yaml
    night: bool
    verse_delta: int | None   # verse_menu: bookmark verse minus the workspace key verse (verses below the key verse)


def windows_plan(shots: list[Shot], lang: str, content: dict, en_content: dict) -> list[WinShot]:
    by_id = {s.id: s for s in shots}
    out = []
    for stem, sid in WINDOWS_SHOTS:
        s = by_id[sid]
        if lang in s.skip_langs:
            continue
        ws = localized_workspace(s.workspace, content, en_content)
        delta = None
        if s.action == "verse_menu":
            bookmarks = {b["id"]: b for b in content.get("bookmarks", [])}
            if s.action_arg not in bookmarks:
                raise ShotError(sid, f"verse_menu names unknown bookmark {s.action_arg!r}")
            verse = int(bookmarks[s.action_arg]["ref"].split("-")[0].split(".")[-1])
            key = workspace_key(ws, content)
            if key is None:
                raise ShotError(sid, f"workspace {ws!r} has no verse key")
            delta = verse - key[1]
        elif s.action != "none":
            raise ShotError(sid, f"action {s.action} is not scripted for Windows")
        out.append(WinShot(f"{len(out) + 1:02d}-{stem}", sid, ws, s.night, delta))
    return out


def device_settings(app_code: str, night: bool) -> str:
    """`config/device-settings.properties`: UI language, and manual night mode on or off."""
    lines = [f"locale_pref={ui_tag(app_code)}", "night_mode_pref3=manual", f"night_mode_pref={'true' if night else 'false'}"]
    return "\n".join(lines) + "\n"


def workspace_id(workspaces_db: Path, name: str) -> str:
    con = sqlite3.connect(workspaces_db)
    try:
        rows = con.execute("SELECT id FROM Workspace WHERE name = ?", (name,)).fetchall()
    finally:
        con.close()
    if len(rows) != 1:
        raise ShotError("stage", f"{len(rows)} workspaces named {name!r} in {workspaces_db.name}")
    return str(uuid.UUID(bytes=bytes(rows[0][0])))


def patch_settings(settings_db: Path, current_workspace: str, notice_version: str) -> None:
    """Opens the app on `current_workspace` and marks the release notice of `notice_version` (e.g. "6.0") as seen."""
    con = sqlite3.connect(settings_db)
    try:
        con.executemany("INSERT OR REPLACE INTO StringSetting(key, value) VALUES (?, ?)",
                        [("current_workspace_id", current_workspace), ("release-notice-displayed", notice_version)])
        con.commit()
    finally:
        con.close()


@dataclass(frozen=True)
class MsixIdentity:
    name: str
    publisher: str
    version: str

    @property
    def main_version(self) -> str:
        """"6.0" of "6.0.1294.0": the version the release notice remembers."""
        return ".".join(self.version.split(".")[:2])


def msix_identity(msix: Path) -> MsixIdentity:
    with zipfile.ZipFile(msix) as z:
        manifest = z.read("AppxManifest.xml").decode("utf-8")
    m = re.search(r"<Identity\b([^>]*)/?>", manifest)
    if not m:
        raise ShotError("msix", f"{msix.name}: no <Identity> in AppxManifest.xml")
    attrs = dict(re.findall(r'(\w+)="([^"]*)"', m.group(1)))
    return MsixIdentity(attrs.get("Name", ""), attrs.get("Publisher", ""), attrs.get("Version", ""))


def check_png(path: Path) -> list[str]:
    """Problems that would make the Store reject or misshow a screenshot; empty when it is a 1920x1080 RGB PNG."""
    from PIL import Image
    if not path.exists():
        return [f"{path.name}: missing"]
    with Image.open(path) as im:
        problems = []
        if im.format != "PNG":
            problems.append(f"{path.name}: {im.format}, not PNG")
        if im.size != (WIDTH, HEIGHT):
            problems.append(f"{path.name}: {im.size[0]}x{im.size[1]}, expected {WIDTH}x{HEIGHT}")
        if im.mode != "RGB":
            problems.append(f"{path.name}: mode {im.mode}, expected RGB")
    return problems


def complete(out_dir: Path, plan: list[WinShot]) -> bool:
    """A language is done when exactly the planned PNGs are there and valid (a run writes them all at once); a
    leftover of an older shot list counts as not done, so the rerun replaces the set."""
    if {p.name for p in out_dir.glob("*.png")} != {f"{s.file}.png" for s in plan}:
        return False
    return all(not check_png(out_dir / f"{s.file}.png") for s in plan)


_ALIASES = {"iw": "he", "in": "id"}


def same_language(page_lang: str, ui_lang: str) -> bool:
    """Whether BibleView's `lang` (from its URL) is the UI language asked for. The whole tag counts when it names a
    script or region (zh-Hans vs zh-Hant, sr-Latn vs sr-RS); a bare language also accepts a region on the page side."""
    def norm(tag: str) -> list[str]:
        parts = tag.replace("_", "-").lower().split("-")
        return [_ALIASES.get(parts[0], parts[0])] + parts[1:]
    page, ui = norm(page_lang), norm(ui_lang)
    return page == ui if len(ui) > 1 else page[0] == ui[0]


def uncovered(image, key=(255, 0, 255)) -> int:
    """Pixels of the magenta desktop still visible: the app window does not cover the whole screen when > 0."""
    from PIL import ImageChops
    bands = image.convert("RGB").split()
    masks = [b.point(lambda v, k=k: 255 if v == k else 0).convert("1") for b, k in zip(bands, key)]
    hit = ImageChops.logical_and(ImageChops.logical_and(masks[0], masks[1]), masks[2])
    return hit.histogram()[-1]


def desktop_prepared(image, min_fraction: float = 0.97) -> bool:
    """Whether the guest desktop is set up for capturing: with no app running, the screen is the magenta desktop
    (auto-hidden taskbar, no pointer, no icons). 97 % tolerates stray pixels (a pointer remnant, a notification
    edge) but not a visible taskbar: a 48 px bar on 1080 rows is 4.4 % of the screen."""
    w, h = image.size
    return (w * h - uncovered(image)) / (w * h) <= 1 - min_fraction


def contact_sheet(rows: list[tuple[str, Path | None, Path | None]], out: Path, titles: tuple[str, str]) -> Path:
    """A review sheet: one row per shot, `titles` over the two columns (e.g. hand-made vs scripted), half size."""
    from PIL import Image, ImageDraw
    tw, th, gap, label = WIDTH // 2, HEIGHT // 2, 16, 36
    cols = 2
    sheet = Image.new("RGB", (cols * tw + (cols + 1) * gap, label + len(rows) * (th + label) + gap), "white")
    draw = ImageDraw.Draw(sheet)
    for c, title in enumerate(titles):
        draw.text((gap + c * (tw + gap), 8), title, fill="black")
    for r, (name, left, right) in enumerate(rows):
        y = label + r * (th + label)
        draw.text((gap, y + 6), name, fill="black")
        for c, src in enumerate((left, right)):
            x = gap + c * (tw + gap)
            if src and src.exists():
                with Image.open(src) as im:
                    sheet.paste(im.convert("RGB").resize((tw, th)), (x, y + label - 8))
            else:
                draw.rectangle((x, y + label - 8, x + tw, y + label - 8 + th), outline="gray")
                draw.text((x + 10, y + label + 10), "(none)", fill="gray")
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    return out


def app_code_known(code: str) -> bool:
    try:
        locale_for(code)
        return True
    except KeyError:
        return False


def _translations() -> Path:
    from .state import repo_root
    return repo_root() / "packaging" / "windows" / "store" / "translations"


def cmd_langs(args) -> int:
    langs = store_langs(_translations())
    print(",".join(group(langs, args.group) if args.group else langs))
    return 0


def cmd_check(args) -> int:
    problems = []
    for d in args.dirs:
        pngs = sorted(Path(d).glob("*.png"))
        if not pngs:
            problems.append(f"{d}: no PNGs")
        for p in pngs:
            problems += check_png(p)
    for p in problems:
        print(p)
    if not problems:
        print(f"ok: {', '.join(args.dirs)}")
    return 1 if problems else 0


def cmd_contact(args) -> int:
    left, right = Path(args.left) if args.left else None, Path(args.right)
    rows = [(p.stem, (left / p.name) if left else None, p) for p in sorted(right.glob("*.png"))]
    print(contact_sheet(rows, Path(args.out), (args.left_title, args.right_title)))
    return 0


def register(sub) -> None:
    p = sub.add_parser("windows-langs", help="app codes of the Windows Store listing languages (without en)")
    p.add_argument("--group", help="k/n: only the k-th of n disjoint, contiguous groups")
    p.set_defaults(handler=cmd_langs)
    p = sub.add_parser("windows-check", help="check that each directory's PNGs are 1920x1080 RGB")
    p.add_argument("dirs", nargs="+")
    p.set_defaults(handler=cmd_check)
    p = sub.add_parser("windows-contact", help="side-by-side review sheet of two shot directories")
    p.add_argument("--left", help="reference directory (e.g. the committed set)")
    p.add_argument("--right", required=True, help="the new captures")
    p.add_argument("--left-title", default="reference")
    p.add_argument("--right-title", default="scripted capture")
    p.add_argument("--out", required=True)
    p.set_defaults(handler=cmd_contact)
