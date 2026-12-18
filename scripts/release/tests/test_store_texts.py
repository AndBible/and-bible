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


@pytest.mark.parametrize("text", ["Androidille", "Androidu", "Androida", "Androidra", "Android向け", "ANDROIDS2"])
def test_apple_text_android_any_inflection_fails(complete, text):
    make_apple(complete, "en-US", description=f"Sovellus {text} varten.")
    assert run(complete, "beta").returncode == 1


def test_apple_text_android_allowlist_and_apkg(complete):
    make_apple(complete, "en-US", description="Androids and apkg files are fine.")
    assert run(complete, "beta").returncode == 0


def test_apple_text_apk_cjk_fails(complete):
    make_apple(complete, "en-US", description="APK向け")
    assert run(complete, "beta").returncode == 1


def test_extra_ios_folders_do_not_crash(complete):
    write(complete / "fastlane/metadata/ios/review_information/first_name.txt", "Ada")
    write(complete / "fastlane/metadata/ios/copyright.txt", "2026")
    r = run(complete, "production")
    assert r.returncode == 0, r.stdout + r.stderr


def test_extra_locale_folder_is_validated_leniently(complete):
    write(complete / "fastlane/metadata/ios/de-DE/name.txt", "Android")
    r = run(complete, "production")
    assert r.returncode == 1 and "de-DE/name.txt" in r.stdout


def test_apple_release_notes_with_android_fails(complete):
    make_apple(complete, "en-US", release_notes="Android fixes")
    assert run(complete, "beta").returncode == 1


def test_play_listing_with_app_store_fails(complete):
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", "Get it on the App Store.")
    r = run(complete, "production")
    assert r.returncode == 1 and "full_description.txt" in r.stdout


def test_play_listing_may_name_apple_devices(complete):
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", "Runs on iPhone, iPad and Mac.")
    assert run(complete, "production").returncode == 0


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


def _fixture_play(tmp_path):
    play = tmp_path / "play"
    (play / "description-translations").mkdir(parents=True)
    write(play / "playstore-description.yml",
          "title: 'AndBible: Bible Study'\nshort_description: 'Study'\nsubtitle_1: Bible Study tool\nbody: x\n")
    write(play / "description-translations/en-US.yml", "title: ''\n")
    write(play / "description-translations/fi-FI.yml",
          "title: 'AndBible: Raamattu'\nshort_description: 'Android-sovellus'\nsubtitle_1: Raamattu Androidille\nbody: y\n")
    write(play / "full_description_template_plaintext.txt", "{{subtitle_1}} {{body}}")
    write(play / "appstore.yml", "support_url: https://a.org\nmarketing_url: https://a.org\nprivacy_url: https://a.org/p\n"
          "keywords:\n  en-US: bible\n  fi: raamattu\n")
    write(play / "constants.yml", "homepage_url: https://a.org\n")
    return play


def test_renderer_non_english_writes_only_language_independent_files(tmp_path):
    play, out = _fixture_play(tmp_path), tmp_path / "out"
    load_renderer().render_appstore(play, out, ["en-US", "fi"])
    assert {p.name for p in (out / "fi").glob("*.txt")} == {
        "name.txt", "keywords.txt", "support_url.txt", "marketing_url.txt", "privacy_url.txt"}
    assert (out / "fi/keywords.txt").read_text() == "raamattu"
    assert (out / "en-US/description.txt").exists()


def test_renderer_reports_limit_problems_and_cli_exits_nonzero(tmp_path):
    play, out = _fixture_play(tmp_path), tmp_path / "out"
    write(play / "playstore-description.yml", "title: '" + "T" * 31 + "'\nshort_description: s\nsubtitle_1: s\nbody: x\n")
    assert load_renderer().render_appstore(play, out, ["en-US"])
    r = subprocess.run([sys.executable, str(REPO / "play/compile_appstore.py"), "--play-dir", str(play),
                        "--out", str(out)], capture_output=True, text=True)
    assert r.returncode == 1


def test_neutralize_no_double_the():
    n = load_renderer().neutralize
    assert "the the" not in n("Get it on the Google Play")
    assert n("on Google Play and F-Droid") == "on the App Store"


