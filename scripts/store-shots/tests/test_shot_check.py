import yaml

from storeshots import shot_check as sc
from storeshots.android_actions import is_index_banner
from storeshots.ui_text import _REPO, ui_text as lookup

SCREEN = (1440, 3120)


def dump(*nodes):
    body = "".join(f'<node index="{i}" text="{t}" content-desc="{d}" bounds="{b}"/>' for i, (t, d, b) in enumerate(nodes))
    return f"<?xml version='1.0'?><hierarchy>{body}</hierarchy>"


def errors(problems):
    return [str(p) for p in problems if p.severity == "error"]


def test_english_ui_string_in_a_german_dump_fails_naming_the_string():
    xml = dump(("Dismiss until next update", "", "[10,10][500,60]"), ("Suche", "", "[10,100][300,150]"))
    msgs = errors(sc.check_android_dump(xml, "de", SCREEN))
    assert len(msgs) == 1 and "'Dismiss until next update'" in msgs[0]


def test_english_ui_string_in_a_zero_area_node_is_not_on_screen():
    xml = dump(("Dismiss until next update", "", "[1207,341][1365,341]"))
    assert errors(sc.check_android_dump(xml, "de", SCREEN)) == []


def test_german_ui_text_and_english_only_dump_pass():
    xml = dump((lookup("beta_dismiss", "de"), "", "[10,10][500,60]"), ("", lookup("more_options", "de"), "[1,1][90,90]"))
    assert errors(sc.check_android_dump(xml, "de", SCREEN)) == []
    assert sc.check_android_dump(dump(("Dismiss until next update", "", "[10,10][500,60]")), "en", SCREEN) == []


def test_string_equal_in_both_languages_is_not_flagged():
    # "Menu"-like or product strings: only resources that differ and are >= 4 characters count
    xml = dump(("AndBible", "", "[1,1][100,60]"), ("Bible Study", "", "[1,70][100,130]"))
    assert errors(sc.check_android_dump(xml, "de", SCREEN)) == []


def test_ellipsis_the_resource_does_not_have_is_a_clipped_warning():
    xml = dump(("Lesezeichen für die Bibe…", "", "[10,10][500,60]"))
    problems = sc.check_android_dump(xml, "de", SCREEN)
    assert [p.severity for p in problems] == ["warning"] and "clipped" in problems[0].message
    assert sc.check_android_dump(dump(("Auswählen…", "", "[1,1][9,9]")), "de", SCREEN) == [
        p for p in sc.check_android_dump(dump(("Auswählen…", "", "[1,1][9,9]")), "de", SCREEN)]  # no crash


def test_node_leaving_the_screen_horizontally_warns():
    problems = sc.check_android_dump(dump(("Wide text node", "", "[-20,100][1500,160]")), "de", SCREEN)
    assert any("leaves the screen" in str(p) for p in problems)


def test_english_note_in_webview_text_fails_translated_passes():
    en = {"bookmarks": [{"id": "a", "note": "<p>This passage describes the character of God in <i>three</i> attributes</p>"}]}
    de = {"bookmarks": [{"id": "a", "note": "<p>Diese Stelle beschreibt den Charakter Gottes in drei Eigenschaften</p>"}]}
    assert errors(sc.check_web_text("Intro This passage describes the character of God in three attributes end", "de", en, de))
    assert errors(sc.check_web_text("Diese Stelle beschreibt den Charakter Gottes in drei Eigenschaften", "de", en, de)) == []
    assert sc.check_web_text("This passage describes the character of God in three attributes", "en", en, en) == []


def test_thai_caption_glyph_missing_in_a_stub_font_fails():
    stub = {ord(c) for c in "abc "}
    problems = sc.check_caption_glyphs("th", {"search": "ค้นหา abc"}, cmap=stub)
    assert len(problems) == 1 and "ค" in problems[0].message
    assert sc.check_caption_glyphs("en", {"search": "abc cab"}, cmap=stub) == []


