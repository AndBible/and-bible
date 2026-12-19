"""Microsoft Store screenshots from the Windows 11 VM (`scripts/windows-vm.sh`, windows-vm skill): the VM side.

One VM boot serves a list of languages. Per boot: SSH readiness, the account's password set never to expire (the shared
base image is older than Windows' 42-day limit), console logon, developer mode, the Store-identity MSIX registered from
its unpacked folder, a hidden pointer, a magenta desktop and an auto-hidden taskbar (`windows/guest-setup.ps1`).
Per language: the language's Sword modules in `%APPDATA%\\AndBible\\sword`. Per shot: a fresh profile (demo databases
with the shot's workspace current, `device-settings.properties` with the UI language and night mode), the app started
from its Start menu identity, maximised with Win+Up, and captured with QEMU's screendump once two frames 1.5 s apart are
identical and no magenta pixel shows. The verse menu shot clicks the verse number through WebView2's DevTools protocol
(the port comes from the per-app WebView2 policy, so other WebView2 apps of the guest do not take it).

A language's PNGs are written together after all its shots succeed, so a run interrupted mid-language leaves nothing
half done and a rerun skips the finished languages (`--force` recaptures them).
"""
from __future__ import annotations

import io
import json
import os
import shutil
import socket
import subprocess
import tarfile
import tempfile
import time
import urllib.request
import zipfile
from pathlib import Path

import yaml

from .errors import ShotError
from .manifest import load_manifest
from .state import repo_root
from .windows import (STORE_IDENTITY, WinShot, check_png, complete, desktop_prepared, device_settings, msix_identity,
                      patch_settings, same_language, uncovered, windows_plan, workspace_id)

DEVTOOLS_PORT = 9877            # guest port, set for AndBible.exe only (WebView2 AdditionalBrowserArguments policy)
GUEST_PACKAGE = r"C:\abtest\WindowsApps\AndBible"   # "\WindowsApps\" in the path: the app runs as the Store build
APP_START_TIMEOUT = 150
SETTLE_TIMEOUT = 60
SETUP_TIMEOUT = 180             # guest-setup.ps1 (fire-and-forget through gui-run) must leave its marker within this
SETUP_OK = "C:\\abtest\\setup-ok.txt"
SETUP_ERROR = "C:\\abtest\\setup-error.txt"
SCREEN = (1920, 1080)
DESKTOP_CHECKS = 30             # magenta-desktop checks 3 s apart after the setup
DESKTOP_STABLE = 3              # ... of which this many in a row must pass
SHELL_UP_S = 10                 # Explorer must have been running this long (it restarts with the taskbar shown)
PARK = (960, 11)                # the pointer (invisible) rests on the title bar: nothing there reacts to hover


def log(msg: str) -> None:
    print(f"windows-capture: {msg}", flush=True)


class Vm:
    """`scripts/windows-vm.sh` from Python."""

    def __init__(self, repo: Path):
        self.repo = repo
        self.script = repo / "scripts" / "windows-vm.sh"
        self.dir = Path(os.environ.get("WINDOWS_VM_DIR") or repo / ".local" / "windows-vm")
        self.id = os.environ.get("WINDOWS_VM_ID") or socket.gethostname()
        self.env = dict(os.environ, WINDOWS_VM_RESOLUTION="1920x1080", WINDOWS_VM_SCREEN="1920x1080")

    def run(self, *args: str, stdin=None, check: bool = True, timeout: float = 300) -> str:
        r = subprocess.run(["bash", str(self.script), *args], env=self.env, stdin=stdin if stdin is not None
                           else subprocess.DEVNULL, capture_output=True, text=True, timeout=timeout)
        if check and r.returncode != 0:
            raise ShotError("vm", f"windows-vm.sh {args[0]} failed ({r.returncode}): {(r.stderr or r.stdout).strip()[-800:]}")
        return r.stdout

    def ps(self, script: str, check: bool = True, timeout: float = 300) -> str:
        return self.run("ssh", script, check=check, timeout=timeout)

    def running(self) -> bool:
        return self.run("status", check=False, timeout=60).startswith("running")

    def shot(self):
        from PIL import Image
        name = f"{self.id}-storeshot"
        self.run("shot", name, timeout=60)
        path = self.dir / "shots" / f"{name}.png"
        with Image.open(path) as im:
            im.load()
            out = im.convert("RGB")
        path.unlink()
        return out

    def ssh_ready(self, timeout: float) -> None:
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                if self.run("ssh", "Write-Output ready", check=False, timeout=15).strip() == "ready":
                    return
            except subprocess.TimeoutExpired:
                pass
            time.sleep(3)
        raise ShotError("vm", f"Windows SSH not ready within {timeout:.0f} s")

    def console_user(self) -> bool:
        out = self.ps("query user 2>$null", check=False, timeout=30)
        return any("console" in line and "Active" in line for line in out.splitlines())