def test_locale_tables_roundtrip():
    assert store_locales.ASC_LOCALES["en-US"] == "en-US"
    play_dirs = {p.name for p in (REPO / "fastlane/metadata/android").iterdir()}
    for asc, play in store_locales.ASC_LOCALES.items():
        assert play in play_dirs, (asc, play)
    assert len(set(store_locales.ASC_LOCALES.values())) == len(store_locales.ASC_LOCALES)
    assert store_locales.play_to_asc(store_locales.asc_to_play("fi")) == "fi"


def test_platform_android_ignores_broken_apple_texts(complete):
    make_apple(complete, "en-US", description="Works on Android.")
    assert run(complete, "production", "--platform", "android").returncode == 0
    assert run(complete, "production", "--platform", "both").returncode == 1


def test_platform_ios_ignores_broken_play_texts(complete):
    write(complete / "fastlane/metadata/android/en-US/title.txt", "x" * 31)
    assert run(complete, "production", "--platform", "ios").returncode == 0
    r = run(complete, "production", "--platform", "android")
    assert r.returncode == 1 and "title.txt" in r.stdout


def test_platform_ios_needs_english_changelog_for_whats_to_test(complete):
    (complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt").unlink()
    r = run(complete, "beta", "--platform", "ios")
    assert r.returncode == 1 and "changelog" in r.stdout


def test_platform_ios_english_changelog_must_be_apple_clean(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "Fixes for Android.")
    assert run(complete, "beta", "--platform", "ios").returncode == 1
    assert run(complete, "beta", "--platform", "android").returncode == 0


def test_platform_default_is_both(complete):
    make_apple(complete, "en-US", description="Works on Android.")
    assert run(complete, "beta").returncode == 1


def test_beta_play_listing_problems_are_warnings(complete):
    # A beta promote skips the Play listing upload, so a broken listing must not block it.
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", "x" * 4157)
    write(complete / "fastlane/metadata/android/en-US/short_description.txt", "Get it on the App Store")
    r = run(complete, "beta", "--platform", "android")
    assert r.returncode == 0, r.stdout
    assert "warning" in r.stdout and "full_description.txt" in r.stdout
    assert run(complete, "production", "--platform", "android").returncode == 1


def test_beta_play_changelog_problems_stay_errors(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "x" * 501)
    assert run(complete, "beta", "--platform", "android").returncode == 1


def test_platform_both_english_changelog_must_be_apple_clean(complete):
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "Fixes for Android.")
    r = run(complete, "beta", "--platform", "both")
    assert r.returncode == 1 and f"changelogs/{VC}.txt" in r.stdout
    write(complete / f"fastlane/metadata/android/en-US/changelogs/{VC}.txt", "Fixes for iPhone.")
    assert run(complete, "beta", "--platform", "both").returncode == 1


# --- Apple 2.3.10: other mobile platforms and alternative marketplaces are banned, desktop OSes are not ---

@pytest.mark.parametrize("word", ["Microsoft Store", "Galaxy Store", "AppGallery", "Amazon Appstore", "Flathub"])
def test_apple_text_with_alternative_marketplace_fails(complete, word):
    make_apple(complete, "en-US", description=f"Also on the {word}.")
    r = run(complete, "production")
    assert r.returncode == 1 and "banned word" in r.stdout, r.stdout


@pytest.mark.parametrize("text", ["On iPhone, iPad, Mac, Windows and Linux.", "Your phone, tablet and computer."])
def test_apple_text_may_name_desktop_platforms(complete, text):
    make_apple(complete, "en-US", description=text, promotional_text=text[:100])
    r = run(complete, "production")
    assert r.returncode == 0, r.stdout


# --- Flathub metainfo and Microsoft Store listing limits ---

METAINFO = "desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml"
LISTING = "packaging/windows/store/listing.csv"


def make_metainfo(root, name="AndBible", summary="Offline Bible study"):
    write(root / METAINFO, f"<component><name>{name}</name><summary>{summary}</summary>"
                           "<description><p>Text.</p></description></component>")


