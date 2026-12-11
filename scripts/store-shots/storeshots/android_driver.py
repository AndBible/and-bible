"""Android capture driver: walks one target's shot plan on the container emulator (adb on port 5038 via
scripts/with-container-adb.sh) and writes `<shot id>.png` raws.

Per shot: reseed the demo databases (android-seed.sh, so every shot starts from the same state), launch the app,
dismiss the debug build's beta notice, switch to the shot's workspace through the toolbar's "More options" menu,
perform the shot's action, let the WebView settle, and take a screencap. Actions:

- `verse_menu <bookmark id>`: tap the verse number of the bookmark's first verse -> the verse's bookmark popup.
- `note <bookmark id>`: verse_menu, then tap the bookmark card's note text -> the formatted note view.
- `label_dialog <bookmark id>`: verse_menu, then the card's primary label chip -> "Bookmark labels", then
  "Select or edit labels…" -> the label assignment screen.
- `book_chooser`: tap the toolbar's reference title -> the book chooser sheet.
- `workspaces`: open the Workspaces sheet.
- `search <query>`: drawer "Find", type the query (creates the index on first use).

Bookmark ids, verse references and note texts come from demo-content/<lang>/content.yaml, so the recipes do not
depend on the Bible text's language. The UI texts used as anchors are in UI_TEXT (English, with their resource keys);
phase 2 resolves them per language from the app's string resources.
"""
from __future__ import annotations

import html
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import yaml

from .android_actions import NodeNotFound, find_node, is_index_banner

PKG = "net.bible.android.activity.debug"

# English defaults of the anchors; run_plan replaces them with the plan's `ui_text` (keys and sources: ui_text.ANCHORS).
UI_TEXT = {
    "more_options": "More options",            # reading_toolbar_options (content-desc)
    "workspaces_entry": "Workspaces",          # menu entry "Workspaces…" (prefix; see workspaces_entry_re)
    "beta_dismiss": "Dismiss until next update",  # beta_notice_dismiss_until_update
    "release_dismiss": "Don't show again",     # release_notice_dont_show_again (video-look builds)
    "close": "Close",                          # content-desc of sheet close buttons
    "edit_labels": "Select or edit labels…",   # bibleview-js assignLabelsMenuEntry1
    "menu": "Menu",                            # drawer button (content-desc)
    "find": "Find",                            # drawer entry / search field
    "create_index": "Create",                  # index creation dialog
    "bookmark_popup": "Bookmark",              # first action of the verse popup
    "workspace_current": "%s (current)",       # the active workspace's row in the Workspaces sheet
}


def workspaces_entry_re() -> str:
    return re.escape(UI_TEXT["workspaces_entry"]) + ".*"


class Device:
    def __init__(self, repo: Path, pkg: str = PKG):
        self.repo = repo
        self.pkg = pkg

    def adb(self, *args: str, check: bool = True) -> str:
        cmd = [str(self.repo / "scripts/with-container-adb.sh"), "adb", *args]
        return subprocess.run(cmd, check=check, capture_output=True, text=True, stdin=subprocess.DEVNULL).stdout

    def shell(self, cmd: str, check: bool = True) -> str:
        return self.adb("shell", cmd, check=check)

    def dump(self) -> str:
        for _ in range(3):
            out = self.shell("uiautomator dump /sdcard/ss-dump.xml >/dev/null && cat /sdcard/ss-dump.xml", check=False)
            if "<hierarchy" in out:
                return out[out.index("<?xml") if "<?xml" in out else out.index("<hierarchy"):]
            time.sleep(1)
        raise RuntimeError("uiautomator dump failed")

    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {x} {y}")

    def wait_for(self, timeout: float = 30, **keys) -> tuple[int, int]:
        end = time.monotonic() + timeout
        last: Exception | None = None
        while time.monotonic() < end:
            try:
                return find_node(self.dump(), **keys)
            except NodeNotFound as e:
                last = e
            time.sleep(1)
        raise NodeNotFound(f"timeout after {timeout}s: {last}")

    def tap_node(self, timeout: float = 30, **keys) -> None:
        self.tap(*self.wait_for(timeout, **keys))

    def screencap(self, out: Path) -> None:
        out.parent.mkdir(parents=True, exist_ok=True)
        data = subprocess.run([str(self.repo / "scripts/with-container-adb.sh"), "adb", "exec-out", "screencap", "-p"],
                              check=True, capture_output=True, stdin=subprocess.DEVNULL).stdout
        out.write_bytes(data)


