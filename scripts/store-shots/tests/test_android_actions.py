from pathlib import Path

import pytest

from storeshots.android_actions import find_node, NodeNotFound

FIXTURES = Path(__file__).parent / "fixtures"


def dumps():
    return sorted(FIXTURES.glob("uiautomator-*.xml"))


SYNTH = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
 <node index="0" text="" resource-id="" class="android.widget.FrameLayout" content-desc="" bounds="[0,0][1440,3120]">
  <node index="0" text="Assign labels" resource-id="" class="android.widget.TextView" content-desc="" bounds="[100,200][500,260]"/>
  <node index="1" text="" resource-id="net.bible:id/workspaces" class="android.view.View" content-desc="Workspaces" bounds="[1200,100][1300,200]"/>
  <node index="2" text="Psalm 33 sermon" resource-id="" class="android.widget.TextView" content-desc="" bounds="[40,900][800,1000]"/>
  <node index="3" text="Psalm 33 sermon (current)" resource-id="" class="android.widget.TextView" content-desc="" bounds="[40,1000][800,1100]"/>
 </node>
</hierarchy>"""


def test_find_by_text_desc_and_res_id():
    assert find_node(SYNTH, text="Assign labels") == (300, 230)
    assert find_node(SYNTH, desc="Workspaces") == (1250, 150)
    assert find_node(SYNTH, res_id="net.bible:id/workspaces") == (1250, 150)


def test_text_match_is_exact_unless_regex():
    assert find_node(SYNTH, text="Psalm 33 sermon") == (420, 950)
    assert find_node(SYNTH, text_re=r"Psalm 33 sermon \(current\)") == (420, 1050)


def test_text_match_ignores_surrounding_whitespace():
    # The Slovak beta_notice_dismiss_until_update resource ends in a space.
    assert find_node(SYNTH, text="Assign labels ") == (300, 230)
    assert find_node(SYNTH.replace('text="Assign labels"', 'text="Assign labels "'), text="Assign labels") == (300, 230)


def test_missing_node_names_the_key():
    with pytest.raises(NodeNotFound, match="Nope"):
        find_node(SYNTH, text="Nope")


@pytest.mark.parametrize("dump", dumps(), ids=lambda p: p.name)
def test_real_dump_parses(dump):
    # Real dumps captured from the app (see fixtures/README): every one has a node with bounds.
    xml = dump.read_text()
    assert "bounds=" in xml
    find_node(xml, text_re=r".+")


def test_input_text_arg_quotes_for_the_device_shell():
    from storeshots.android_driver import input_text_arg
    assert input_text_arg("love") == "love"
    assert input_text_arg("God is love") == "God%sis%slove"
    assert input_text_arg("it's; rm -rf x") == "'it'\"'\"'s;%srm%s-rf%sx'"


def _screen(*nodes):
    body = "\n".join(f'  <node index="{i}" text="{t}" resource-id="" class="android.widget.TextView" '
                     f'content-desc="{d}" bounds="{b}"/>' for i, (t, d, b) in enumerate(nodes))
    return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<hierarchy rotation=\"1\">\n"
            ' <node index="0" text="" resource-id="" class="android.widget.FrameLayout" content-desc="" '
            f'bounds="[0,0][1920,1200]">\n{body}\n </node>\n</hierarchy>')


class FakeDevice:
    """Plays back uiautomator dumps; each tap/swipe advances to the next screen. With `sheet` (x1, y1, x2, y2) only
    swipes that start inside the sheet advance (a swipe outside it scrolls the page behind, i.e. nothing)."""

    def __init__(self, screens, sheet=None):
        self.screens, self.i, self.actions, self.sheet = screens, 0, [], sheet

    def dump(self):
        return self.screens[min(self.i, len(self.screens) - 1)]

    def tap(self, x, y):
        self.actions.append(("tap", x, y))
        self.i += 1

    def shell(self, cmd, check=True):
        if cmd.startswith("input swipe"):
            args = tuple(int(v) for v in cmd.split()[2:6])
            self.actions.append(("swipe",) + args)
            sx1, sy1, sx2, sy2 = self.sheet or (0, 0, 10 ** 6, 10 ** 6)
            if sx1 <= args[0] <= sx2 and sy1 <= args[1] <= sy2:
                self.i += 1
        return ""

    def wait_for(self, timeout=30, **keys):
        return find_node(self.dump(), **keys)

    def tap_node(self, timeout=30, **keys):
        self.tap(*self.wait_for(timeout, **keys))


TOOLBAR = ("", "More options", "[1840,60][1900,140]")
MENU = ("Workspaces…", "", "[1400,300][1900,380]")


def test_switch_workspace_scrolls_a_short_sheet(monkeypatch):
    """A landscape 7-inch tablet shows only four rows of the Workspaces sheet: the driver scrolls it."""
    from storeshots import android_driver
    monkeypatch.setattr(android_driver.time, "sleep", lambda s: None)
    sheet_top = _screen(("Workspaces", "", "[350,590][530,640]"), ("Psalm 33 sermon", "", "[416,780][680,840]"),
                        ("Greek word study", "", "[416,970][680,1030]"))
    sheet_scrolled = _screen(("Hebrew and Arabic", "", "[416,700][700,760]"), ("Gospel of John", "", "[416,800][700,860]"))
    dev = FakeDevice([_screen(TOOLBAR), _screen(MENU), sheet_top, sheet_scrolled, _screen(TOOLBAR)])
    android_driver.switch_workspace(dev, "Gospel of John")
    kinds = [a[0] for a in dev.actions]
    assert kinds == ["tap", "tap", "swipe", "tap"]
    _, x1, y1, x2, y2 = dev.actions[2]
    assert x1 == x2 and y1 > y2 and 600 < y1 <= 1200  # an upward drag inside the sheet's lower half
    assert dev.actions[3] == ("tap", 558, 830)


def test_menu_dismisses_a_late_beta_notice(monkeypatch):
    """The beta notice can open after the launch looked calm: the driver dismisses it before the menu."""
    from storeshots import android_driver
    monkeypatch.setattr(android_driver.time, "sleep", lambda s: None)
    beta = _screen(("Dismiss until next update", "", "[1120,980][1450,1040]"))
    dev = FakeDevice([beta, _screen(TOOLBAR), _screen(MENU), _screen(("Gospel of John", "", "[416,800][700,860]"))])
    android_driver.switch_workspace(dev, "Gospel of John")
    assert dev.actions[0] == ("tap", 1285, 1010)
    assert dev.actions[1] == ("tap", 1870, 100)


class NoteDevice(FakeDevice):
    """Popup card -> a tap at the first fractions opens the label dialog, Back returns to the card."""

    def __init__(self, card, dialog, note, wrong_taps):
        super().__init__([card])
        self.card, self.dialog, self.note, self.wrong, self.taps, self.state = card, dialog, note, wrong_taps, 0, "card"

    def dump(self):
        return {"card": self.card, "dialog": self.dialog, "note": self.note}[self.state]

    def tap(self, x, y):
        self.actions.append(("tap", x, y))
        self.state = "dialog" if self.taps < self.wrong else "note"
        self.taps += 1

    def shell(self, cmd, check=True):
        if "keyevent 4" in cmd:
            self.actions.append(("back",))
            self.state = "card"
        return ""


def _note_content(tmp_path):
    from storeshots.android_driver import Content
    p = tmp_path / "content.yaml"
    p.write_text("labels: [{id: l, name: L}]\nbookmarks:\n- {id: b, ref: Jer.9.23, labels: [l],"
                 " note: '<p>Start of the note <b>and</b> its very end.</p>'}\n")
    return Content(p)


def test_open_note_retries_after_label_dialog_and_checks_the_body(tmp_path, monkeypatch):
    from storeshots import android_driver
    monkeypatch.setattr(android_driver.time, "sleep", lambda s: None)
    monkeypatch.setattr(android_driver, "verse_menu", lambda *a: None)
    card = _screen(("Start of the note and its very end.", "", "[100,1000][900,1040]"))
    dialog = _screen(("Bookmark labels", "", "[100,300][500,360]"), ("Start of the note and its very end.", "", "[100,1000][900,1040]"))
    note = _screen(("Start of the note and", "", "[100,300][500,360]"), ("its very end.", "", "[560,300][900,360]"))
    dev = NoteDevice(card, dialog, note, wrong_taps=2)
    android_driver.open_note(dev, _note_content(tmp_path), "b")
    assert [a[0] for a in dev.actions] == ["tap", "back", "tap", "back", "tap"]


def test_open_note_fails_when_the_note_body_never_shows(tmp_path, monkeypatch):
    from storeshots import android_driver
    monkeypatch.setattr(android_driver.time, "sleep", lambda s: None)
    monkeypatch.setattr(android_driver, "verse_menu", lambda *a: None)
    card = _screen(("Start of the note and its very end.", "", "[100,1000][900,1040]"))
    dialog = _screen(("Bookmark labels", "", "[100,300][500,360]"), ("Start of the note and its very end.", "", "[100,1000][900,1040]"))
    dev = NoteDevice(card, dialog, dialog, wrong_taps=99)
    with pytest.raises(NodeNotFound, match="note view of 'b' did not open"):
        android_driver.open_note(dev, _note_content(tmp_path), "b")


def test_switch_workspace_swipes_inside_an_off_centre_sheet(monkeypatch):
    """A tablet's Workspaces sheet sits off-centre: a swipe at the screen centre would scroll the page behind it."""
    from storeshots import android_driver
    monkeypatch.setattr(android_driver.time, "sleep", lambda s: None)
    sheet_top = _screen(("Workspaces", "", "[100,500][400,550]"), ("Psalm 33 sermon", "", "[116,600][380,660]"),
                        ("Greek word study", "", "[116,800][380,860]"))
    sheet_scrolled = _screen(("Gospel of John", "", "[116,700][380,760]"))
    dev = FakeDevice([_screen(TOOLBAR), _screen(MENU), sheet_top, sheet_scrolled, _screen(TOOLBAR)],
                     sheet=(60, 480, 460, 1000))
    android_driver.switch_workspace(dev, "Gospel of John")
    swipe = [a for a in dev.actions if a[0] == "swipe"][0]
    assert 60 <= swipe[1] <= 460 and 480 <= swipe[2] <= 1000 and swipe[2] > swipe[4]
    assert dev.actions[-1] == ("tap", 248, 730)