def check_resolution(image) -> None:
    if image.size != SCREEN:
        raise ShotError("vm", f"the VM screen is {image.size[0]}x{image.size[1]}, expected {SCREEN[0]}x{SCREEN[1]}")


def boot_and_logon(vm: Vm) -> None:
    _boot_and_logon(vm)
    check_resolution(vm.shot())


def _boot_and_logon(vm: Vm) -> None:
    if not vm.running():
        log("starting the VM (1920x1080)")
        vm.run("start", timeout=120)
    vm.ssh_ready(300)
    # Before the first logon: a password past Windows' maximum age blocks the console logon with a change dialog.
    vm.ps("net accounts /maxpwage:unlimited | Out-Null; Set-LocalUser -Name abtest -PasswordNeverExpires $true;"
          " powercfg /change monitor-timeout-ac 0; powercfg /change standby-timeout-ac 0")
    if vm.console_user():
        return
    credentials = vm.dir / "credentials"
    for attempt in range(3):
        vm.run("key", "shift")
        time.sleep(2)
        vm.run("key", "enter")     # lock screen -> password field
        time.sleep(4)
        with open(credentials, "rb") as secret:
            vm.run("type-stdin", stdin=secret)
        vm.run("key", "enter")
        end = time.monotonic() + 90
        while time.monotonic() < end:
            if vm.console_user():
                log("console logon done")
                time.sleep(15)     # first-logon shell start
                return
            time.sleep(5)
        log(f"console logon attempt {attempt + 1} did not finish; retrying")
    raise ShotError("vm", "console logon failed (see a `windows-vm.sh shot` of the screen)")


def blank_cursor() -> bytes:
    """A 32x32 fully transparent .cur (1 bpp: XOR mask 0, AND mask 1)."""
    import struct
    xor, and_ = bytes(128), b"\xff" * 128
    header = struct.pack("<IiiHHIIiiII", 40, 32, 64, 1, 1, 0, len(xor) + len(and_), 0, 0, 2, 0)
    image = header + b"\x00\x00\x00\x00\xff\xff\xff\x00" + xor + and_
    return struct.pack("<HHH", 0, 2, 1) + struct.pack("<BBBBHHII", 32, 32, 0, 0, 0, 0, len(image), 22) + image


