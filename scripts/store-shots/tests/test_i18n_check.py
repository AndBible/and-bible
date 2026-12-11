import copy

import pytest
import yaml

from storeshots.i18n_check import check_captions, check_content

EN_CONTENT = {
    "labels": [{"id": "love", "name": "Love", "color": "#E91E63", "favourite": True},
               {"id": "justice", "name": "Justice", "color": "#3F51B5"}],
    "bookmarks": [
        {"id": "b1", "module": "NASB", "ref": "Jer.9.23", "labels": ["love"], "primaryLabel": "love",
         "note": "<p>See <b>this</b>:</p><ul><li>one</li></ul>"},
        {"id": "b2", "module": "NASB", "ref": "Jer.9.24", "labels": ["justice"]}],
    "studypads": [{"label": "love", "entries": [{"text": "<p>Hello <i>there</i></p>"}, {"bookmark": "b1"}]}],
    "workspaces": [{"name": "Character", "windows": [{"document": "NASB", "category": "BIBLE", "key": "Jer.9.23"}]}],
}
EN_CAPTIONS = {"captions": {"a": "Search all your Bibles", "b": "Study with StudyPads"}}


def de_content():
    c = copy.deepcopy(EN_CONTENT)
    c["labels"][0]["name"] = "Liebe"
    c["labels"][1]["name"] = "Gerechtigkeit"
    c["bookmarks"][0]["note"] = "<p>Siehe <b>dies</b>:</p><ul><li>eins</li></ul>"
    c["studypads"][0]["entries"][0]["text"] = "<p>Hallo <i>du</i></p>"
    c["workspaces"][0]["name"] = "Charakter"
    c["search_query"] = "Liebe"
    return c


@pytest.fixture
def sub(tmp_path):
    (tmp_path / "captions").mkdir()
    (tmp_path / "demo-content/en").mkdir(parents=True)
    (tmp_path / "demo-content/de").mkdir()
    (tmp_path / "captions/en.yaml").write_text(yaml.safe_dump(EN_CAPTIONS))
    (tmp_path / "captions/de.yaml").write_text(yaml.safe_dump({"captions": {
        "a": "Durchsuche alle Bibeln", "b": "Studiere mit StudyPads"}}))
    (tmp_path / "demo-content/en/content.yaml").write_text(yaml.safe_dump(EN_CONTENT))
    (tmp_path / "demo-content/de/content.yaml").write_text(yaml.safe_dump(de_content()))
    return tmp_path


def put(sub, lang, kind, data):
    path = sub / ("captions" if kind == "captions" else f"demo-content/{lang}") / (
        f"{lang}.yaml" if kind == "captions" else "content.yaml")
    path.write_text(yaml.safe_dump(data))


def errors(problems):
    return [str(p) for p in problems if p.severity == "error"]


def test_clean_translation_has_no_errors(sub):
    assert errors(check_captions("de", sub)) == []
    assert errors(check_content("de", sub)) == []


def test_caption_keys_match_english(sub):
    put(sub, "de", "captions", {"captions": {"a": "Durchsuche alle Bibeln", "zzz": "Extra"}})
    msgs = errors(check_captions("de", sub))
    assert any("missing key 'b'" in m for m in msgs) and any("extra key 'zzz'" in m for m in msgs)


def test_caption_identical_to_english_is_flagged_except_product_names(sub):
    put(sub, "de", "captions", {"captions": {"a": "Search all your Bibles", "b": "StudyPads"}})
    msgs = errors(check_captions("de", sub))
    assert len(msgs) == 1 and "'a'" in msgs[0] or "a: identical" in msgs[0]


def test_caption_fits_frame_per_script(sub):
    too_long = "Durchsuchen Sie sämtliche Ihrer gespeicherten Bibelübersetzungen gleichzeitig und gründlich " * 3
    put(sub, "de", "captions", {"captions": {"a": too_long, "b": "Studiere mit StudyPads"}})
    msgs = errors(check_captions("de", sub))
    assert any("a: does not fit on play-phone" in m and "min font" in m for m in msgs)