def make_listing(root, description="Desc", short="Short", title="AndBible: Bible Study"):
    import csv
    import io
    buf = io.StringIO()
    w = csv.writer(buf)
    w.writerow(["Field", "ID", "Type (Type)", "default", "en"])
    for field, value in (("Description", description), ("Title", title), ("ShortDescription", short),
                         ("ReleaseNotes", "")):
        w.writerow([field, 1, "Text", "", value])
    write(root / LISTING, buf.getvalue())


def run_desktop(root):
    return subprocess.run([sys.executable, str(CHECK), "--root", str(root), "--mode", "production",
                           "--platform", "desktop"], capture_output=True, text=True)


def test_desktop_valid_texts_pass(tree):
    make_metainfo(tree)
    make_listing(tree)
    r = run_desktop(tree)
    assert r.returncode == 0, r.stdout


def test_flathub_summary_over_35_fails(tree):
    make_metainfo(tree, summary="x" * 36)
    make_listing(tree)
    r = run_desktop(tree)
    assert r.returncode == 1 and "summary" in r.stdout and "35" in r.stdout


def test_flathub_summary_35_passes(tree):
    make_metainfo(tree, summary="x" * 35)
    make_listing(tree)
    assert run_desktop(tree).returncode == 0


def test_flathub_summary_ending_in_full_stop_or_repeating_name_fails(tree):
    make_listing(tree)
    make_metainfo(tree, summary="Offline Bible study.")
    assert run_desktop(tree).returncode == 1
    make_metainfo(tree, summary="AndBible for study")
    assert run_desktop(tree).returncode == 1


def test_flathub_name_must_be_under_20(tree):
    make_listing(tree)
    make_metainfo(tree, name="n" * 20)
    assert run_desktop(tree).returncode == 1


def test_microsoft_description_limits(tree):
    make_metainfo(tree)
    make_listing(tree, description="x" * 10001)
    assert run_desktop(tree).returncode == 1
    make_listing(tree, description="x" * 10000, short="y" * 1001)
    assert run_desktop(tree).returncode == 1
    make_listing(tree, description="x" * 10000, short="y" * 1000)
    assert run_desktop(tree).returncode == 0


def test_desktop_texts_have_no_other_marketplaces_or_markers(tree):
    make_metainfo(tree)
    make_listing(tree, description="Get it on Google Play. TODO")
    r = run_desktop(tree)
    assert r.returncode == 1 and "banned word" in r.stdout and "marker" in r.stdout


def test_desktop_absent_files_are_ignored_for_both(complete):
    assert run(complete, "production").returncode == 0


def test_renderer_uses_translated_appstore_texts_when_present(tmp_path):
    play, out = _fixture_play(tmp_path), tmp_path / "out"
    write(play / "full_description_template_plaintext.txt", "{{paragraph_1_1}} {{body}}")
    write(play / "playstore-description.yml", (play / "playstore-description.yml").read_text() + "paragraph_1_1: p\n")
    write(play / "appstore-translations/fi-FI.yml",
          "subtitle: Raamattu kaikilla laitteilla\nparagraph_1_1: iPhonelle, iPadille ja Macille\n"
          "promotional_text: Uusi AndBible 6.0\n")
    load_renderer().render_appstore(play, out, ["fi"])
    fi = {p.name: p.read_text() for p in (out / "fi").glob("*.txt")}
    assert fi["subtitle.txt"] == "Raamattu kaikilla laitteilla"
    assert fi["promotional_text.txt"] == "Uusi AndBible 6.0"
    # the Play translation's own wording (Androidille) must not leak into the Apple description
    assert fi["description.txt"].startswith("iPhonelle, iPadille ja Macille")
    assert "iPhonelle" in fi["description.txt"]


def test_renderer_en_us_overrides_replace_play_wording(tmp_path):
    play, out = _fixture_play(tmp_path), tmp_path / "out"
    write(play / "appstore.yml", (play / "appstore.yml").read_text() +
          "overrides:\n  en-US:\n    variables:\n      body: apple body\n    fields:\n      promotional_text: Promo\n")
    load_renderer().render_appstore(play, out, ["en-US"])
    assert "apple body" in (out / "en-US/description.txt").read_text()
    assert (out / "en-US/promotional_text.txt").read_text() == "Promo"