def test_real_fonts_cover_the_translated_captions():
    """Every translated caption of every language renders with its Noto font (no tofu)."""
    import pytest
    sub = _REPO / "store-screenshots"
    files = sorted((sub / "captions").glob("*.yaml"))
    if len(files) < 2:
        pytest.skip("translated captions not present")
    bad = []
    for f in files:
        lang = f.stem
        caps = yaml.safe_load(f.read_text())["captions"]
        bad += [f"{lang}: {p}" for p in sc.check_caption_glyphs(lang, caps)]
    assert bad == []


def test_ios_tree_english_label_fails():
    tree = "Button, label: 'Bis zum nächsten Update verwerfen'\n Button, label: 'Dismiss until next update'"
    assert len(errors(sc.check_ios_tree(tree, "de"))) == 1
    assert sc.check_ios_tree(tree, "en") == []


def test_check_lang_writes_checks_json(tmp_path):
    import json
    from PIL import Image
    work = tmp_path / "work"
    raws = work / "de" / "android-play-phone-raw"
    raws.mkdir(parents=True)
    Image.new("RGB", SCREEN).save(raws / "search.png")
    (raws / "search.xml").write_text(dump(("Dismiss until next update", "", "[10,10][500,60]")))
    results = sc.check_lang("de", work, _REPO / "store-screenshots")
    assert any(m.startswith("error") for m in results["android-play-phone/search"])
    assert json.loads((work / "de" / "checks.json").read_text()) == results


def test_search_word_must_appear_in_the_results():
    assert sc.check_search_results("jumala on rakkaus ...", "rakkaus") == []
    assert sc.check_search_results("rakkaus only (the iOS tree's field)", "rakkaus", field_hits=1)[0].severity == "error"
    assert sc.check_search_results("field rakkaus ... jumala on rakkaus", "rakkaus", field_hits=1) == []
    assert sc.check_search_results("0 verses found", "amor")[0].severity == "error"
    assert sc.check_search_results("anything", None) == []


def test_ios_tree_ignores_webview_content_but_checks_native_labels():
    tree = ("      Button, 0x1, {{0.0, 62.0}, {48.0, 56.0}}, label: 'Dismiss until next update'\n"
            "        WebView, 0x2, {{0.0, 118.0}, {440.0, 276.7}}\n"
            "          WebView, 0x3, {{0.0, 118.0}, {440.0, 276.7}}\n"
            "            StaticText, 0x4, {{0.0, 1.0}, {4.0, 5.0}}, label: 'Dismiss until next update'\n"
            "      Button, 0x5, {{0.0, 62.0}, {48.0, 56.0}}, label: 'Dismiss until next update'\n")
    assert len(errors(sc.check_ios_tree(tree, "de"))) == 2   # the two native ones, not the WebView child


def test_search_word_matches_a_vocalized_bible():
    from storeshots.shot_check import check_search_results
    page = "محبة\nمَحَبَّةٌ وَمَحَبَّةُ"
    assert check_search_results(page, "محبة") == []
    assert check_search_results("محبة", "محبة", field_hits=1)  # only the search field itself


def test_index_banner_for_language_with_short_prefix():
    # zh-rCN "为%s建立索引": the text before the argument is one character and also starts verse text.
    assert is_index_banner("为和合本建立索引", "为", "建立索引")
    assert not is_index_banner("为了你们我愿意", "为", "建立索引")
    assert is_index_banner("Creating index for KJV", "Creating index for ", "")
    assert not is_index_banner("Search", "Creating index for ", "")


def test_index_banner_when_the_string_starts_with_the_module_name():
    # ko "%s의 색인 생성 중…": no text before the argument
    assert is_index_banner("KorRV의 색인 생성 중…", "", "의 색인 생성 중…")
    assert not is_index_banner("태초에 하나님이 천지를 창조하시니라", "", "의 색인 생성 중…")



def test_android_search_field_is_not_a_result():
    xml = ('<hierarchy><node class="android.widget.EditText" text="rakkaus" content-desc="" bounds="[0,0][9,9]"/>'
           '<node class="android.widget.TextView" text="0 jaetta" content-desc="" bounds="[0,0][9,9]"/></hierarchy>')
    text = sc.dump_texts_without_search_field(xml, "rakkaus")
    assert "rakkaus" not in text
    assert sc.check_search_results(text, "rakkaus")[0].severity == "error"  # the field alone no longer passes
    assert sc.check_search_results(text + "\njumala on rakkaus", "rakkaus") == []