def test_parse_cdp_eval_ignores_the_console_backlog():
    from storeshots.android_driver import parse_cdp_eval
    out = '[log] index.html loaded\n[log] BibleView mounted\n=> "Psalm 89\\nGott ist Liebe"\n'
    assert parse_cdp_eval(out) == "Psalm 89\nGott ist Liebe"
    assert parse_cdp_eval("[log] nothing\n") == ""


def test_verse_offset_from_the_toolbar_reference():
    from storeshots.android_driver import verse_offset
    xml = _screen(("Jeremia 9:22", "", "[100,100][400,150]"), ("22", "", "[10,300][40,330]"))
    assert verse_offset(xml, 9, 23) == -1          # Schlachter numbers KJV Jer 9:23 as 9:22
    assert verse_offset(_screen(("Jeremiah 9:23", "", "[1,1][2,2]")), 9, 23) == 0
    assert verse_offset(_screen(("Jeremia 10:1", "", "[1,1][2,2]")), 9, 23) == 0   # other chapter: unknown, no shift
    assert verse_offset(xml, None, None) == 0


def test_plan_carries_the_workspace_key_for_verse_numbering():
    from storeshots.capture import plan_for
    from storeshots.manifest import Shot
    content = {"workspaces": [{"name": "Charakter", "windows": [{"document": "NASB", "key": "Jer.9.23"}]}]}
    shots = [Shot("a", "Charakter", "verse_menu", "x", False, ["play-phone"], "a")]
    entry = plan_for(shots, "de", "play-phone", None, None)["shots"][0]
    assert "key_chapter" not in entry
    from storeshots.capture import workspace_key
    assert workspace_key("Charakter", content) == (9, 23) and workspace_key("Other", content) is None