def prepare_device(dev: Device, locale_tag: str, landscape: bool) -> None:
    """Locale, fixed status bar (demo mode), orientation."""
    dev.shell(f"cmd locale set-app-locales {dev.pkg} --locales {locale_tag}", check=False)
    dev.shell("settings put global sysui_demo_allowed 1")
    for extra in ("-e command enter",
                  "-e command clock -e hhmm 0941",
                  "-e command battery -e level 100 -e plugged false",
                  "-e command network -e wifi show -e level 4 -e fully true",
                  "-e command network -e mobile show -e datatype none -e level 4 -e fully true",
                  "-e command notifications -e visible false"):
        dev.shell(f"am broadcast -a com.android.systemui.demo {extra}")
    lock_rotation(dev, landscape)


def lock_rotation(dev: Device, landscape: bool) -> None:
    """Rotate the emulated device itself (`adb emu rotate`, auto-rotate on) until the display is landscape or
    portrait. A window-manager rotation lock does not hold: every `uiautomator dump` unfreezes it again."""
    dev.shell("settings put system accelerometer_rotation 1")
    want = "landscape" if landscape else "portrait"
    for _ in range(5):
        # Current size, not the rotation number: a pixel_tablet's natural orientation is already landscape.
        out = dev.shell("dumpsys window displays 2>/dev/null | grep -m1 -o 'cur=[0-9]*x[0-9]*'", check=False)
        m = re.search(r"cur=(\d+)x(\d+)", out)
        if m and (int(m.group(1)) > int(m.group(2))) == landscape:
            return
        dev.adb("emu", "rotate", check=False)
        time.sleep(3)
    raise RuntimeError(f"display did not rotate to {want}")


def input_text_arg(text: str) -> str:
    """`input text` argument: spaces are `%s` to adb's input tool, the rest is quoted for the device shell."""
    return shlex.quote(text.replace(" ", "%s"))


def exit_demo_mode(dev: Device) -> None:
    dev.shell("am broadcast -a com.android.systemui.demo -e command exit", check=False)


def set_night(dev: Device, night: bool) -> None:
    dev.shell(f"cmd uimode night {'yes' if night else 'no'}")


def plain(note_html: str) -> str:
    from .capture import _plain
    return _plain(note_html)


class Content:
    def __init__(self, path: Path):
        self.data = yaml.safe_load(Path(path).read_text())
        self.bookmarks = {b["id"]: b for b in self.data.get("bookmarks", [])}
        self.labels = {l["id"]: l for l in self.data.get("labels", [])}

    def bookmark(self, bid: str) -> dict:
        if bid not in self.bookmarks:
            raise KeyError(f"no bookmark {bid!r} in content.yaml")
        return self.bookmarks[bid]

    def first_verse(self, bid: str) -> int:
        return int(self.bookmark(bid)["ref"].split("-")[0].split(".")[-1])

    def note_prefix(self, bid: str, n: int = 24) -> str:
        from .capture import note_prefix
        return note_prefix(plain(self.bookmark(bid).get("note", "")), n)

    def primary_label_name(self, bid: str) -> str:
        b = self.bookmark(bid)
        lid = b.get("primaryLabel") or b["labels"][0]
        return self.labels[lid]["name"]


