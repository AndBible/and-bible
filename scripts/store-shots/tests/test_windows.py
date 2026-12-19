import re
import sqlite3
import uuid
import zipfile
from pathlib import Path

import pytest
import yaml
from PIL import Image

from storeshots.errors import ShotError
from storeshots.locales import ANDROID_LOCALES
from storeshots.manifest import load_manifest
from storeshots.windows import (check_png, complete, device_settings, group, msix_identity, patch_settings, same_language,
                                store_langs, ui_tag, uncovered, windows_plan, workspace_id)
from storeshots.windows_driver import blank_cursor

REPO = Path(__file__).resolve().parents[3]
SUB = REPO / "store-screenshots"
TRANSLATIONS = REPO / "packaging" / "windows" / "store" / "translations"


def content(lang):
    return yaml.safe_load((SUB / "demo-content" / lang / "content.yaml").read_text())


def test_ui_tag_matches_the_string_table_generator():
    """locale_pref must name a tag of the shared string table, which strings-gen derives from the Android qualifier;
    a tag it does not know makes the app fall back to English silently."""
    model = (REPO / "strings-gen/src/main/kotlin/net/bible/stringsgen/Model.kt").read_text()
    special = dict(re.findall(r'"values-([^"]+)" -> "([^"]+)"', model))
    assert special, "qualifierToTag mapping not found"
    for loc in ANDROID_LOCALES:
        if loc.app == "en":
            continue
        assert ui_tag(loc.app) == special.get(loc.app, loc.app), loc.app
    assert ui_tag("zh-rCN") == "zh-Hans" and ui_tag("iw") == "he" and ui_tag("fi") == "fi"


def test_store_langs_cover_every_listing_translation_and_have_demo_content():
    langs = store_langs(TRANSLATIONS)
    files = [f for f in TRANSLATIONS.glob("*.yaml") if f.stem != "en-US"]
    assert len(langs) == len(files) and len(set(langs)) == len(langs)
    assert "en" not in langs and "fi" in langs and "nb" in langs and "in" in langs and "b+sr+RS" in langs
    for lang in langs:
        assert (SUB / "demo-content" / lang / "content.yaml").exists(), lang


def test_store_langs_rejects_an_unknown_folder(tmp_path):
    (tmp_path / "xx-YY.yaml").write_text("")
    with pytest.raises(ShotError):
        store_langs(tmp_path)


@pytest.mark.parametrize("n", [1, 2, 3, 4, 7])
def test_groups_are_disjoint_contiguous_and_complete(n):
    langs = [f"l{i}" for i in range(46)]
    parts = [group(langs, f"{k}/{n}") for k in range(1, n + 1)]
    assert sum(parts, []) == langs
    assert max(map(len, parts)) - min(map(len, parts)) <= 1


@pytest.mark.parametrize("spec", ["0/3", "4/3", "1-3", "a/b"])
def test_group_spec_is_checked(spec):
    with pytest.raises(ShotError):
        group(["a"], spec)


def test_plan_english_matches_the_hand_made_set():
    plan = windows_plan(load_manifest(SUB / "shots.yaml"), "en", content("en"), content("en"))
    assert [s.file for s in plan] == ["01-strongs-parallel", "02-studypad", "03-bookmarks-labels", "04-crossrefs",
                                      "05-night-split"]
    assert [s.workspace for s in plan] == ["Greek word study", "Parable of the Sower", "Character of God",
                                           "Psalm 33 sermon", "Gospel of John"]
    assert [s.night for s in plan] == [False, False, False, False, True]
    # Jeremiah 9:24's bookmark, one verse below the workspace key Jeremiah 9:23
    assert [s.verse_delta for s in plan] == [None, None, 1, None, None]
    assert (SUB / "windows" / "en" / "01-strongs-parallel.png").exists()


def test_plan_uses_the_translated_workspace_names():
    plan = windows_plan(load_manifest(SUB / "shots.yaml"), "fi", content("fi"), content("en"))
    assert plan[2].workspace == content("fi")["workspaces"][0]["name"]
    assert plan[2].verse_delta == 1


def test_plan_renumbers_when_a_shot_is_skipped():
    plan = windows_plan(load_manifest(SUB / "shots.yaml"), "tr", content("tr"), content("en"))
    assert [s.file for s in plan] == ["01-strongs-parallel", "02-studypad", "03-crossrefs", "04-night-split"]


def test_device_settings():
    assert device_settings("zh-rCN", True).splitlines() == [
        "locale_pref=zh-Hans", "night_mode_pref3=manual", "night_mode_pref=true"]
    assert "night_mode_pref=false" in device_settings("fi", False)


