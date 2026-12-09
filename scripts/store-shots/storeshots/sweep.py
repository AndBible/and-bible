"""Planning for the batch runners (`sweep-android.sh`, `sweep-ios.sh`): which (target, language, shots) still need a
capture, in an order that boots each emulator once, and when a night's run has to stop.

Resume rule: a shot is pending when it has no recorded raw. A recorded shot whose last `check-shots` failed is
listed as failed and is NOT captured again unless `force` (fix the cause, then `--force`)."""
from __future__ import annotations

import datetime as dt
import json
from dataclasses import dataclass
from pathlib import Path
from zoneinfo import ZoneInfo

from .errors import ShotError
from .locales import ANDROID_LOCALES, IOS_LOCALES, locale_for
from .manifest import Shot, for_lang
from .state import RunState
from .targets import TARGETS

ANDROID_TARGETS = ["play-phone", "play-seven", "play-ten"]
IOS_TARGETS = ["ios-iphone-69", "ios-ipad-13"]  # ios-iphone-65 is framed from the iphone-69 raws
HELSINKI = ZoneInfo("Europe/Helsinki")


@dataclass(frozen=True)
class Batch:
    target: str
    lang: str
    shots: tuple[str, ...]


def languages(tier: str | None = None, langs: list[str] | None = None, platform: str = "android") -> list[str]:
    """`langs` as given, else the platform's languages of the tier ("1", "2", "all"); Serbian Latin has no Play folder."""
    if langs:
        for l in langs:
            locale_for(l)  # raises for unknown codes
        return list(langs)
    if platform == "ios":
        return [l.app for l in IOS_LOCALES if l.app != "en"]
    wanted = {"1": {1}, "2": {2}, "all": {1, 2}}.get(tier or "all")
    if wanted is None:
        raise ShotError("sweep", f"unknown tier {tier!r} (1, 2 or all)")
    return [l.app for l in ANDROID_LOCALES if l.tier in wanted and l.play]


def _failed(state_root: Path, lang: str) -> set[tuple[str, str]]:
    """(target dir key, shot) with an error in the last checks.json, keyed like shot_check: `<dir>/<shot>`."""
    path = Path(state_root) / lang / "checks.json"
    if not path.exists():
        return set()
    out = set()
    for key, problems in json.loads(path.read_text()).items():
        if "/" in key and any(p.startswith("error") for p in problems):
            d, shot = key.rsplit("/", 1)
            out.add((d, shot))
    return out


def _check_key(target: str) -> str:
    return f"android-{target}" if target.startswith("play-") else target.replace("ios-iphone-69", "ios-iphone").replace(
        "ios-ipad-13", "ios-ipad")


def plan_batches(langs: list[str], targets: list[str], state_root: Path, shots: list[Shot],
                 force: bool = False, only: set[str] | None = None) -> tuple[list[Batch], list[tuple[str, str, str]]]:
    """(batches, failed). Target-major: every language of the first target, then the next target, so an AVD boots
    once per night. `failed` lists (target, lang, shot) recorded with a failed check and left alone."""
    batches: list[Batch] = []
    failed: list[tuple[str, str, str]] = []
    for target in targets:
        if target not in TARGETS:
            raise ShotError("sweep", f"unknown target {target}")
        for lang in langs:
            state = RunState(state_root, lang)
            bad = _failed(state_root, lang)
            pending = []
            for s in for_lang(shots, lang):
                if target not in s.targets or (only and s.id not in only):
                    continue
                recorded = state.recorded(s.id, target) is not None
                if recorded and (_check_key(target), s.id) in bad:
                    failed.append((target, lang, s.id))
                    if force:
                        pending.append(s.id)
                elif not recorded or (force and only and s.id in only):
                    pending.append(s.id)
            if pending:
                batches.append(Batch(target, lang, tuple(pending)))
    return batches, failed


def deadline_epoch(until: str, now: dt.datetime | None = None) -> float:
    """Epoch seconds of the next HH:MM Helsinki time (today if still ahead, else tomorrow)."""
    now = (now or dt.datetime.now(HELSINKI)).astimezone(HELSINKI)
    try:
        h, m = (int(x) for x in until.split(":"))
        target = now.replace(hour=h, minute=m, second=0, microsecond=0)
    except ValueError as e:
        raise ShotError("sweep", f"--until wants HH:MM, got {until!r}") from e
    if target <= now:
        target += dt.timedelta(days=1)
    return target.timestamp()


def should_stop(deadline: float | None, now: float, stop_file: Path | None = None) -> bool:
    """Checked between languages: the deadline passed or the stop file exists."""
    return (deadline is not None and now >= deadline) or bool(stop_file and Path(stop_file).exists())


def ios_batches(batches: list[Batch], per_session: int = 4) -> list[list[Batch]]:
    """Groups the iOS work into Mac sessions of at most `per_session` distinct languages (device order kept)."""
    sessions: list[list[Batch]] = []
    langs_in: list[set[str]] = []
    for b in batches:
        for i, session in enumerate(sessions):
            if b.lang in langs_in[i] or len(langs_in[i]) < per_session:
                session.append(b)
                langs_in[i].add(b.lang)
                break
        else:
            sessions.append([b])
            langs_in.append({b.lang})
    return sessions


def register(sub) -> None:
    p = sub.add_parser("sweep-plan", help="print the pending (target, language, shots) batches, one per line")
    p.add_argument("--platform", choices=["android", "ios"], default="android")
    p.add_argument("--langs")
    p.add_argument("--tier")
    p.add_argument("--targets")
    p.add_argument("--shots")
    p.add_argument("--force", action="store_true")
    p.set_defaults(handler=cmd_sweep_plan)
    p = sub.add_parser("sweep-deadline", help="epoch seconds of the next HH:MM Helsinki time")
    p.add_argument("--until", required=True)
    p.set_defaults(handler=lambda a: print(int(deadline_epoch(a.until))) or 0)


def cmd_sweep_plan(args) -> int:
    from .manifest import load_manifest
    from .pipeline import submodule_dir
    from .state import work_root
    langs = languages(args.tier, args.langs.split(",") if args.langs else None, args.platform)
    default_targets = ANDROID_TARGETS if args.platform == "android" else IOS_TARGETS
    targets = args.targets.split(",") if args.targets else default_targets
    only = set(args.shots.split(",")) if args.shots else None
    shots = load_manifest(submodule_dir() / "shots.yaml")
    batches, failed = plan_batches(langs, targets, work_root(), shots, args.force, only)
    for b in batches:
        print(f"{b.target}\t{b.lang}\t{','.join(b.shots)}")
    for target, lang, shot in failed:
        import sys
        print(f"failed check, not re-captured (use --force): {target} {lang} {shot}", file=sys.stderr)
    return 0