def verse_number_node(xml: str, verse: int) -> tuple[int, int]:
    """The verse number of `verse` in the reading WebView: a node below the toolbar whose text is exactly the
    number, directly followed by a text node (the verse text); footnote markers are letters, not numbers."""
    import xml.etree.ElementTree as ET
    nodes = list(ET.fromstring(xml.encode()).iter("node"))
    from .android_actions import _centre
    toolbar = 0
    for n in nodes:
        if n.attrib.get("content-desc") == UI_TEXT["more_options"]:
            toolbar = int(re.findall(r"-?\d+", n.attrib["bounds"])[3])
    for i, n in enumerate(nodes[:-1]):
        if n.attrib.get("text") == str(verse):
            nxt = nodes[i + 1].attrib.get("text", "")
            x, y = _centre(n.attrib["bounds"])
            nl, nt, nr, nb = map(int, re.findall(r"-?\d+", nodes[i + 1].attrib.get("bounds", "[0,0][0,0]")))
            if len(nxt.strip()) >= 2 and y > toolbar and nr > nl and nb > nt:
                return x + 30, y
    # Some Bibles' verses come as one node whose text starts with the number ("23vaan joka ..."). The verse may start
    # mid-line, so tap the node's last line, which holds only this verse's text.
    for n in nodes:
        m = re.match(r"(\d+)\s*\D", n.attrib.get("text", ""))
        if m and int(m.group(1)) == verse:
            left, top, _right, bottom = map(int, re.findall(r"-?\d+", n.attrib["bounds"]))
            if top > toolbar and bottom > top:
                import unicodedata
                rtl = any(unicodedata.bidirectional(c) in ("R", "AL") for c in n.attrib["text"])
                return (_right - 60 if rtl else left + 60), bottom - 35
    # Last resort (zh, tr dumps list the verse text outside the number's sibling run): a visible node whose text is
    # exactly the number, small enough to be a verse number and not a heading.
    for n in nodes:
        if n.attrib.get("text") == str(verse):
            left, top, right, bottom = map(int, re.findall(r"-?\d+", n.attrib["bounds"]))
            if right > left and bottom > top and top > toolbar and right - left <= 120:
                return (left + right) // 2, (top + bottom) // 2  # no +30: a marker (tr's poetry 'p') may follow the number
    raise NodeNotFound(f"verse number {verse}")


def node_bounds(xml: str, text_re: str) -> tuple[int, int, int, int]:
    import xml.etree.ElementTree as ET
    pattern = re.compile(text_re, re.S)
    for n in ET.fromstring(xml.encode()).iter("node"):
        if pattern.fullmatch(n.attrib.get("text", "")):
            return tuple(map(int, re.findall(r"-?\d+", n.attrib["bounds"])))  # type: ignore[return-value]
    raise NodeNotFound(f"no node matching {text_re!r}")


def dismiss_notices(dev: Device, xml: str) -> bool:
    """Taps away the beta notice (debug builds) or the release notice (`-PvideoLook=true` builds) when one
    shows in `xml`; True when it tapped."""
    try:
        dev.tap(*find_node(xml, text=UI_TEXT["beta_dismiss"]))
        return True
    except NodeNotFound:
        pass
    try:
        # The release notice: its "Don't show again" is a checkbox; its text button "Close" closes it.
        find_node(xml, text=UI_TEXT["release_dismiss"])
        dev.tap(*find_node(xml, text=UI_TEXT["close"]))
        return True
    except NodeNotFound:
        pass
    try:
        # A slow start on the busy emulator can raise the system's "isn't responding" dialog (device locale English).
        find_node(xml, text_re=r".*isn't responding")
        dev.tap(*find_node(xml, text="Wait"))
        return True
    except NodeNotFound:
        return False


def open_app(dev: Device) -> None:
    """Launch and wait until the reading toolbar shows with no dialog over it in two dumps 3 s apart (the beta
    notice of debug builds, or the release notice of a `-PvideoLook=true` build, appears a moment after the
    toolbar)."""
    dev.shell(f"monkey -p {dev.pkg} -c android.intent.category.LAUNCHER 1", check=False)
    end = time.monotonic() + 90
    calm = 0
    while time.monotonic() < end:
        xml = dev.dump()
        if dismiss_notices(dev, xml):
            calm = 0
            time.sleep(1.5)
            continue
        try:
            find_node(xml, desc=UI_TEXT["more_options"])
            calm += 1
            if calm >= 2:
                return
        except NodeNotFound:
            calm = 0
        time.sleep(3)
    raise NodeNotFound("reading toolbar did not appear")


