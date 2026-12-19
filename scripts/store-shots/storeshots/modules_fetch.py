"""Downloads the Sword modules a language's shots need (demo-content/modules.yaml) from the app's own repositories
(app/src/main/res/raw/repositories.txt), into a cache folder of `<initials>.zip` files the drivers install."""
from __future__ import annotations

import http.client
import os
import tempfile
import urllib.request
import zipfile
from pathlib import Path

import yaml

from .errors import ShotError


def parse_repositories(text: str) -> dict[str, tuple[str, str]]:
    """repository name -> (host, zip directory), from the app's `Installer.N=proto,name,host,zipdir,rawdir,...` lines."""
    out = {}
    for line in text.splitlines():
        if "=" not in line:
            continue
        fields = line.split("=", 1)[1].split(",")
        if len(fields) >= 4:
            out[fields[1]] = (fields[2], fields[3])
    return out


def module_url(repos: dict[str, tuple[str, str]], repo: str, initials: str) -> str:
    if repo not in repos:
        raise KeyError(f"repository {repo!r} is not in the app's repository list")
    host, zipdir = repos[repo]
    return f"https://{host}{zipdir}/{initials}.zip"


def modules_for(path: Path, lang: str) -> list[tuple[str, str]]:
    """The modules to install for a language; a language without its own entry uses the English list (its Bible
    is English: `ca` has no Bible in the app's repositories). Entries come in the two forms of modules_resolve. A
    partial Bible's english_books windows (demo-content/<lang>/content.yaml) add the English module they keep."""
    from .modules_resolve import english_documents, language_entry
    from .locales import locale_for
    locale_for(lang)  # unknown codes raise instead of silently getting English
    table = yaml.safe_load(Path(path).read_text()) or {}
    entry = language_entry(table, lang if lang in table else "en")
    modules = list(entry["modules"])
    if entry["english_books"]:   # partial Bible: its english_books windows keep the English module (NASB)
        content_path = Path(path).parent / lang / "content.yaml"
        if not content_path.exists():
            raise ShotError(lang, f"english_books needs {content_path}")
        wanted = english_documents(yaml.safe_load(content_path.read_text()), entry)
        english = dict(language_entry(table, "en")["modules"])
        if missing := wanted - set(english):
            raise ShotError(lang, f"english_books windows use {sorted(missing)}, not in the en module list")
        have = {initials for initials, _ in modules}
        modules += [(m, english[m]) for m in sorted(wanted - have)]
    return modules


def _download(initials: str, url: str, dest: Path) -> None:
    """Downloads `url` to `dest` through a temp file of this process: several containers share one cache folder, so
    a common (or pid-named) `<name>.part` would be truncated or renamed under another's feet. A concurrent fetch that finished first
    is fine (its valid zip stays, ours is dropped); the final file is verified after the atomic replace."""
    # mkstemp, not the pid: every container has its own pid namespace, so two containers can share a pid.
    fd, name = tempfile.mkstemp(dir=dest.parent, prefix=f"{dest.name}.part.")
    os.close(fd)
    tmp = Path(name)
    try:
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "store-shots-fetch"}), timeout=300) as r:  # ebible.org refuses the default Python agent
                tmp.write_bytes(r.read())
        except (OSError, http.client.HTTPException) as e:
            raise ShotError(initials, f"cannot download {url}: {e}") from e
        if not zipfile.is_zipfile(tmp):
            raise ShotError(initials, f"{url} did not return a zip file")
        if dest.exists() and zipfile.is_zipfile(dest):
            return  # another process completed it meanwhile
        os.replace(tmp, dest)
        if not zipfile.is_zipfile(dest):
            dest.unlink(missing_ok=True)
            raise ShotError(initials, f"{dest} is not a zip file after the download (a concurrent fetch?); run again")
    finally:
        tmp.unlink(missing_ok=True)


def fetch(lang: str, out: Path, root: Path) -> list[Path]:
    repos = parse_repositories((root / "app/src/main/res/raw/repositories.txt").read_text())
    out.mkdir(parents=True, exist_ok=True)
    got = []
    for initials, repo in modules_for(root / "store-screenshots/demo-content/modules.yaml", lang):
        dest = out / f"{initials}.zip"
        if dest.exists() and not zipfile.is_zipfile(dest):
            dest.unlink()  # corrupt cache entry: fetch again
        if not dest.exists():
            _download(initials, module_url(repos, repo, initials), dest)
        got.append(dest)
    return got


def cmd_modules(args) -> int:
    from .state import repo_root, work_root
    out = Path(args.out) if args.out else work_root() / "modules"
    for p in fetch(args.lang, out, repo_root()):
        print(p)
    return 0


def register(sub) -> None:
    p = sub.add_parser("modules", help="download the language's Sword modules from the app's repositories")
    p.add_argument("--lang", required=True)
    p.add_argument("--out", help="cache folder (default .local/store-shots/modules)")
    p.set_defaults(handler=cmd_modules)