def install_app(vm: Vm, msix: Path, work: Path) -> str:
    """Registers the MSIX (unless this version already is) and prepares the desktop; returns the app's AUMID."""
    ident = msix_identity(msix)
    if ident.name != STORE_IDENTITY:
        raise ShotError("msix", f"{msix.name} is {ident.name!r}, not the Store identity {STORE_IDENTITY}")
    vm.ps("New-Item -ItemType Directory -Force C:\\abtest | Out-Null;"
          " reg add HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\AppModelUnlock /t REG_DWORD /f"
          " /v AllowDevelopmentWithoutDevLicense /d 1 | Out-Null;"
          " $k='HKCU:\\Software\\Policies\\Microsoft\\Edge\\WebView2\\AdditionalBrowserArguments';"
          f" New-Item -Force $k | Out-Null; Set-ItemProperty $k AndBible.exe '--remote-debugging-port={DEVTOOLS_PORT}'")
    current = vm.ps("(Get-AppxPackage -Name SykerSoftware.AndBibleBibleStudy | ? InstallLocation -eq"
                    f" '{GUEST_PACKAGE}').Version", check=False).strip()
    if current != ident.version:
        log(f"registering {msix.name} ({ident.version})")
        vm.run("scp-to", str(msix), "C:/abtest/andbible.msix.zip", timeout=900)
        vm.ps(f"$p='{GUEST_PACKAGE}'; if (Test-Path $p) {{ Remove-Item -Recurse -Force $p }};"
              " Expand-Archive C:\\abtest\\andbible.msix.zip $p; Remove-Item C:\\abtest\\andbible.msix.zip;"
              " Remove-Item (Join-Path $p AppxBlockMap.xml)", timeout=900)
    cur = work / "blank.cur"
    cur.write_bytes(blank_cursor())
    vm.run("scp-to", str(cur), "C:/abtest/blank.cur")
    vm.run("scp-to", str(Path(__file__).resolve().parents[1] / "windows" / "guest-setup.ps1"), "C:/abtest/guest-setup.ps1")
    # Not `Remove-Item -ErrorAction SilentlyContinue`: a missing file still leaves $? false and powershell exits 1.
    vm.ps(f"foreach ($f in '{SETUP_OK}', '{SETUP_ERROR}') {{ if (Test-Path $f) {{ Remove-Item -Force $f }} }}")
    vm.run("gui-run", f"powershell -NoProfile -ExecutionPolicy Bypass -File C:\\abtest\\guest-setup.ps1 -Package"
           f" {GUEST_PACKAGE} -Cursor C:\\abtest\\blank.cur")
    wait_for_setup(vm)
    end = time.monotonic() + 120
    while time.monotonic() < end:
        pfn = vm.ps("(Get-AppxPackage -Name SykerSoftware.AndBibleBibleStudy | ? InstallLocation -eq"
                    f" '{GUEST_PACKAGE}' | ? Version -eq '{ident.version}').PackageFamilyName", check=False).strip()
        if pfn:
            if wait_desktop_prepared(vm):
                return f"{pfn}!AndBible"
            raise ShotError("vm", "the desktop is not prepared (not a magenta screen with no app running: taskbar"
                                  " or a window visible); guest-setup.ps1 did not take effect (C:\\abtest\\gui\\*.log)")
        time.sleep(3)
    raise ShotError("msix", "the package did not register (C:\\abtest\\gui\\*.log in the guest)")


def wait_desktop_prepared(vm: Vm) -> bool:
    """Whether the desktop becomes prepared and stays so: Explorer running for SHELL_UP_S and DESKTOP_STABLE magenta
    screens in a row. guest-setup.ps1 kills Explorer; until Winlogon has restarted it the screen is all magenta with no
    taskbar, and an app started in that gap gets the taskbar over it and is not maximised by Win+Up (the first language
    of each group run, af/hu/ru, failed so). Explorer then shows the taskbar and hides it later; a slow guest or a toast
    takes a while."""
    in_row = 0
    for _ in range(DESKTOP_CHECKS):
        time.sleep(3)
        shell = vm.ps("@(Get-Process explorer -ErrorAction SilentlyContinue | ? { $_.StartTime -lt"
                      f" (Get-Date).AddSeconds(-{SHELL_UP_S}) }}).Count", check=False).strip()
        in_row = in_row + 1 if shell not in ("", "0") and desktop_prepared(vm.shot()) else 0
        if in_row >= DESKTOP_STABLE:
            return True
    return False


def wait_for_setup(vm: Vm, timeout: float = SETUP_TIMEOUT) -> None:
    """guest-setup.ps1 runs fire-and-forget in the console session; it writes setup-ok.txt as its last step or
    setup-error.txt with the error. Neither within `timeout` is a failure too."""
    probe = (f"if (Test-Path {SETUP_ERROR}) {{ 'error ' + (Get-Content -Raw {SETUP_ERROR}) }}"
             f" elseif (Test-Path {SETUP_OK}) {{ 'ok' }}")
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        out = vm.ps(probe, check=False).strip()
        if out.startswith("error"):
            raise ShotError("vm", f"guest-setup.ps1 failed: {out[5:].strip()}")
        if out == "ok":
            return
        time.sleep(3)
    raise ShotError("vm", f"guest-setup.ps1 left no marker within {timeout:.0f} s (C:\\abtest\\gui\\*.log in the guest)")


