import re

import pytest

from storeshots import android_driver, ui_text
from storeshots.errors import ShotError
from storeshots.ui_text import ANCHORS, ui_text as lookup, unescape_android

REPO = ui_text._REPO


def test_ui_text_reads_translation():
    de = ui_text._android_strings(REPO / "app/src/main/res/values-de/strings.xml")
    assert lookup("beta_dismiss", "de") == de["beta_notice_dismiss_until_update"]
    assert lookup("beta_dismiss", "de") != lookup("beta_dismiss", "en")


@pytest.mark.parametrize("raw,expected", [
    (r"Don\'t show again", "Don't show again"),
    (r"Say \"hi\"", 'Say "hi"'),
    (r"Wait…", "Wait…"),
    ('"quoted \\" text"', 'quoted " text'),
    (r"line\nbreak", "line\nbreak"),
])
def test_ui_text_unescapes_android(raw, expected):
    assert unescape_android(raw) == expected


def test_english_matches_the_drivers_old_literals():
    old = {"more_options": "More options", "workspaces_entry": "Workspaces", "beta_dismiss": "Dismiss until next update",
           "release_dismiss": "Don't show again", "close": "Close", "edit_labels": "Select or edit labels…",
           "menu": "Menu", "find": "Find", "create_index": "Create", "bookmark_popup": "Bookmark",
           "workspace_current": "%s (current)"}
    assert {a: lookup(a, "en") for a in old} == old
    assert android_driver.UI_TEXT == old  # the driver's defaults are the English texts
    assert lookup("creating_index", "en") == "Creating index for" and lookup("workspace_current", "en") == "%s (current)"


def test_ui_text_bibleview_source():
    de = ui_text._yaml(REPO / "app/bibleview-js/src/lang/de.yaml")
    assert lookup("edit_labels", "de") == de["assignLabelsMenuEntry1"]
    he = ui_text._yaml(REPO / "app/bibleview-js/src/lang/he.yaml")  # iw resource code -> he.yaml
    assert lookup("bookmark_popup", "iw") == he["addBookmark"]


def test_ui_text_missing_translation_falls_back_like_the_app(tmp_path):
    (tmp_path / "app/src/main/res/values").mkdir(parents=True)
    (tmp_path / "app/src/main/res/values-xx").mkdir()
    (tmp_path / "app/src/main/res/values/strings.xml").write_text(
        '<resources><string name="menu">Menu</string><string name="close">Close</string></resources>')
    (tmp_path / "app/src/main/res/values-xx/strings.xml").write_text(
        '<resources><string name="menu">Menü</string></resources>')
    ui_text.FALLBACKS.clear()
    assert ui_text.lookup("android", "menu", "xx", tmp_path) == "Menü"
    assert ui_text.lookup("android", "close", "xx", tmp_path) == "Close"
    assert ("xx", "android", "close") in ui_text.FALLBACKS and ("xx", "android", "menu") not in ui_text.FALLBACKS


def test_missing_english_resource_fails_naming_the_key(tmp_path):
    (tmp_path / "app/src/main/res/values").mkdir(parents=True)
    (tmp_path / "app/src/main/res/values/strings.xml").write_text("<resources/>")
    with pytest.raises(ShotError, match="nope"):
        ui_text.lookup("android", "nope", "de", tmp_path)


def test_every_anchor_has_a_key_the_driver_uses_and_english_exists():
    src = (REPO / "scripts/store-shots/storeshots/android_driver.py").read_text()
    used = set(re.findall(r'UI_TEXT\["(\w+)"\]', src))
    assert used <= set(ANCHORS), used - set(ANCHORS)
    for anchor, (source, key) in ANCHORS.items():
        lookup(anchor, "en")  # raises when the key is missing in English


def test_plan_carries_ui_text():
    from storeshots.capture import plan_for
    plan = plan_for([], "de", "play-phone", None)
    assert plan["app_lang"] == "de" and plan["ui_text"]["menu"] == lookup("menu", "de")


def test_creating_index_has_a_before_and_an_after_anchor():
    from storeshots.ui_text import ui_text
    assert ui_text("creating_index", "zh-rCN") == "为"
    assert ui_text("creating_index_after", "zh-rCN") == "建立索引"
    assert ui_text("creating_index_after", "en") == "…"