def open_options_menu(dev: Device, timeout: float = 30) -> None:
    """Taps the toolbar's More options; a notice that opened late (after open_app saw a calm screen) is
    dismissed first."""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        xml = dev.dump()
        if dismiss_notices(dev, xml):
            time.sleep(1.5)
            continue
        try:
            dev.tap(*find_node(xml, desc=UI_TEXT["more_options"]))
            return
        except NodeNotFound:
            time.sleep(1)
    raise NodeNotFound(f"timeout after {timeout}s: no node with {{'desc': {UI_TEXT['more_options']!r}}}")


def _screen_size(xml: str) -> tuple[int, int]:
    import xml.etree.ElementTree as ET
    first = next(ET.fromstring(xml.encode()).iter("node"))
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", first.attrib["bounds"]))
    return x2 - x1, y2 - y1


def sheet_swipe(xml: str) -> tuple[int, int, int]:
    """(x, y from, y to) of an upward drag inside the Workspaces sheet: the sheet's own column (the title's centre; a
    tablet's sheet is not centred on the screen) from the lowest row to just under the title."""
    nodes = [n for n in ET.fromstring(xml.encode()).iter("node") if n.attrib.get("text")]
    title = next((n for n in nodes if n.attrib["text"] == UI_TEXT["workspaces_entry"]), None)
    if title is None:
        w, h = _screen_size(xml)
        return w // 2, round(h * 0.88), round(h * 0.6)
    tx1, ty1, tx2, ty2 = map(int, re.findall(r"-?\d+", title.attrib["bounds"]))
    bottoms = [int(re.findall(r"-?\d+", n.attrib["bounds"])[3]) for n in nodes if n is not title
               and int(re.findall(r"-?\d+", n.attrib["bounds"])[1]) >= ty2]
    y_from = (max(bottoms) if bottoms else ty2 + 400) - 10
    return (tx1 + tx2) // 2, y_from, ty2 + (y_from - ty2) // 3


def switch_workspace(dev: Device, name: str) -> None:
    """Opens the Workspaces sheet and taps `name`. A short sheet (a landscape 7" tablet shows four rows) is
    scrolled up by dragging inside its lower half until the row shows."""
    open_options_menu(dev)
    dev.tap_node(text_re=workspaces_entry_re())
    time.sleep(2)  # the sheet's rows load a moment after it opens
    end = time.monotonic() + 45
    swipes = 0
    while time.monotonic() < end:
        xml = dev.dump()
        try:
            dev.tap(*find_node(xml, text=name))
            time.sleep(1)
            return
        except NodeNotFound:
            pass
        try:
            find_node(xml, text=UI_TEXT["workspace_current"].replace("%1$s", name).replace("%s", name))
        except NodeNotFound:
            pass
        else:
            try:
                dev.tap(*find_node(xml, desc=UI_TEXT["close"]))
            except NodeNotFound:
                dev.shell("input keyevent KEYCODE_BACK")  # the close icon's description differs from the resource
            time.sleep(1)
            return
        if not any(n.attrib.get("text") == UI_TEXT["workspaces_entry"] for n in ET.fromstring(xml.encode()).iter("node")):
            # No sheet on screen (it did not open, or a swipe dismissed it): open it again instead of swiping.
            try:
                open_options_menu(dev, timeout=10)
                dev.tap_node(text_re=workspaces_entry_re())
            except NodeNotFound:
                pass
            time.sleep(2)
            continue
        if swipes < 6:
            x, y_from, y_to = sheet_swipe(xml)
            dev.shell(f"input swipe {x} {y_from} {x} {y_to} 400")
            swipes += 1
        time.sleep(1)
    raise NodeNotFound(f"workspace {name!r} not in the Workspaces sheet")