def test_content_structure_matches_english(sub):
    c = de_content()
    c["bookmarks"][0]["ref"] = "Jer.9.25"          # changed verse reference
    del c["bookmarks"][1]                          # dropped bookmark
    c["labels"][0]["color"] = "#000000"
    put(sub, "de", "content", c)
    msgs = errors(check_content("de", sub))
    assert any("bookmark ids" in m for m in msgs)
    assert any("ref differs" in m for m in msgs)
    assert any("color differs" in m for m in msgs)


def test_workspace_windows_must_match_but_name_may_change(sub):
    c = de_content()
    c["workspaces"][0]["windows"][0]["key"] = "Jer.9.99"
    put(sub, "de", "content", c)
    msgs = errors(check_content("de", sub))
    assert len(msgs) == 1 and "windows differs" in msgs[0]


def test_note_html_tags_preserved(sub):
    c = de_content()
    c["bookmarks"][0]["note"] = "<p>Siehe dies:</p><ol><li>eins</li></ol>"
    put(sub, "de", "content", c)
    assert any("HTML tags differ" in m for m in errors(check_content("de", sub)))


def test_untranslated_note_and_studypad_text_flagged(sub):
    c = de_content()
    c["bookmarks"][0]["note"] = EN_CONTENT["bookmarks"][0]["note"]
    c["studypads"][0]["entries"][0]["text"] = EN_CONTENT["studypads"][0]["entries"][0]["text"]
    put(sub, "de", "content", c)
    msgs = errors(check_content("de", sub))
    assert sum("identical to English" in m for m in msgs) == 2


def test_label_equal_to_english_is_only_a_warning(sub):
    c = de_content()
    c["labels"][1]["name"] = "Justice"
    put(sub, "de", "content", c)
    problems = check_content("de", sub)
    assert errors(problems) == [] and any(p.severity == "warning" for p in problems)


def test_search_query_required_for_translations(sub):
    c = de_content()
    del c["search_query"]
    put(sub, "de", "content", c)
    assert any("search_query" in m for m in errors(check_content("de", sub)))


def test_caption_must_use_the_apps_own_feature_term(sub, tmp_path):
    """Maintainer rule: fi StudyPads = 'Opintoalustat' in the app, so the caption says so (inflection allowed)."""
    res = tmp_path / "repo/app/src/main/res"
    (res / "values").mkdir(parents=True)
    (res / "values-de").mkdir()
    (res / "values/strings.xml").write_text('<resources><string name="studypads">Study Pads</string></resources>')
    (res / "values-de/strings.xml").write_text('<resources><string name="studypads">Studienmappen</string></resources>')
    repo = tmp_path / "repo"
    put(sub, "de", "captions", {"captions": {"a": "Durchsuche alle Bibeln", "b": "Studiere mit StudyPads"}})
    # key 'b' is not a feature key: no rule; the studypad key is
    en = dict(EN_CAPTIONS["captions"], studypad="Study with StudyPads")
    (sub / "captions/en.yaml").write_text(yaml.safe_dump({"captions": en}))
    put(sub, "de", "captions", {"captions": {"a": "Durchsuche alle Bibeln", "b": "Studiere", "studypad": "Studiere mit StudyPads"}})
    msgs = errors(check_captions("de", sub, repo))
    assert any("studypad" in m and "'Studienmappen'" in m for m in msgs)
    put(sub, "de", "captions", {"captions": {"a": "Durchsuche alle Bibeln", "b": "Studiere", "studypad": "Studiere mit Studienmappen"}})
    assert not any("studypad" in m for m in errors(check_captions("de", sub, repo)))
    put(sub, "de", "captions", {"captions": {"a": "Durchsuche alle Bibeln", "b": "Studiere", "studypad": "Studienmappe öffnen"}})
    assert not any("studypad" in m for m in errors(check_captions("de", sub, repo)))  # inflected stem still counts


def test_term_stem():
    from storeshots.i18n_check import term_stem
    assert term_stem("Opintoalustat") == "opintoa"[:7] or term_stem("Opintoalustat").startswith("opinto")
    assert term_stem("Mga Study Pad") == "stu"