def save_diagnostic(vm: Vm, name: str) -> None:
    """Keeps the current VM screen as <work>/diag/<name>.png before a failure is raised (the app is still running), so
    the cause (a dialog, a crash, a window that is not maximised) can be seen afterwards."""
    try:
        work = Path(os.environ.get("STORE_SHOTS_WORK") or vm.repo / ".local" / "store-shots")
        (work / "diag").mkdir(parents=True, exist_ok=True)
        path = work / "diag" / f"{name}.png"
        vm.shot().save(path)
        log(f"diagnostic screenshot: {path}")
    except Exception as e:   # never hide the real failure
        log(f"no diagnostic screenshot: {type(e).__name__}: {e}")


class DevTools:
    """WebView2 DevTools through an SSH tunnel to the guest port."""

    def __init__(self, vm: Vm):
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            self.port = s.getsockname()[1]
        self.proc = subprocess.Popen(["bash", str(vm.script), "tunnel", str(self.port), str(DEVTOOLS_PORT)], env=vm.env,
                                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(2)
        if self.proc.poll() is not None:
            raise ShotError("devtools", "the SSH tunnel to the guest did not start")

    def close(self) -> None:
        self.proc.terminate()
        try:
            self.proc.wait(10)
        except subprocess.TimeoutExpired:
            self.proc.kill()

    def pages(self) -> list[dict]:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=5) as r:
                return [p for p in json.load(r) if p.get("type") == "page" and "bibleview" in p.get("url", "")]
        except (OSError, ValueError):
            return []

    def session(self, page: dict):
        import websocket
        ws = websocket.create_connection(page["webSocketDebuggerUrl"], timeout=15, suppress_origin=True)
        counter = iter(range(1, 1 << 30))

        def call(method: str, params: dict) -> dict:
            n = next(counter)
            ws.send(json.dumps({"id": n, "method": method, "params": params}))
            while True:
                r = json.loads(ws.recv())
                if r.get("id") == n:
                    if "error" in r:
                        raise ShotError("devtools", f"{method}: {r['error']}")
                    return r.get("result", {})
        return ws, call

    def evaluate(self, page: dict, expression: str):
        ws, call = self.session(page)
        try:
            r = call("Runtime.evaluate", {"expression": expression, "returnByValue": True})
            return r.get("result", {}).get("value")
        finally:
            ws.close()

    def click_verse_below_top(self, page: dict, delta: int) -> None:
        """Clicks the first word of the verse `delta` verses after the first verse at the top of the view (the
        workspace's key verse, where the app scrolls to), so the Bible's own verse numbering does not matter. A word,
        not the verse number: the popup then also offers "Definition & Morphology", as in the hand-made English shot."""
        expr = f"""(() => {{
            const verses = [...document.querySelectorAll('.verse.ordinal')];
            const top = verses.find(e => e.getBoundingClientRect().top >= -5);
            if (!top) return null;
            const target = document.getElementById('o-' + (Number(top.dataset.ordinal) + {delta}));
            if (!target) return null;
            const walk = document.createTreeWalker(target, NodeFilter.SHOW_TEXT);
            for (let t = walk.nextNode(); t; t = walk.nextNode()) {{
                if (t.parentElement.closest('.verseNumber, .skip-offset, sup, a')) continue;
                const m = /[^\\s\\p{{P}}]{{2,}}/u.exec(t.data);
                if (!m) continue;
                const range = document.createRange();
                range.setStart(t, m.index);
                range.setEnd(t, m.index + Math.min(m[0].length, 3));
                const r = range.getBoundingClientRect();
                if (r.width > 0) return [r.x + r.width / 2, r.y + r.height / 2];
            }}
            return null;
        }})()"""
        ws, call = self.session(page)
        try:
            point = call("Runtime.evaluate", {"expression": expr, "returnByValue": True}).get("result", {}).get("value")
            if not point:
                raise ShotError("bookmarks-labels", f"no word of the verse {delta} verses below the top verse")
            x, y = point
            for kind in ("mouseMoved", "mousePressed", "mouseReleased"):
                call("Input.dispatchMouseEvent", {"type": kind, "x": x, "y": y, "button": "left", "clickCount": 1})
        finally:
            ws.close()


