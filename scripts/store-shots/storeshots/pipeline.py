"""Framing of recorded raws and the `frame`, `status` and `promote` subcommands."""
from __future__ import annotations

import argparse
from pathlib import Path

import yaml

from . import frame
from .errors import ShotError
from .locales import locale_for
from .manifest import for_lang, load_manifest
from .state import RunState, repo_root, work_root
from .targets import PLATFORM_PREFIX, TARGETS, platform_targets
from .validate import validate_final


def submodule_dir() -> Path:
    return repo_root() / "store-screenshots"


def load_captions(lang: str, sub: Path) -> dict[str, str]:
    path = sub / "captions" / f"{lang}.yaml"
    if not path.exists():
        raise ShotError("captions", f"{path} not found")
    return yaml.safe_load(path.read_text())["captions"]


def frame_platform(state: RunState, shots, captions: dict[str, str], platform: str,
                   only: set[str] | None = None) -> tuple[list[Path], list[tuple[str, str]]]:
    """Frame every recorded raw of the platform's targets. Returns (framed, not_recorded).
    web-phone reuses the play-phone raw when it has none of its own."""
    tag = locale_for(state.lang).app
    framed, skipped = [], []
    for target in platform_targets(platform):
        for shot in shots:
            if target.id not in shot.targets or (only and shot.id not in only):
                continue
            raw = state.raw_for(shot.id, target.id)
            if raw is None:
                skipped.append((shot.id, target.id))
                continue
            if shot.caption_key not in captions:
                raise ShotError(shot.id, f"no caption {shot.caption_key!r} in captions/{state.lang}.yaml")
            out = state.framed_path(target.id, shot.id)
            frame.frame_shot(raw, target, captions[shot.caption_key], tag, out)
            validate_final(out, target)
            framed.append(out)
    return framed, skipped


def cmd_frame(args) -> int:
    sub = submodule_dir()
    shots = for_lang(load_manifest(sub / "shots.yaml"), args.lang)
    state = RunState(work_root(), args.lang)
    only = set(args.shots.split(",")) if args.shots else None
    framed, skipped = frame_platform(state, shots, load_captions(args.lang, sub), args.platform, only)
    for p in framed:
        print(f"framed {p}")
    for shot, target in skipped:
        print(f"no raw yet: {shot} / {target}")
    return 0


BUDGET_MIB = 800  # the whole store-screenshots working tree (spec: submodule size budget)


def folder_sizes(root: Path) -> dict[str, int]:
    """Bytes per top-level and second-level folder of the submodule's working tree (.git and fonts excluded)."""
    sizes: dict[str, int] = {}
    for path in Path(root).rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(root)
        if rel.parts[0] in (".git", "__pycache__") or rel.parts[:2] == ("style", "fonts"):
            continue
        key = "/".join(rel.parts[:2]) if len(rel.parts) > 2 else rel.parts[0]
        sizes[key] = sizes.get(key, 0) + path.stat().st_size
    return sizes


def budget_report(root: Path, limit_mib: float = BUDGET_MIB) -> tuple[bool, list[str]]:
    """(within budget, lines): the total, the limit and, when over, the five largest folders."""
    sizes = folder_sizes(root)
    total = sum(sizes.values())
    lines = [f"submodule size: {total / 2**20:.1f} MiB of {limit_mib:g} MiB budget"]
    ok = total <= limit_mib * 2**20
    if not ok:
        for name, size in sorted(sizes.items(), key=lambda kv: -kv[1])[:5]:
            lines.append(f"  largest: {name} {size / 2**20:.1f} MiB")
    return ok, lines


