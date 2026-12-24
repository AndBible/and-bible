import zipfile

import pytest

from storeshots import modules_resolve as mr

CONTENT = {
    "bookmarks": [{"id": "jer", "module": "NASB", "ref": "Jer.9.23-Jer.9.24"},
                  {"id": "ps", "module": "NASB", "ref": "Ps.33.6"}, {"id": "jn", "module": "NASB", "ref": "John.3.16"}],
    "workspaces": [{"name": "Character", "windows": [{"document": "NASB", "category": "BIBLE", "key": "Jer.9.23"}]},
                   {"name": "Greek", "windows": [{"document": "KJV", "key": "John.2.23"}, {"document": "BSB", "key": "John.2.23"},
                                                  {"document": "StrongsRealGreek", "key": "03957"}]}],
}


def module_zip(path, *testaments):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("mods.d/x.conf", "[X]\n")
        for t in testaments:
            z.writestr(f"modules/texts/ztext/x/{t}.bzv", b"")
            z.writestr(f"modules/texts/ztext/x/{t}.bzs", b"")
    return path


def test_testaments_from_zip(tmp_path):
    assert mr.module_testaments(module_zip(tmp_path / "a.zip", "nt")) == {"nt"}
    assert mr.module_testaments(module_zip(tmp_path / "b.zip", "ot", "nt")) == {"ot", "nt"}


def test_verse_refs_exist_in_module(tmp_path):
    """An NT-only module with an OT bookmark fails naming the bookmark id, reference and module."""
    entry = {"slots": {"NASB": "zlmNT", "BSB": "zlmNT"}, "modules": [], "english_books": []}
    problems = mr.check_content_books(CONTENT, entry, {"zlmNT": {"nt"}})
    assert any("bookmark jer Jer.9.23-Jer.9.24" in p and "zlmNT" in p for p in problems)
    assert any("workspace 'Character' Jer.9.23" in p for p in problems)
    assert not any("bookmark jn" in p for p in problems)
    # a partial Bible's missing books may be declared as English scenes
    entry["english_books"] = ["Jer"]
    assert mr.check_content_books(CONTENT, entry, {"zlmNT": {"nt"}}) == [
        "bookmark ps Ps.33.6: module zlmNT has no OT text"]


def test_resolve_replaces_slots_but_keeps_english_books():
    entry = {"slots": {"NASB": "GerSch", "BSB": "GerSch"}, "modules": [], "english_books": ["Jer"]}
    out = mr.resolve_content(CONTENT, entry)
    assert out["workspaces"][0]["windows"][0]["document"] == "NASB"          # Jer scene stays English
    assert [w["document"] for w in out["workspaces"][1]["windows"]] == ["KJV", "GerSch", "StrongsRealGreek"]
    assert CONTENT["workspaces"][1]["windows"][1]["document"] == "BSB"       # the input is untouched
    assert mr.resolve_content(CONTENT, {"slots": {}, "modules": [], "english_books": []}) == CONTENT


def test_missing_language_and_legacy_list_entries():
    table = {"en": [{"initials": "NASB", "repo": "R"}], "de": {"slots": {"NASB": "G"}, "modules": [{"initials": "G", "repo": "C"}]}}
    assert mr.language_entry(table, "en") == {"slots": {}, "modules": [("NASB", "R")], "english_books": []}
    assert mr.language_entry(table, "de")["slots"] == {"NASB": "G"}
    with pytest.raises(mr.ShotError, match="'fr'"):
        mr.language_entry(table, "fr")


def test_entries_from_table_skip_fallback_rows():
    md = ("| `de` | de-DE | de-DE | 1 | GerSch (CrossWire): Schlachter | — | — |\n"
          "| `ca` | ca | — | 1 | fallback: en, NASB (Lockman (CrossWire)): New | — | note |\n")
    entries = mr.entries_from_table(md)
    assert list(entries) == ["de"] and entries["de"]["slots"] == {"NASB": "GerSch", "BSB": "GerSch"}
    assert entries["de"]["modules"][0] == {"initials": "GerSch", "repo": "CrossWire"}


def test_resolved_content_drops_the_plan_only_search_word():
    assert "search_query" not in mr.resolve_content({**CONTENT, "search_query": "amor"}, {"slots": {}, "english_books": []})


def test_english_documents_are_the_slot_modules_kept_in_english_books():
    entry = {"slots": {"NASB": "Est", "BSB": "Est"}, "modules": [], "english_books": ["Jer"]}
    assert mr.english_documents(CONTENT, entry) == {"NASB"}
    assert mr.english_documents(CONTENT, {**entry, "english_books": []}) == set()
    assert mr.english_documents(CONTENT, {**entry, "english_books": ["Ps"]}) == set()   # no Ps window