def settled(vm: Vm, timeout: float = SETTLE_TIMEOUT, require_covered: bool = True):
    """The screen once two captures 1.5 s apart are identical (and, by default, no magenta desktop pixel shows)."""
    end = time.monotonic() + timeout
    prev = vm.shot()
    while time.monotonic() < end:
        time.sleep(1.5)
        cur = vm.shot()
        if cur.tobytes() == prev.tobytes() and (not require_covered or not uncovered(cur)):
            return cur
        prev = cur
    return None


def stage_sword(lang: str, modules: list[Path], stage: Path) -> Path:
    tar_path = stage / f"{lang}-sword.tar"
    with tarfile.open(tar_path, "w") as tar:
        for z in modules:
            with zipfile.ZipFile(z) as zf:
                for info in zf.infolist():
                    if info.is_dir():
                        continue
                    data = zf.read(info)
                    ti = tarfile.TarInfo("sword/" + info.filename)
                    ti.size = len(data)
                    tar.addfile(ti, io.BytesIO(data))
    return tar_path


def stage_profile(lang: str, shot: WinShot, demo_zip: Path, notice_version: str, stage: Path) -> Path:
    """databases/ (the demo backup's, with the shot's workspace current) and config/device-settings.properties."""
    tmp = stage / f"profile-{shot.file}"
    shutil.rmtree(tmp, ignore_errors=True)
    (tmp / "databases").mkdir(parents=True)
    (tmp / "config").mkdir()
    with zipfile.ZipFile(demo_zip) as zf:
        for name in zf.namelist():
            if name.startswith("db/") and name.endswith(".sqlite3"):
                (tmp / "databases" / Path(name).name).write_bytes(zf.read(name))
    ws = workspace_id(tmp / "databases" / "workspaces.sqlite3", shot.workspace)
    patch_settings(tmp / "databases" / "settings.sqlite3", ws, notice_version)
    (tmp / "config" / "device-settings.properties").write_text(device_settings(lang, shot.night))
    tar_path = stage / f"{lang}-{shot.file}.tar"
    with tarfile.open(tar_path, "w") as tar:
        tar.add(tmp / "databases", "databases")
        tar.add(tmp / "config", "config")
    shutil.rmtree(tmp)
    return tar_path


def close_app(vm: Vm) -> None:
    vm.run("key", "alt+f4")
    end = time.monotonic() + 30
    while time.monotonic() < end:
        if not vm.ps("Get-Process AndBible -ErrorAction SilentlyContinue | Select-Object -First 1 -Expand Id",
                     check=False).strip():
            return
        time.sleep(2)
    log("the app did not close in 30 s; stopping it")
    vm.ps("Get-Process AndBible -ErrorAction SilentlyContinue | Stop-Process -Force", check=False)


