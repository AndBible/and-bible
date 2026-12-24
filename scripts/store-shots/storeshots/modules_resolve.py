"""Per-language module slots: which Sword module stands in for the English content's Bible modules, the content file
with the slots resolved (what the demo backup generator reads), and the check that the module has the books the
content uses.

demo-content/modules.yaml, a language entry is either the legacy list of modules (English) or
  slots:   {NASB: <Bible initials>, BSB: <same>}      # English module -> the language's Bible (absent: English stays)
  modules: [{initials, repo}, ...]                    # everything to install (the Bible, shared commentaries, Strong's)
  english_books: [Jer]                                # books the Bible lacks (partial Bibles): scenes there keep NASB
The content files keep the English module names (the structure check pins them); resolution happens here."""
from __future__ import annotations

import re
import zipfile
from pathlib import Path

import yaml

from .errors import ShotError

NT_BOOKS = {"Matt", "Mark", "Luke", "John", "Acts", "Rom", "1Cor", "2Cor", "Gal", "Eph", "Phil", "Col", "1Thess",
            "2Thess", "1Tim", "2Tim", "Titus", "Phlm", "Heb", "Jas", "1Pet", "2Pet", "1John", "2John", "3John",
            "Jude", "Rev"}
SHARED = [("KJV", "CrossWire"), ("TSK", "CrossWire"), ("MHC", "CrossWire"), ("OSHB", "CrossWire"),
          ("AraSVD", "CrossWire"), ("StrongsRealGreek", "AndBible"), ("StrongsRealHebrew", "AndBible"),
          ("Robinson", "CrossWire")]


def book_of(osis_ref: str) -> str:
    """'Jer.9.23-Jer.9.24' -> 'Jer'."""
    return osis_ref.split(".")[0]


def testament(book: str) -> str:
    return "nt" if book in NT_BOOKS else "ot"


def language_entry(modules_yaml: dict, lang: str) -> dict:
    """Normalised entry: {slots, modules: [(initials, repo)], english_books}. A legacy list has no slots."""
    if lang not in modules_yaml:
        raise ShotError("modules", f"no module list for language {lang!r} in modules.yaml")
    e = modules_yaml[lang]
    if isinstance(e, list):
        e = {"modules": e}
    return {"slots": dict(e.get("slots") or {}),
            "modules": [(m["initials"], m["repo"]) for m in e["modules"]],
            "english_books": list(e.get("english_books") or [])}


def resolve_content(content: dict, entry: dict) -> dict:
    """The content with each window's slot module replaced by the language's Bible, except in windows whose key is
    in one of the entry's english_books (they stay English NASB)."""
    out = yaml.safe_load(yaml.safe_dump(content))  # deep copy
    out.pop("search_query", None)  # plan-only key: the backup generator's schema is strict
    for ws in out.get("workspaces", []):
        for w in ws.get("windows", []):
            doc = w.get("document")
            if doc in entry["slots"] and book_of(str(w.get("key", ""))) not in entry["english_books"]:
                w["document"] = entry["slots"][doc]
    return out


def english_documents(content: dict, entry: dict) -> set[str]:
    """The English slot modules (e.g. NASB) that resolve_content leaves in windows of the entry's english_books: they
    must be installed too, or those panes stay empty."""
    return {w["document"] for ws in content.get("workspaces", []) for w in ws.get("windows", [])
            if w.get("document") in entry["slots"] and book_of(str(w.get("key", ""))) in entry["english_books"]}


def module_testaments(zip_path: Path) -> set[str]:
    """{'ot', 'nt'} subset a Sword module zip has text data for (files ot.* / nt.* under modules/texts)."""
    found = set()
    with zipfile.ZipFile(zip_path) as z:
        for name in z.namelist():
            base = name.rsplit("/", 1)[-1]
            if "/texts/" in name and re.match(r"(ot|nt)\.", base):
                found.add(base[:2])
    return found


def check_content_books(content: dict, entry: dict, available: dict[str, set[str]]) -> list[str]:
    """Problems naming bookmark id, reference and module when the language's Bible lacks the testament of a
    bookmark or window key (books listed in english_books are exempt: those scenes keep the English Bible)."""
    problems = []
    bible = entry["slots"].get("NASB")
    if bible is None:
        return problems
    have = available.get(bible)
    if have is None:
        return [f"module {bible} is not installed/checked"]
    for b in content.get("bookmarks", []):
        book = book_of(b["ref"])
        if book not in entry["english_books"] and testament(book) not in have:
            problems.append(f"bookmark {b['id']} {b['ref']}: module {bible} has no {testament(book).upper()} text")
    for ws in content.get("workspaces", []):
        for w in ws.get("windows", []):
            if w.get("document") in entry["slots"] and entry["slots"][w["document"]] == bible:
                book = book_of(str(w.get("key", "")))
                if book not in entry["english_books"] and testament(book) not in have:
                    problems.append(f"workspace {ws['name']!r} {w['key']}: module {bible} has no {testament(book).upper()} text")
    return problems