def test_verse_number_inside_the_verse_text_node():
    from storeshots.android_driver import verse_number_node
    xml = ('<hierarchy><node text="" content-desc="Lisää vaihtoehtoja" bounds="[900,170][1000,260]"/>'
           '<node text="22 Näin sanoo Herra" bounds="[66,358][1375,638]"/>'
           '<node text="23vaan joka kerskaa" bounds="[66,628][1375,995]"/></hierarchy>')
    from storeshots import android_driver
    saved = dict(android_driver.UI_TEXT)
    android_driver.UI_TEXT["more_options"] = "Lisää vaihtoehtoja"
    try:
        assert verse_number_node(xml, 23) == (126, 960)
        with pytest.raises(NodeNotFound):
            verse_number_node(xml, 5)
    finally:
        android_driver.UI_TEXT.clear()
        android_driver.UI_TEXT.update(saved)


def test_lone_verse_number_node_whose_text_is_not_a_sibling():
    from storeshots import android_driver
    from storeshots.android_driver import verse_number_node
    xml = ('<hierarchy><node text="" content-desc="Lisää vaihtoehtoja" bounds="[900,170][1000,260]"/>'
           '<node text="24" bounds="[476,544][518,596]"/><node text="23" bounds="[0,0][0,0]"/>'
           '<node text="24" bounds="[0,0][0,0]"/></hierarchy>')
    saved = dict(android_driver.UI_TEXT)
    android_driver.UI_TEXT["more_options"] = "Lisää vaihtoehtoja"
    try:
        assert verse_number_node(xml, 24) == (527, 570)
        with pytest.raises(NodeNotFound):
            verse_number_node(xml, 23)  # only a zero-area node
    finally:
        android_driver.UI_TEXT.clear()
        android_driver.UI_TEXT.update(saved)


def test_verse_node_of_an_rtl_bible_is_tapped_at_its_right_edge():
    from storeshots import android_driver
    from storeshots.android_driver import verse_number_node
    saved = dict(android_driver.UI_TEXT)
    android_driver.UI_TEXT["more_options"] = "x"
    try:
        xml = ('<hierarchy><node text="" content-desc="x" bounds="[1,1][2,260]"/>'
               '<node text="٢٣وَأَضْرِبُ مُبْغِضِيهِ" bounds="[66,628][1375,995]"/></hierarchy>')
        assert verse_number_node(xml, 23) == (1315, 960)
    finally:
        android_driver.UI_TEXT.clear()
        android_driver.UI_TEXT.update(saved)