def status_all(state_root: Path, shots, root: Path, limit_mib: float = BUDGET_MIB) -> tuple[bool, list[str]]:
    """Table language x target: `recorded/total`, `!n` for shots whose last check failed, then the size budget."""
    from .locales import ANDROID_LOCALES
    from .sweep import _check_key, _failed
    cols = ["play-phone", "play-seven", "play-ten", "ios-iphone-69", "ios-ipad-13"]
    lines = ["language  " + "  ".join(f"{c:>13}" for c in cols)]
    complete = True
    for loc in ANDROID_LOCALES:
        state = RunState(state_root, loc.app)
        bad = _failed(state_root, loc.app)
        cells = []
        for c in cols:
            used = [s for s in for_lang(shots, loc.app) if c in s.targets]
            if (c.startswith("ios-") and not loc.appstore) or (c.startswith("play-") and not loc.play):
                cells.append(f"{'-':>13}")
                continue
            have = len(used) - len(state.missing(used, [c]))
            nbad = sum((_check_key(c), s.id) in bad for s in used)
            complete &= have == len(used) and not nbad
            cells.append((f"{have}/{len(used)}" + (f" !{nbad}" if nbad else "")).rjust(13))
        lines.append(f"{loc.app:<9} " + "  ".join(cells))
    ok, size_lines = budget_report(root, limit_mib)
    return complete and ok, lines + size_lines + (["complete" if complete else "incomplete"])


def cmd_status(args) -> int:
    sub = submodule_dir()
    if args.all:
        ok, lines = status_all(work_root(), load_manifest(sub / "shots.yaml"), sub, args.limit_mib)
        print("\n".join(lines))
        return 0 if ok else 1
    if not args.lang:
        raise ShotError("status", "--lang or --all required")
    shots = for_lang(load_manifest(sub / "shots.yaml"), args.lang)
    state = RunState(work_root(), args.lang)
    complete = True
    for tid, used in state.jobs(shots).items():
        missing = state.missing(used, [tid])
        have_framed = sum(state.framed_ok(tid, s.id) for s in used)
        complete &= not missing and have_framed == len(used)
        print(f"{tid}: raw {len(used) - len(missing)}/{len(used)}, framed {have_framed}/{len(used)}"
              + (f", missing: {', '.join(s for s, _ in missing)}" if missing else ""))
    for tid in state.skipped_targets:
        print(f"{tid}: no listing for {args.lang}, skipped")
    print("complete" if complete else "incomplete")
    return 0 if complete else 1


def cmd_promote(args) -> int:
    sub = submodule_dir()
    shots = for_lang(load_manifest(sub / "shots.yaml"), args.lang)
    state = RunState(work_root(), args.lang)
    dest = Path(args.dest) if args.dest else (sub / "review" / args.lang if args.review else sub)
    skip_shots = frozenset(tuple(x.split(":", 1)) for x in (args.skip_shot or []))
    if not state.promote(shots, dest, frozenset(args.skip_target or []), skip_shots):
        print(f"{args.lang}: incomplete, nothing promoted (see `status`)")
        return 1
    print(f"promoted {args.lang} into {dest}")
    for tid in state.skipped_targets:
        print(f"skipped {tid}: no store listing for {args.lang} (English set is used there)")
    return 0


def register(sub) -> None:
    p = sub.add_parser("frame", help="frame all recorded raws of a platform")
    p.add_argument("--lang", required=True)
    p.add_argument("--platform", required=True, choices=sorted(PLATFORM_PREFIX))
    p.add_argument("--shots", help="comma separated shot ids")
    p.set_defaults(handler=cmd_frame)
    p = sub.add_parser("status", help="recorded/framed counts per target")
    p.add_argument("--lang")
    p.add_argument("--all", action="store_true", help="language x target table plus the submodule size budget")
    p.add_argument("--limit-mib", type=float, default=BUDGET_MIB)
    p.set_defaults(handler=cmd_status)
    p = sub.add_parser("promote", help="copy a complete language into the store layout")
    p.add_argument("--lang", required=True)
    p.add_argument("--review", action="store_true", help="promote into store-screenshots/review/<lang>")
    p.add_argument("--dest", help="explicit destination root")
    p.add_argument("--skip-target", action="append", help="leave this target's folder as it is (repeatable)")
    p.add_argument("--skip-shot", action="append", metavar="TARGET:SHOT",
                   help="accept this shot as missing on that target (repeatable), e.g. play-seven:formatted-note")
    p.set_defaults(handler=cmd_promote)