def test_workspace_id_and_settings_patch(tmp_path):
    ws = tmp_path / "workspaces.sqlite3"
    ids = [uuid.uuid4(), uuid.uuid4()]
    con = sqlite3.connect(ws)
    con.execute("CREATE TABLE Workspace (name TEXT NOT NULL, id BLOB NOT NULL)")
    con.executemany("INSERT INTO Workspace VALUES (?, ?)", [("A", ids[0].bytes), ("B", ids[1].bytes)])
    con.commit(); con.close()
    assert workspace_id(ws, "B") == str(ids[1])
    with pytest.raises(ShotError):
        workspace_id(ws, "missing")
    settings = tmp_path / "settings.sqlite3"
    con = sqlite3.connect(settings)
    con.execute("CREATE TABLE StringSetting (key TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(key))")
    con.execute("INSERT INTO StringSetting VALUES ('current_workspace_id', 'old'), ('other', 'x')")
    con.commit(); con.close()
    patch_settings(settings, str(ids[1]), "6.0")
    con = sqlite3.connect(settings)
    assert dict(con.execute("SELECT key, value FROM StringSetting")) == {
        "current_workspace_id": str(ids[1]), "release-notice-displayed": "6.0", "other": "x"}
    con.close()


def test_demo_backup_workspaces_resolve(tmp_path):
    """Every planned workspace of a prepared language exists exactly once in its demo backup (skipped when the
    backup has not been generated in this checkout)."""
    zip_path = REPO / ".local" / "store-shots" / "fi" / "demo.abdb.zip"
    if not zip_path.exists():
        pytest.skip("prepare-lang.sh fi not run")
    with zipfile.ZipFile(zip_path) as z:
        (tmp_path / "w.sqlite3").write_bytes(z.read("db/workspaces.sqlite3"))
    for s in windows_plan(load_manifest(SUB / "shots.yaml"), "fi", content("fi"), content("en")):
        uuid.UUID(workspace_id(tmp_path / "w.sqlite3", s.workspace))


def test_msix_identity(tmp_path):
    msix = tmp_path / "a.msix"
    with zipfile.ZipFile(msix, "w") as z:
        z.writestr("AppxManifest.xml", '<Package><Identity Name="SykerSoftware.AndBibleBibleStudy" '
                   'Publisher="CN=X" Version="6.0.1294.0" ProcessorArchitecture="x64" /></Package>')
    ident = msix_identity(msix)
    assert (ident.name, ident.publisher, ident.version, ident.main_version) == (
        "SykerSoftware.AndBibleBibleStudy", "CN=X", "6.0.1294.0", "6.0")


def test_check_png(tmp_path):
    good = tmp_path / "good.png"
    Image.new("RGB", (1920, 1080)).save(good)
    assert check_png(good) == []
    rgba = tmp_path / "rgba.png"
    Image.new("RGBA", (1920, 1080)).save(rgba)
    small = tmp_path / "small.png"
    Image.new("RGB", (1280, 800)).save(small)
    jpeg = tmp_path / "j.png"
    Image.new("RGB", (1920, 1080)).save(jpeg, format="JPEG")
    assert "mode RGBA" in check_png(rgba)[0]
    assert "1280x800" in check_png(small)[0]
    assert "JPEG" in check_png(jpeg)[0]
    assert "missing" in check_png(tmp_path / "none.png")[0]


def test_complete_needs_every_planned_png(tmp_path):
    plan = windows_plan(load_manifest(SUB / "shots.yaml"), "en", content("en"), content("en"))
    for s in plan[:-1]:
        Image.new("RGB", (1920, 1080)).save(tmp_path / f"{s.file}.png")
    assert not complete(tmp_path, plan)
    Image.new("RGB", (1920, 1080)).save(tmp_path / f"{plan[-1].file}.png")
    assert complete(tmp_path, plan)


def test_uncovered_counts_the_magenta_desktop():
    im = Image.new("RGB", (40, 20), (250, 250, 250))
    assert uncovered(im) == 0
    im.paste((255, 0, 255), (0, 0, 3, 2))
    assert uncovered(im) == 6


def test_blank_cursor_is_a_transparent_cur():
    data = blank_cursor()
    assert data[:6] == b"\x00\x00\x02\x00\x01\x00"            # reserved, type 2 (cursor), one image
    assert len(data) == 22 + 40 + 8 + 128 + 128
    assert data[-128:] == b"\xff" * 128                         # AND mask: every pixel transparent


def test_complete_rejects_a_leftover_of_an_older_shot_list(tmp_path):
    plan = windows_plan(load_manifest(SUB / "shots.yaml"), "tr", content("tr"), content("en"))
    for s in plan:
        Image.new("RGB", (1920, 1080)).save(tmp_path / f"{s.file}.png")
    assert complete(tmp_path, plan)
    Image.new("RGB", (1920, 1080)).save(tmp_path / "05-night-split.png")
    assert not complete(tmp_path, plan)


@pytest.mark.parametrize("page, ui, same", [
    ("fi", "fi", True), ("fi-FI", "fi", True), ("en", "fi", False),
    ("zh-Hans", "zh-Hans", True), ("zh-Hant", "zh-Hans", False), ("zh", "zh-Hans", False),
    ("sr-Latn", "sr-RS", False), ("pt-BR", "pt-BR", True), ("pt", "pt-BR", False),
    ("iw", "he", True), ("in", "id", True)])
def test_same_language(page, ui, same):
    assert same_language(page, ui) is same
