import datetime as dt
import json

import pytest
from PIL import Image

from storeshots import sweep
from storeshots.manifest import Shot
from storeshots.state import RunState
from storeshots.targets import TARGETS


def mk(sid, *targets):
    return Shot(sid, sid, "none", None, False, list(targets), sid)


SHOTS = [mk("a", "play-phone", "play-seven"), mk("b", "play-phone", "play-seven"), mk("c", "play-phone")]


def record(root, lang, target, sid):
    state = RunState(root, lang)
    raw = state.raw_path(target, sid)
    raw.parent.mkdir(parents=True, exist_ok=True)
    Image.new("RGB", (10, 10)).save(raw)
    state.record(sid, target, raw)


def test_plan_resumes(tmp_path):
    """de complete on play-phone, fi half done: only fi's missing shots and the other languages remain."""
    for sid in "abc":
        record(tmp_path, "de", "play-phone", sid)
    record(tmp_path, "fi", "play-phone", "a")
    batches, failed = sweep.plan_batches(["de", "fi", "sv"], ["play-phone"], tmp_path, SHOTS)
    assert [(b.lang, b.shots) for b in batches] == [("fi", ("b", "c")), ("sv", ("a", "b", "c"))]
    assert failed == []


def test_plan_target_major_order(tmp_path):
    """Every language of a target before the next target: one AVD boot per target with pending work."""
    batches, _ = sweep.plan_batches(["de", "fi"], ["play-phone", "play-seven"], tmp_path, SHOTS)
    assert [b.target for b in batches] == ["play-phone", "play-phone", "play-seven", "play-seven"]
    # no pending work on play-seven -> that AVD is never booted
    for lang in ("de", "fi"):
        for sid in "ab":
            record(tmp_path, lang, "play-seven", sid)
    batches, _ = sweep.plan_batches(["de", "fi"], ["play-phone", "play-seven"], tmp_path, SHOTS)
    assert {b.target for b in batches} == {"play-phone"}


def test_failed_check_is_pending_again_only_with_force(tmp_path):
    for sid in "abc":
        record(tmp_path, "de", "play-phone", sid)
    (tmp_path / "de" / "checks.json").write_text(json.dumps({
        "android-play-phone/b": ["error: dump: English UI text 'x' in a de shot"],
        "android-play-phone/c": ["warning: dump: possibly clipped text 'y'"]}))
    batches, failed = sweep.plan_batches(["de"], ["play-phone"], tmp_path, SHOTS)
    assert batches == [] and failed == [("play-phone", "de", "b")]
    batches, failed = sweep.plan_batches(["de"], ["play-phone"], tmp_path, SHOTS, force=True)
    assert [(b.lang, b.shots) for b in batches] == [("de", ("b",))]


def test_only_shots_restricts_the_plan(tmp_path):
    batches, _ = sweep.plan_batches(["de"], ["play-phone"], tmp_path, SHOTS, only={"c"})
    assert [b.shots for b in batches] == [("c",)]


def test_until_stops_between_languages(tmp_path):
    now = dt.datetime(2026, 12, 9, 22, 0, tzinfo=sweep.HELSINKI)
    deadline = sweep.deadline_epoch("06:30", now)
    assert dt.datetime.fromtimestamp(deadline, sweep.HELSINKI) == dt.datetime(2026, 12, 10, 6, 30, tzinfo=sweep.HELSINKI)
    assert sweep.deadline_epoch("23:15", now) == dt.datetime(2026, 12, 9, 23, 15, tzinfo=sweep.HELSINKI).timestamp()
    assert not sweep.should_stop(deadline, deadline - 1)
    assert sweep.should_stop(deadline, deadline)
    stop = tmp_path / "STOP"
    assert not sweep.should_stop(None, 0, stop)
    stop.write_text("")
    assert sweep.should_stop(None, 0, stop)  # the maintainer asked for the Mac back


def test_bad_until_is_an_error():
    with pytest.raises(sweep.ShotError, match="HH:MM"):
        sweep.deadline_epoch("tomorrow")


def test_ios_sessions_hold_at_most_four_languages():
    batches = [sweep.Batch(t, l, ("x",)) for l in ("de", "fr", "es", "it", "nl") for t in ("ios-iphone-69", "ios-ipad-13")]
    sessions = sweep.ios_batches(batches)
    assert [sorted({b.lang for b in s}) for s in sessions] == [["de", "es", "fr", "it"], ["nl"]]
    assert all(len({b.lang for b in s}) <= 4 for s in sessions)


def test_languages_by_tier_skip_serbian_latin():
    assert "b+sr+Latn" not in sweep.languages("all")
    assert len(sweep.languages("all")) == 47  # 48 Play folders minus English
    assert "en" not in sweep.languages("1") and "de" in sweep.languages("1") and "af" in sweep.languages("2")


def test_budget_reports_over_limit(tmp_path, capsys):
    """A fixture tree over a lowered limit makes `status --all` exit 1 naming the largest folders."""
    from storeshots import cli
    root = tmp_path / "sub"
    for rel, size in (("android/de-DE/phone/01.jpg", 600_000), ("ios/de-DE/ipad-13/01.jpg", 200_000),
                      ("style/fonts/big.ttf", 5_000_000), (".git/objects/x", 9_000_000)):
        f = root / rel
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(b"0" * size)
    ok, lines = __import__("storeshots.pipeline", fromlist=["x"]).budget_report(root, limit_mib=0.5)
    assert not ok and "0.8 MiB of 0.5 MiB" in lines[0]            # fonts and .git are not counted
    assert lines[1].startswith("  largest: android/de-DE") and "ios/de-DE" in lines[2]
    ok, _ = __import__("storeshots.pipeline", fromlist=["x"]).budget_report(root, limit_mib=5)
    assert ok