def capture_shot(vm: Vm, dt: DevTools, aumid: str, lang: str, shot: WinShot, profile: Path, ui_lang: str):
    vm.run("scp-to", str(profile), "C:/abtest/profile.tar")
    vm.ps("Get-Process AndBible -ErrorAction SilentlyContinue | Stop-Process -Force; Start-Sleep 1;"
          " $d=\"$env:APPDATA\\AndBible\"; New-Item -ItemType Directory -Force $d | Out-Null;"
          " Get-ChildItem $d | ? Name -ne sword | Remove-Item -Recurse -Force; tar -xf C:\\abtest\\profile.tar -C $d;"
          " if ($LASTEXITCODE) { throw 'tar failed' }")
    vm.run("mouse", "move", *map(str, PARK))
    vm.run("gui-run", f"explorer.exe shell:AppsFolder\\{aumid}")
    end = time.monotonic() + APP_START_TIMEOUT
    pages: list[dict] = []
    while time.monotonic() < end and not pages:
        time.sleep(3)
        if dt.proc.poll() is not None:
            raise ShotError("devtools", "the SSH tunnel to the guest ended")
        pages = dt.pages()
    if not pages:
        raise ShotError(shot.id, f"no BibleView appeared within {APP_START_TIMEOUT} s")
    url = pages[0]["url"]
    want_night = "night=true" if shot.night else "night=false"
    if want_night not in url:
        raise ShotError(shot.id, f"BibleView is not in the expected mode ({want_night}): {url}")
    page_lang = url.split("lang=")[1].split("&")[0] if "lang=" in url else ""
    if not same_language(page_lang, ui_lang):
        raise ShotError(shot.id, f"BibleView language {page_lang!r}, expected {ui_lang!r}")
    time.sleep(5)
    for attempt in range(3):
        vm.run("key", "meta_l+up")           # maximise
        time.sleep(3)
        if settled(vm, timeout=40) is not None:
            break
        log(f"{shot.file}: window not maximised or not settled (attempt {attempt + 1})")
        save_diagnostic(vm, f"{lang}-{shot.file}-maximise-{attempt + 1}")
    else:
        raise ShotError(shot.id, "the app window does not cover the screen (magenta desktop visible) or never settles")
    if shot.verse_delta is not None:
        before = vm.shot()
        try:
            dt.click_verse_below_top(dt.pages()[0], shot.verse_delta)
        except ShotError:
            save_diagnostic(vm, f"{lang}-{shot.file}-verse")
            raise
        time.sleep(3)
        image = settled(vm)
        from PIL import ImageChops
        if image is None or ImageChops.difference(before, image).getbbox() is None:
            raise ShotError(shot.id, "the verse menu did not open")
    else:
        time.sleep(3)
        image = settled(vm)
    if image is None:
        raise ShotError(shot.id, "the screen did not settle")
    close_app(vm)
    return image


def run_language(vm: Vm, dt: DevTools, aumid: str, lang: str, plan: list[WinShot], demo_zip: Path,
                 modules: list[Path], notice_version: str, out_dir: Path, stage: Path) -> float:
    from .windows import ui_tag
    t0 = time.monotonic()
    sword = stage_sword(lang, modules, stage)
    vm.run("scp-to", str(sword), "C:/abtest/sword.tar", timeout=900)
    vm.ps("Get-Process AndBible -ErrorAction SilentlyContinue | Stop-Process -Force; Start-Sleep 1;"
          " $d=\"$env:APPDATA\\AndBible\"; if (Test-Path $d\\sword) { Remove-Item -Recurse -Force $d\\sword };"
          " New-Item -ItemType Directory -Force $d | Out-Null; tar -xf C:\\abtest\\sword.tar -C $d;"
          " if ($LASTEXITCODE) { throw 'tar failed' }; Remove-Item C:\\abtest\\sword.tar", timeout=900)
    sword.unlink()
    images = {}
    for shot in plan:
        profile = stage_profile(lang, shot, demo_zip, notice_version, stage)
        ts = time.monotonic()
        images[shot.file] = capture_shot(vm, dt, aumid, lang, shot, profile, ui_tag(lang))
        profile.unlink()
        log(f"{lang} {shot.file}: {time.monotonic() - ts:.0f} s")
    tmp = out_dir.parent / f".{out_dir.name}.partial"
    shutil.rmtree(tmp, ignore_errors=True)
    try:
        tmp.mkdir(parents=True)
        for name, image in images.items():
            image.save(tmp / f"{name}.png", format="PNG", optimize=True)
        problems = [p for s in plan for p in check_png(tmp / f"{s.file}.png")]
        if problems:
            raise ShotError(lang, "; ".join(problems))
        if out_dir.exists():
            for old in out_dir.glob("*.png"):
                old.unlink()
        out_dir.mkdir(parents=True, exist_ok=True)
        for f in tmp.iterdir():
            f.replace(out_dir / f.name)
        tmp.rmdir()
    finally:
        shutil.rmtree(tmp, ignore_errors=True)   # a failure leaves no .partial behind
    return time.monotonic() - t0


def incomplete_langs(sub: Path, langs: list[str], out_root: Path) -> list[str]:
    """The languages whose PNG set in out_root/<lang> is not complete (see windows.complete)."""
    shots = load_manifest(sub / "shots.yaml")
    en_content = yaml.safe_load((sub / "demo-content" / "en" / "content.yaml").read_text())
    out = []
    for lang in langs:
        content = yaml.safe_load((sub / "demo-content" / lang / "content.yaml").read_text())
        if not complete(out_root / lang, windows_plan(shots, lang, content, en_content)):
            out.append(lang)
    return out