def verse_offset(xml: str, key_chapter: int | None, key_verse: int | None) -> int:
    """How far the language's Bible numbers verses from the KJV numbering the content uses: the toolbar shows the
    reference of the workspace's key (e.g. Schlachter shows Jeremiah 9:22 for KJV 9:23: offset -1). 0 when the
    chapter differs or nothing shows."""
    if key_chapter is None or key_verse is None:
        return 0
    for n in ET.fromstring(xml.encode()).iter("node"):
        m = re.fullmatch(r".*?(\d+):(\d+)", n.attrib.get("text", ""))
        if m and int(m.group(1)) == key_chapter:
            return int(m.group(2)) - key_verse
    return 0


IME_ID = "org.andbible.shotsime/.ShotsIme"


def type_text(dev: Device, text: str) -> None:
    """Types `text` into the focused field. ASCII goes through `input text`; anything else needs the helper IME
    (scripts/store-shots/ime), which is built, installed and selected on first use and replaced by the previous
    keyboard afterwards."""
    if text.isascii():
        dev.shell(f"input text {input_text_arg(text)}")
        return
    import shlex
    repo = Path(__file__).resolve().parents[3]
    apk = repo / ".local/store-shots/shotsime.apk"
    if not apk.exists():
        subprocess.run([str(repo / "scripts/store-shots/ime/build.sh"), str(apk)], check=True, capture_output=True,
                       stdin=subprocess.DEVNULL)
    if "org.andbible.shotsime" not in dev.shell("pm list packages org.andbible.shotsime"):
        subprocess.run([str(repo / "scripts/with-container-adb.sh"), "adb", "install", "-r", str(apk)], check=True,
                       capture_output=True, stdin=subprocess.DEVNULL)
    previous = dev.shell("settings get secure default_input_method").strip()
    for _ in range(10):  # the system lists a freshly installed IME with a delay
        if "enabled" in dev.shell(f"ime enable {IME_ID}"):
            break
        time.sleep(1)
    try:
        dev.shell(f"ime set {IME_ID}")
        time.sleep(1)
        dev.shell(f"am broadcast -a org.andbible.shotsime.TEXT -p org.andbible.shotsime --es text {shlex.quote(text)}")
        time.sleep(1)
    finally:  # an error above must not leave the helper keyboard selected
        if previous and previous != "null":
            dev.shell(f"ime set {previous}")


def verse_menu(dev: Device, content: Content, bid: str, offset: int = 0) -> None:
    verse = content.first_verse(bid) + offset
    end = time.monotonic() + 30
    while True:
        try:
            dev.tap(*verse_number_node(dev.dump(), verse))
            break
        except NodeNotFound:
            if time.monotonic() > end:
                raise
            time.sleep(1)
    dev.wait_for(text=UI_TEXT["bookmark_popup"])


def note_view_open(xml: str, prefix: str, tail: str) -> bool:
    """True when the formatted note view shows: some node holds the note's last characters without its first ones.
    The bookmark card's note line is ellipsized only visually, its node carries the whole text (prefix and tail in
    one node), and the label dialog opened by a wrong tap shows neither. Whitespace is ignored."""
    squash = lambda t: re.sub(r"\s+", "", t)
    p, t = squash(prefix), squash(tail)
    for n in ET.fromstring(xml.encode()).iter("node"):
        text = squash(n.attrib.get("text", ""))
        if t in text and p not in text:
            return True
    return False


# Where in the bookmark card's note line to tap: a leading edit icon opens the label dialog on tablets, so try the
# middle of the line first, then the left, then the right.
NOTE_TAP_FRACTIONS = (0.4, 0.1, 0.7, 0.25)


