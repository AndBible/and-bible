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
    """Plays back uiautomator dumps; each tap/swipe advances to the next screen."""

    def __init__(self, screens):
        self.screens, self.i, self.actions = screens, 0, []

    def dump(self):
        return self.screens[min(self.i, len(self.screens) - 1)]

    def tap(self, x, y):
        self.actions.append(("tap", x, y))
        self.i += 1

    def shell(self, cmd, check=True):
        if cmd.startswith("input swipe"):
            self.actions.append(("swipe",) + tuple(int(v) for v in cmd.split()[2:6]))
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
