"""Tests for play/compile_appstore.py, scripts/release/check-store-texts.py and store_locales.py."""
import importlib.util
import subprocess
import sys
import textwrap
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[3]
CHECK = REPO / "scripts" / "release" / "check-store-texts.py"
sys.path.insert(0, str(REPO / "scripts" / "release"))
import store_locales  # noqa: E402


def load_renderer():
    spec = importlib.util.spec_from_file_location("compile_appstore", REPO / "play" / "compile_appstore.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


VC = 1289
APPLE_FILES = ["name", "subtitle", "description", "keywords", "promotional_text",
               "support_url", "marketing_url", "privacy_url", "release_notes"]


def write(path: Path, text: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def make_apple(root: Path, asc: str, **overrides):
    values = dict(name="AndBible", subtitle="Bible study", description="A Bible app.", keywords="bible,study",
                  promotional_text="Study", support_url="https://andbible.org", marketing_url="https://andbible.org",
                  privacy_url="https://andbible.org/privacy/", release_notes="Fixes.")
    values.update(overrides)
    for k, v in values.items():
        if v is not None:
            write(root / "fastlane/metadata/ios" / asc / f"{k}.txt", v)


def make_play(root: Path, play: str, changelog=None, **overrides):
    base = root / "fastlane/metadata/android" / play
    values = dict(title="AndBible", short_description="Short", full_description="Full text.")
    values.update(overrides)
    for k, v in values.items():
        write(base / f"{k}.txt", v)
    if changelog is not None:
        write(base / "changelogs" / f"{VC}.txt", changelog)


@pytest.fixture
def tree(tmp_path):
    write(tmp_path / "version.properties", f"versionMajorMinor=6.0\nversionCode={VC}\nversionNameSuffix=-beta\n")
    return tmp_path


@pytest.fixture
def complete(tree, monkeypatch):
    """A tree that is complete for a single required locale pair (en-US)."""
    monkeypatch.setattr(store_locales, "ASC_LOCALES", {"en-US": "en-US"})
    make_play(tree, "en-US", changelog="Fixes.")
    make_apple(tree, "en-US")
    return tree


def run(root, mode, *extra):
    # Restrict the required locale set to en-US for the tmp tree.
    return subprocess.run([sys.executable, str(CHECK), "--root", str(root), "--mode", mode,
                           "--locales", "en-US", *extra], capture_output=True, text=True)


def test_complete_tree_passes(complete):
    r = run(complete, "production")
    assert r.returncode == 0, r.stdout + r.stderr


def test_changelog_over_500_fails(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "x" * 501)
    r = run(complete, "beta")
    assert r.returncode == 1 and "changelogs" in r.stdout and "500" in r.stdout


def test_changelog_exactly_500_passes(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "x" * 500)
    assert run(complete, "beta").returncode == 0


@pytest.mark.parametrize("word", ["Android", "android", "Google Play", "F-Droid", "APK"])
def test_apple_text_with_banned_word_fails(complete, word):
    make_apple(complete, "en-US", description=f"Works great on {word} too.")
    r = run(complete, "beta")
    assert r.returncode == 1 and "description.txt" in r.stdout


def test_apple_text_android_whole_word_only(complete):
    make_apple(complete, "en-US", description="Androids and apkg files are fine.")
    assert run(complete, "beta").returncode == 0


def test_apple_release_notes_with_android_fails(complete):
    make_apple(complete, "en-US", release_notes="Android fixes")
    assert run(complete, "beta").returncode == 1


@pytest.mark.parametrize("word", ["iPhone", "iPad", "App Store"])
def test_play_text_with_apple_word_fails(complete, word):
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", f"Runs on {word}.")
    r = run(complete, "beta")
    assert r.returncode == 1 and "full_description.txt" in r.stdout


def test_play_changelog_with_apple_word_fails(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "Now also on iPad")
    assert run(complete, "beta").returncode == 1


def test_keywords_over_100_bytes_fails_multibyte(complete):
    # 60 chars of 2-byte letters = 120 bytes but only 60 characters.
    make_apple(complete, "en-US", keywords="ä" * 60)
    r = run(complete, "beta")
    assert r.returncode == 1 and "keywords.txt" in r.stdout


def test_keywords_100_bytes_passes(complete):
    make_apple(complete, "en-US", keywords="a" * 100)
    assert run(complete, "beta").returncode == 0


@pytest.mark.parametrize("name,limit", [("name", 30), ("subtitle", 30), ("promotional_text", 170)])
def test_apple_field_limits(complete, name, limit):
    make_apple(complete, "en-US", **{name: "x" * (limit + 1)})
    assert run(complete, "beta").returncode == 1
    make_apple(complete, "en-US", **{name: "x" * limit})
    assert run(complete, "beta").returncode == 0


def test_apple_description_and_release_notes_limit(complete):
    make_apple(complete, "en-US", description="x" * 4001)
    assert run(complete, "beta").returncode == 1
    make_apple(complete, "en-US", description="x" * 4000, release_notes="y" * 4001)
    assert run(complete, "beta").returncode == 1


def test_placeholder_marker_fails(complete):
    make_apple(complete, "en-US", description="Hello {{ title }}")
    assert run(complete, "beta").returncode == 1


def test_untranslated_marker_fails(complete):
    make_apple(complete, "en-US", subtitle="TODO translate")
    assert run(complete, "beta").returncode == 1


def test_empty_file_fails(complete):
    make_apple(complete, "en-US", subtitle="  \n")
    assert run(complete, "beta").returncode == 1


def test_beta_mode_missing_translation_warns_exit0(complete):
    write(complete / "fastlane/metadata/android/de-DE/full_description.txt", "Text")
    r = run(complete, "beta", "--locales", "en-US,de-DE")
    assert r.returncode == 0
    assert "de-DE" in r.stdout and "warning" in r.stdout


def test_production_mode_missing_translation_fails(complete):
    write(complete / "fastlane/metadata/android/de-DE/full_description.txt", "Text")
    r = run(complete, "production", "--locales", "en-US,de-DE")
    assert r.returncode == 1
    assert "changelogs" in r.stdout and "de-DE" in r.stdout


def test_production_missing_apple_locale_fails(complete):
    r = run(complete, "production", "--locales", "en-US,de-DE")
    assert r.returncode == 1
    assert "ios/de-DE" in r.stdout


def test_production_missing_apple_file_fails(complete):
    (complete / "fastlane/metadata/ios/en-US/keywords.txt").unlink()
    r = run(complete, "production")
    assert r.returncode == 1 and "keywords.txt" in r.stdout
    assert run(complete, "beta").returncode == 0  # only a warning in beta


def test_english_changelog_must_match_version_code(complete):
    (complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt").unlink()
    write(complete / "fastlane/metadata/android/en-US/changelogs/1288.txt", "Old")
    for mode in ("beta", "production"):
        r = run(complete, mode)
        assert r.returncode == 1 and f"{VC}.txt" in r.stdout
    assert run(complete, "beta", "--version-code", "1288").returncode == 0


def test_version_code_read_from_version_properties(complete):
    write(complete / "version.properties", "versionCode=1290\n")
    assert run(complete, "beta").returncode == 1  # no 1290.txt


def test_renderer_strips_platform_words(tmp_path):
    play = tmp_path / "play"
    (play / "description-translations").mkdir(parents=True)
    (play / "plaintext-descriptions").mkdir()
    write(play / "playstore-description.yml",
          "title: 'AndBible: Bible Study'\nshort_description: 'Study the Bible on Android'\n"
          "subtitle_1: Bible Study tool\nbody: >\n  An offline Bible app for Android, also on Google Play and F-Droid (APK).\n")
    write(play / "description-translations/en-US.yml", "title: ''\nbody: ''\n")
    write(play / "full_description_template_plaintext.txt", "{{subtitle_1}}\n\n{{body}}\n")
    write(play / "appstore.yml", textwrap.dedent("""\
        support_url: https://andbible.org
        marketing_url: https://andbible.org
        privacy_url: https://andbible.org/privacy/
        keywords:
          en-US: bible,study
        """))
    write(play / "constants.yml", "homepage_url: https://andbible.org\n")
    out = tmp_path / "out"
    render = load_renderer()
    render.render_appstore(play, out, ["en-US"])
    texts = {p.name: p.read_text() for p in (out / "en-US").glob("*.txt")}
    assert "release_notes.txt" not in texts
    assert set(texts) == {"name.txt", "subtitle.txt", "description.txt", "keywords.txt", "promotional_text.txt",
                          "support_url.txt", "marketing_url.txt", "privacy_url.txt"}
    import re
    for name, t in texts.items():
        assert not re.search(r"\b(android|google play|f-droid|apk)\b", t, re.I), (name, t)
    assert "offline Bible app" in texts["description.txt"]


def test_locale_tables_roundtrip():
    assert store_locales.ASC_LOCALES["en-US"] == "en-US"
    play_dirs = {p.name for p in (REPO / "fastlane/metadata/android").iterdir()}
    for asc, play in store_locales.ASC_LOCALES.items():
        assert play in play_dirs, (asc, play)
    assert len(set(store_locales.ASC_LOCALES.values())) == len(store_locales.ASC_LOCALES)
    assert store_locales.play_to_asc(store_locales.asc_to_play("fi")) == "fi"