def test_renderer_translated_appstore_text_over_limit_is_reported(tmp_path):
    play, out = _fixture_play(tmp_path), tmp_path / "out"
    write(play / "appstore-translations/fi-FI.yml", "subtitle: " + "x" * 31 + "\nparagraph_1_1: a\npromotional_text: b\n")
    assert any("subtitle" in p for p in load_renderer().render_appstore(play, out, ["fi"]))


@pytest.mark.parametrize("url", ["https://github.com/sponsors/AndBible", "https://shop.andbible.org/", "https://www.paypal.com/donate"])
def test_apple_text_with_donation_link_fails(complete, url):
    make_apple(complete, "en-US", description=f"Support us: {url}")
    r = run(complete, "production")
    assert r.returncode == 1 and "donation" in r.stdout, r.stdout


def test_play_text_may_have_donation_links(complete):
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", "Sponsor: https://github.com/sponsors/AndBible")
    assert run(complete, "production").returncode == 0


@pytest.mark.parametrize("text", ["Get it on Google\nPlay.", "Get the APKs here", "On Google   Play"])
def test_apple_banned_words_match_plural_and_whitespace_variants(complete, text):
    make_apple(complete, "en-US", description=text)
    assert run(complete, "production").returncode == 1


def test_malformed_metainfo_is_reported_not_a_traceback(tree):
    write(tree / METAINFO, "<component><name>x</component>")
    r = run_desktop(tree)
    assert r.returncode == 1 and "not well-formed" in r.stdout and "Traceback" not in r.stderr


@pytest.mark.parametrize("text", ["Андроид", "Андроїд", "アンドロイド", "안드로이드", "安卓", "أندرويد", "अँड्रॉइड", "अंड्रॉइड", "אנדרואיד", "แอนดรอยด์", "ஆண்ட்ராய்டு", "ఆండ్రాయిడ్", "অ্যান্ড্রয়েড", "اینڈرائیڈ", "ანდროიდი", "Android"])
def test_apple_text_with_native_script_android_fails(complete, text):
    make_apple(complete, "en-US", description=f"Text {text} text")
    r = run(complete, "production")
    assert r.returncode == 1 and "banned word" in r.stdout, r.stdout


def test_treasure_of_scripture_misspelling_fails_everywhere(complete):
    make_apple(complete, "en-US", description="Treasure of Scripture Knowledge")
    assert run(complete, "production").returncode == 1
    make_apple(complete, "en-US")
    write(complete / "fastlane/metadata/android/en-US/full_description.txt", "See Treasure of Scripture Knowledge")
    assert run(complete, "production").returncode == 1


@pytest.mark.parametrize("field", ["name", "subtitle"])
@pytest.mark.parametrize("space", [" ", " ", " "])
def test_apple_name_and_subtitle_reject_non_ascii_whitespace(complete, field, space):
    # App Store Connect refuses these: "'name' must not contain invalid whitespace characters" (6.0.1294, fr-FR).
    write(complete / f"fastlane/metadata/ios/en-US/{field}.txt", f"AndBible{space}: Bible Study")
    r = run(complete, "production")
    assert r.returncode == 1 and "whitespace" in r.stdout and f"{field}.txt" in r.stdout, r.stdout


def test_apple_description_may_keep_narrow_no_break_space(complete):
    write(complete / "fastlane/metadata/ios/en-US/description.txt", "AndBible : une Bible.")
    r = run(complete, "production")
    assert r.returncode == 0, r.stdout


@pytest.mark.parametrize("mode", ["beta", "production"])
@pytest.mark.parametrize("loc", ["yue", "eo"])
def test_play_folder_with_unsupported_locale_fails(complete, mode, loc):
    # supply sends every folder; Play answers "<loc> - Invalid request" and drops the whole edit (6.0.1294).
    make_play(complete, loc, changelog="Fixes.")
    r = run(complete, mode)
    assert r.returncode == 1 and loc in r.stdout and "Play" in r.stdout, r.stdout


def test_play_zh_hk_folder_is_accepted(complete):
    make_play(complete, "zh-HK", changelog="Fixes.")
    r = run(complete, "production")
    assert r.returncode == 0, r.stdout


def test_play_listing_locales_cover_every_play_folder_of_the_app_store_table():
    assert set(store_locales.ASC_LOCALES.values()) <= store_locales.PLAY_LISTING_LOCALES