def open_note(dev: Device, content: Content, bid: str, offset: int = 0) -> None:
    """verse_menu, then tap the card's note line until the formatted note view shows: a node holds its last 14 characters
    without its first ones (see note_view_open). A wrong tap (label dialog) is closed with Back."""
    verse_menu(dev, content, bid, offset)
    prefix = content.note_prefix(bid)
    tail = plain(content.bookmark(bid).get("note", ""))[-14:]
    for fraction in NOTE_TAP_FRACTIONS:
        time.sleep(1.5)  # let the popup finish its entry animation: bounds read mid-slide miss the note
        give_up = time.monotonic() + 15
        while True:  # the card's note line can load a moment after the popup's title
            try:
                x1, y1, x2, y2 = node_bounds(dev.dump(), r"\s*" + re.escape(prefix) + ".*")
                break
            except NodeNotFound:
                if time.monotonic() > give_up:
                    raise
                time.sleep(1.5)
        dev.tap(x1 + int((x2 - x1) * fraction), y1 + min(20, (y2 - y1) // 2))  # first line: the node may wrap and span the chips
        time.sleep(2)
        if note_view_open(dev.dump(), prefix, tail):
            return
        dev.shell("input keyevent 4")  # Back: closes whatever the tap opened
    raise NodeNotFound(f"note view of {bid!r} did not open (tail {tail!r} not on screen)")


def perform(dev: Device, content: Content, action: str, arg: str | None, offset: int = 0) -> None:
    if action == "none":
        return
    if action == "verse_menu":
        verse_menu(dev, content, arg, offset)
    elif action == "note":
        open_note(dev, content, arg, offset)
    elif action == "label_dialog":
        verse_menu(dev, content, arg, offset)
        name = content.primary_label_name(arg)
        dev.tap_node(text_re=r"\s*" + re.escape(name) + r"\s*")
        dev.tap_node(text_re=r"\s*" + re.escape(UI_TEXT["edit_labels"]) + r"\s*")
    elif action == "book_chooser":
        # The reference title is the first text node of the toolbar (e.g. "Jeremiah 9:23").
        xml = dev.dump()
        dev.tap(*find_node(xml, text_re=r".*\d+:\d+"))
    elif action == "workspaces":
        open_options_menu(dev)
        dev.tap_node(text_re=workspaces_entry_re())
    elif action == "search":
        dev.tap_node(desc=UI_TEXT["menu"])
        dev.tap_node(text=UI_TEXT["find"])
        dev.tap_node(text=UI_TEXT["find"])
        type_text(dev, arg or "love")
        dev.shell("input keyevent 66")
        wait_for_search_results(dev)
    else:
        raise ValueError(f"unknown action {action}")


def wait_for_search_results(dev: Device, timeout: float = 300) -> None:
    """After the search is submitted: taps the index prompt's Create, waits while the index is being built (the progress
    banner), and returns once two dumps 3 s apart show neither."""
    prefix = UI_TEXT["creating_index"]
    end = time.monotonic() + timeout
    calm = 0
    time.sleep(3)
    while time.monotonic() < end:
        xml = dev.dump()
        busy = False
        try:
            dev.tap(*find_node(xml, text=UI_TEXT["create_index"]))
            busy = True
        except NodeNotFound:
            pass
        suffix = UI_TEXT["creating_index_after"]
        if any(is_index_banner(n.attrib.get("text", ""), prefix, suffix) for n in ET.fromstring(xml.encode()).iter("node")):
            busy = True
        calm = 0 if busy else calm + 1
        if calm >= 2:
            time.sleep(2)
            return
        time.sleep(3)
    raise NodeNotFound("search index did not finish")


def save_side_files(dev: Device, png: Path) -> None:
    """`<shot>.xml` (uiautomator dump) and `<shot>.web.txt` (every WebView's visible text) next to the raw, for
    `check-shots`. Best effort: a missing side file only means that check is skipped."""
    try:
        png.with_suffix(".xml").write_text(dev.dump())
    except Exception as e:  # noqa: BLE001
        print(f"android: no dump for {png.stem}: {e}", file=sys.stderr, flush=True)
    try:
        text = webview_texts(dev)
        if text.strip():
            png.with_suffix(".web.txt").write_text(text)
    except Exception as e:  # noqa: BLE001
        print(f"android: no WebView text for {png.stem}: {e}", file=sys.stderr, flush=True)


def parse_cdp_eval(stdout: str) -> str:
    """The value of `webview-cdp.sh ... eval`: the console backlog lines come first, the result is the line
    `=> "<json string>"`."""
    import json
    for line in reversed(stdout.splitlines()):
        if line.startswith("=> "):
            value = json.loads(line[3:])
            return value if isinstance(value, str) else ""
    return ""


def webview_texts(dev: Device) -> str:
    """Visible text of every BibleView page (one WebView per window; the search results are another page than the
    reading text): `document.body.innerText` of each, joined."""
    import json
    cdp = [str(dev.repo / "scripts/with-container-adb.sh"), str(dev.repo / "scripts/webview-cdp.sh"), dev.pkg]
    run = lambda *a: subprocess.run([*cdp, *a], capture_output=True, text=True, timeout=60, stdin=subprocess.DEVNULL)
    listing = run("list")
    start = listing.stdout.find("[")
    pages = [t for t in json.loads(listing.stdout[start:]) if t.get("type") == "page"] if start >= 0 else []
    texts = []
    for page in pages:
        out = run("eval", "document.body.innerText", "--target", page["title"] or page["url"])
        if out.returncode == 0:
            texts.append(parse_cdp_eval(out.stdout))
    return "\n".join(t for t in texts if t)


def run_plan(repo: Path, plan: dict, content_path: Path, demo_zip: Path, out_dir: Path, landscape: bool,
             settle: float = 5.0) -> list[str]:
    dev = Device(repo)
    content = Content(content_path)
    UI_TEXT.update(plan.get("ui_text", {}))  # the app's texts in the capture language (storeshots.ui_text)
    prepare_device(dev, plan["lang"], landscape)
    done, failed = [], []
    try:
        for night in (False, True):
            shots = [s for s in plan["shots"] if s["night"] == night]
            if not shots:
                continue
            set_night(dev, night)
            for s in shots:
                try:
                    subprocess.run([str(repo / "scripts/store-shots/android-seed.sh"), str(demo_zip), dev.pkg],
                                   check=True, capture_output=True, stdin=subprocess.DEVNULL)
                    lock_rotation(dev, landscape)
                    open_app(dev)
                    switch_workspace(dev, s["workspace"])
                    time.sleep(settle)
                    offset = verse_offset(dev.dump(), s.get("key_chapter"), s.get("key_verse"))
                    if offset:
                        print(f"android: {s['id']}: verse numbers are shifted by {offset:+d} in this Bible", flush=True)
                    perform(dev, content, s["action"], s["action_arg"], offset)
                    time.sleep(settle)
                    dev.screencap(out_dir / f"{s['id']}.png")
                    save_side_files(dev, out_dir / f"{s['id']}.png")
                    done.append(s["id"])
                    print(f"android: {s['id']}", flush=True)
                except Exception as e:  # noqa: BLE001 - record and continue; the set stays incomplete
                    failed.append(s["id"])
                    print(f"android: FAILED {s['id']}: {e}", file=sys.stderr, flush=True)
                    try:  # diagnostics are best effort: they must not stop the remaining shots
                        dev.screencap(out_dir / "failed" / f"{s['id']}.png")
                        (out_dir / "failed" / f"{s['id']}.xml").write_text(dev.dump())
                    except Exception as e2:  # noqa: BLE001
                        print(f"android: no diagnostics for {s['id']}: {e2}", file=sys.stderr, flush=True)
    finally:
        for restore in (lambda: set_night(dev, False), lambda: exit_demo_mode(dev)):
            try:
                restore()
            except Exception as e:  # noqa: BLE001
                print(f"android: cleanup failed: {e}", file=sys.stderr, flush=True)
    if failed:
        print(f"android: failed shots: {', '.join(failed)}", file=sys.stderr)
    return done


def main(argv: list[str]) -> int:
    import argparse
    import json
    p = argparse.ArgumentParser(prog="android_driver")
    p.add_argument("--plan", required=True)
    p.add_argument("--content", required=True)
    p.add_argument("--zip", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--landscape", action="store_true")
    a = p.parse_args(argv)
    from .state import repo_root
    plan = json.loads(Path(a.plan).read_text())
    done = run_plan(repo_root(), plan, Path(a.content), Path(a.zip), Path(a.out), a.landscape)
    return 0 if len(done) == len(plan["shots"]) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