TABLE_ROW = re.compile(r"^\| `([^`]+)` \|[^|]*\|[^|]*\|[^|]*\| ([^|]*) \|")
MODULE_CELL = re.compile(r"^(\S+) \((.+?)\): ")


def entries_from_table(markdown: str) -> dict[str, dict]:
    """Language entries from the approved modules-table.md ('fallback: en' rows keep the English modules)."""
    out: dict[str, dict] = {}
    for line in markdown.splitlines():
        m = TABLE_ROW.match(line)
        if not m or m.group(1) == "en":
            continue
        lang, cell = m.group(1), m.group(2).strip()
        mc = MODULE_CELL.match(cell)
        if cell.startswith("fallback") or not mc:
            continue  # English fallback: no entry written, the language uses the English list and no slots
        initials, repo = mc.groups()
        out[lang] = {"slots": {"NASB": initials, "BSB": initials},
                     "modules": [{"initials": initials, "repo": repo}] +
                                [{"initials": i, "repo": r} for i, r in SHARED]}
    return out


def register(sub) -> None:
    p = sub.add_parser("modules-fill", help="write every language's slots and module list into modules.yaml from modules-table.md")
    p.set_defaults(handler=cmd_modules_fill)
    p = sub.add_parser("resolve-content", help="write the language's content.yaml with the Bible slots resolved")
    p.add_argument("--lang", required=True)
    p.add_argument("--out", required=True)
    p.set_defaults(handler=cmd_resolve_content)
    p = sub.add_parser("check-modules", help="check the downloaded modules have the books the language's content uses")
    p.add_argument("--lang", required=True)
    p.add_argument("--dir", help="module cache folder (default .local/store-shots/modules)")
    p.set_defaults(handler=cmd_check_modules)


# Entries the table cannot express: partial Bibles whose scenes outside the module's books keep the English Bible.
OVERRIDES = {
    "ms": {"english_books": ["Jer", "Ps"]},  # Kitab Suci Zabur dan Injil: Psalms and the New Testament only
    "et": {"english_books": ["Jer", "Ps"]},  # Est: the Old Testament is only a few books
    "in": {"english_books": ["Jer", "Ps"]},
    "sk": {"english_books": ["Jer", "Ps"]},  # slk2023eb: Jeremiah is missing  # ind2015eb: Jeremiah is missing
}
# Table proposals replaced after capture showed an NT-only module (TurHADI, swh1850eb): the table keeps the first
# pick, modules.yaml the working one; modules-fill is not re-run after this.


def cmd_modules_fill(args) -> int:
    from .pipeline import submodule_dir
    sub = submodule_dir() / "demo-content"
    path = sub / "modules.yaml"
    current = yaml.safe_load(path.read_text())
    entries = entries_from_table((sub / "modules-table.md").read_text())
    for lang, extra in OVERRIDES.items():
        if lang in entries:
            entries[lang].update(extra)
    header = "".join(l for l in path.read_text().splitlines(keepends=True) if l.startswith("#"))
    merged = {"en": current["en"], **dict(sorted(entries.items()))}
    path.write_text(header + yaml.safe_dump(merged, sort_keys=False, allow_unicode=True, width=120))
    print(f"{path}: {len(entries)} languages with slots, English fallback for the rest")
    return 0


def _entry_and_content(lang: str):
    from .pipeline import submodule_dir
    sub = submodule_dir() / "demo-content"
    entry = language_entry(yaml.safe_load((sub / "modules.yaml").read_text()), lang if lang in
                           yaml.safe_load((sub / "modules.yaml").read_text()) else "en")
    content = yaml.safe_load((sub / lang / "content.yaml").read_text())
    return entry, content


def cmd_resolve_content(args) -> int:
    entry, content = _entry_and_content(args.lang)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(yaml.safe_dump(resolve_content(content, entry), sort_keys=False, allow_unicode=True, width=10_000))
    print(out)
    return 0


def cmd_check_modules(args) -> int:
    from .state import work_root
    entry, content = _entry_and_content(args.lang)
    cache = Path(args.dir) if args.dir else work_root() / "modules"
    available = {}
    bible = entry["slots"].get("NASB")
    if bible:
        zip_path = cache / f"{bible}.zip"
        if zip_path.exists():
            available[bible] = module_testaments(zip_path)
    problems = check_content_books(content, entry, available)
    for p in problems:
        print(f"error: {args.lang}: {p}")
    return 1 if problems else 0