def cmd_incomplete(args) -> int:
    langs = [l for l in args.lang.split(",") if l]
    print(",".join(incomplete_langs(repo_root() / "store-screenshots", langs, Path(args.out))))
    return 0


def cmd_capture(args) -> int:
    repo = repo_root()
    sub = repo / "store-screenshots"
    shots = load_manifest(sub / "shots.yaml")
    en_content = yaml.safe_load((sub / "demo-content" / "en" / "content.yaml").read_text())
    langs = [l for l in args.lang.split(",") if l]
    work = Path(os.environ.get("STORE_SHOTS_WORK") or repo / ".local" / "store-shots")
    out_root = Path(args.out)
    msix = Path(args.msix)
    notice_version = msix_identity(msix).main_version
    todo = []
    for lang in langs:
        content = yaml.safe_load((sub / "demo-content" / lang / "content.yaml").read_text())
        plan = windows_plan(shots, lang, content, en_content)
        if not args.force and complete(out_root / lang, plan):
            log(f"{lang}: already complete in {out_root / lang}, skipped (--force recaptures)")
            continue
        demo_zip = work / lang / "demo.abdb.zip"
        modules = [Path(p) for p in (work / lang / "modules.list").read_text().split("\n") if p]
        if not demo_zip.exists() or not modules:
            raise ShotError(lang, f"run prepare-lang.sh {lang} first ({demo_zip}, {work / lang / 'modules.list'})")
        todo.append((lang, plan, demo_zip, modules))
    if not todo:
        return 0
    vm = Vm(repo)
    stage = Path(tempfile.mkdtemp(prefix="windows-capture-", dir=args.stage))
    timings: dict[str, float] = {}
    failed: list[str] = []
    try:
        boot_and_logon(vm)
        aumid = install_app(vm, msix, stage)
        dt = DevTools(vm)
        try:
            for lang, plan, demo_zip, modules in todo:
                log(f"{lang}: {len(plan)} shots")
                try:
                    timings[lang] = run_language(vm, dt, aumid, lang, plan, demo_zip, modules, notice_version,
                                                 out_root / lang, stage)
                except Exception as e:   # the next language still runs; a rerun retries this one
                    failed.append(lang)
                    log(f"{lang}: FAILED: {type(e).__name__}: {e}")
                    try:
                        vm.ps("Get-Process AndBible -ErrorAction SilentlyContinue | Stop-Process -Force", check=False)
                    except Exception as e2:
                        log(f"{lang}: could not stop the app: {type(e2).__name__}: {e2}")
                    continue
                log(f"{lang}: done in {timings[lang]:.0f} s -> {out_root / lang}")
        finally:
            dt.close()
    finally:
        shutil.rmtree(stage, ignore_errors=True)
    log("times: " + ", ".join(f"{l} {t:.0f} s" for l, t in timings.items()))
    if failed:
        log(f"failed: {','.join(failed)} (rerun with --lang {','.join(failed)})")
        return 1
    return 0


def register(sub) -> None:
    p = sub.add_parser("windows-incomplete", help="print the languages (comma separated) not yet complete in --out")
    p.add_argument("--lang", required=True)
    p.add_argument("--out", required=True)
    p.set_defaults(handler=cmd_incomplete)
    p = sub.add_parser("windows-capture", help="capture the Microsoft Store screenshots of languages in the Windows VM")
    p.add_argument("--lang", required=True, help="app locale codes, comma separated (e.g. en,fi)")
    p.add_argument("--msix", required=True, help="the Store-identity MSIX (CI artifact andbible-desktop-windows-x64-msix)")
    p.add_argument("--out", required=True, help="output root; PNGs go to <out>/<lang>/")
    p.add_argument("--stage", required=True, help="scratch directory for staged profiles")
    p.add_argument("--force", action="store_true", help="recapture languages that are already complete")
    p.set_defaults(handler=cmd_capture)
