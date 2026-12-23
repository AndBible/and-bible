# Emulator and WebView debugging

Use the `android-emulator` project skill for emulator commands. Use `verifying-on-a-runtime`
when choosing Android, iOS (`ios-mac`), Windows (`windows-vm`) or Linux desktop
(`desktop-linux-live`) verification; runtime evidence and automated gates are separate.

How to verify AndBible on an emulator and debug the BibleView (Vue.js) running inside the
Android WebView, from a dev container or any Linux box where the helper scripts in `scripts/`
apply. All scripts are plain bash (plus one Python and one Node helper) and have usage text in
their headers.

## The adb model: two servers, two ports

| Port | adb-server | Device it sees |
|------|------------|----------------|
| 5037 (adb default) | the shared host adb-server, forwarded into the container | a real phone paired on the host |
| 5038 | a container-local adb-server | an in-container emulator |

A bare `adb` talks to 5037 and sees the phone. An emulator binds its console and adbd ports on
the container's own localhost, which the host server cannot reach, so emulator work needs its own
server. The container-local one cannot use 5037 (the port forward occupies it), hence 5038.

Rules of thumb:

- Do not kill or restart the 5037 server from inside the container; that takes the phone away
  from every container sharing it. An empty `adb devices` on 5037 is a fact to report.
- `./gradlew install*` uses the SDK's own adb, and a client of another version replaces the
  running server. Use it only while `/opt/android-sdk/platform-tools/adb version` matches the
  host's adb (it did on 2026-10-23, both 37.0.1); otherwise install with `adb install -r -d <apk>`.

### `scripts/with-container-adb.sh`

Runs any command with `ANDROID_ADB_SERVER_PORT=5038` (and `ADB_SERVER_SOCKET` unset), so adb
auto-spawns the container-local server and the emulator registers with it:

```bash
scripts/with-container-adb.sh adb devices
scripts/with-container-adb.sh scripts/andbible-emu.sh boot
scripts/with-container-adb.sh ./gradlew connectedCheck
```

## Emulator version and GPU mode

The in-container emulator used to die with exit code 139 (SIGSEGV) every few minutes of testing,
and its host process grew by ~250 MB per app restart. Both come from gfxstream, the emulator's
host-side graphics renderer, in emulator 37.2.12 (the stable build in October 2026):

- **Leak.** Each guest process that dies with a GL context (an app force-stop, `pm clear`, a
  WebView renderer exit) leaves ~16 host threads (SwiftShader worker pools, named `RenderThread`)
  and ~250 MB behind. After ~70 restarts qemu used 11 GB for a 4 GB AVD.
- **Crash.** A guest process dying while another one starts (force-stop + relaunch) races
  `FrameBuffer::cleanupProcGLObjects` against `ColorBufferGl::create` on another render thread,
  which then runs GL with no current context and crashes in `TextureResize::TextureResize`
  (`strlen(NULL)`). Captured with gdb on 2026-10-16; host load widens the race window.
- `-gpu guest` does not help: on 37.x it still renders on the host (swangle), with the same leak.

Emulator **37.3.4** has neither problem in the same tests (25 force-stop cycles that crashed 37.2.12
at cycle 6; a 30-minute soak with `pm clear` every fifth cycle under extra CPU load). The jailbee
golden image therefore installs the SDK itself, with that emulator build pinned
(`.jailbee/install.d/94-android-sdk.sh`, `/opt/android-sdk`), instead of mounting the host SDK.
Do not `sdkmanager --update` there: it would replace the pinned emulator with the stable one.
`scripts/andbible-emu.sh boot` warns when it finds an older emulator.

GPU mode (`ANDBIBLE_EMU_GPU`, default `auto`):

| Mode | When | Notes |
|------|------|-------|
| `host` | a GPU render node (`/dev/dri/renderD*`) plus `weston` and `Xwayland` exist | Mesa on the host GPU. `andbible-emu.sh` starts a headless weston with Xwayland, because the emulator's `-gpu host` on Linux needs a GLX display. Boots in ~17 s; no SwiftShader thread pools at all. |
| `swiftshader_indirect` | fallback, also automatic when `host` fails to start | CPU rendering, roughly 2 cores busy while the app draws. Stable on 37.3.4 (56 mixed cycles under load); qemu RSS still grows ~10 MB per app restart, so reboot the emulator after a few hundred. |

Two more boot failures that `boot` now prevents: a killed emulator leaves its AVD lock behind
("Another emulator instance is running"), and a `netsimd` (the emulators' shared network daemon)
left half shut down by an earlier emulator makes the next one hang until its watchdog exits 139
("detected a hanging thread 'QEMU2 main loop'"). When no qemu is running, `boot` removes both.

Check a running emulator with `scripts/andbible-emu.sh health` (version, GPU, AVD and uptime, qemu
threads and RSS, GPU buffers, exit code). A thread count or RSS that grows with every app restart
means the leak is back.

**Memory.** One emulator costs about 6 GB of host RAM: qemu's RSS (about 4.5 GB for a 4 GB guest)
plus its GPU buffers. With `-gpu host` on the integrated Intel GPU those buffers are ordinary RAM
but not part of qemu's RSS (`health` reads them from the render node's DRM fdinfo: 1.8 GB after 14
hours of verification on 2026-10-17). Containers share the machine's RAM, so emulators left
running add up: on 2026-10-16 four containers with emulators nearly filled the host. Hence `boot`
refuses while any qemu runs in the container (not only when adb lists a device), and an emulator
is stopped with `kill` as soon as its work is done.

## Creating the AVD: `scripts/emulator-avds.sh`

Creates an AVD, default `screenshot_phone` (Pixel 6 Pro, API 36, `google_apis` x86_64, 6 GB
userdata), in `$ANDROID_AVD_HOME`. Idempotent; `andbible-emu.sh boot` calls it when the AVD is
missing. It needs `$ANDROID_HOME` with cmdline-tools and the profile's system image; the golden
image has the `google_apis` x86_64 images for API 36, 28, 29, 30 and 34.

Other names are profiles (`scripts/emulator-avds.sh --list`; an unknown name gets the default
profile):

| AVD | API | Device | Use |
|---|---|---|---|
| `screenshot_phone` | 36 | Pixel 6 Pro | default |
| `t9_api23` | 23 | Pixel 3 | our `minSdk`; image not in the golden image (`sdkmanager 'system-images;android-23;google_apis;x86_64'`); stock WebView 44, see below |
| `t9_api28` | 28 | Pixel 3 | stock WebView 69, below the app's floor of 83 (old-WebView notice) |
| `t9_api29` | 29 | Pixel 3 | stock WebView 74 |
| `t9_api30`, `t9_api34` | 30, 34 | Pixel 4, Pixel 6 | the API 30-34 inset and cutout path |
| `emu_api30_tablet` | 30 | 10.1in WXGA, 1280x800 @213 | tablet; `wm size 800x1280` + `wm density 300` for a phone-shaped display |
| `tablet_api36` | 36 | Pixel Tablet | tablet on the current API |

For a working BibleView on API 28/29, sideload the AOSP WebView 91 (`android12-release`; 128 crashes
on API 29). The `google_apis` images are `userdebug`, so the unsigned provider is accepted:

```bash
curl -fsSL 'https://android.googlesource.com/platform/external/chromium-webview/+/refs/heads/android12-release/prebuilt/x86_64/webview.apk?format=TEXT' | base64 -d > webview-91.apk
adb install -r -d webview-91.apk
adb shell cmd webviewupdate set-webview-implementation com.android.webview
adb shell dumpsys webviewupdate | grep 'Current WebView'
```

API 23 (`t9_api23`) refuses the sideload (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) and has no `webviewupdate`. Replace the
system WebView in the throwaway AVD instead. Use WebView 101 (`android13-release`, `minSdk` 23): 91 passes the app's version
check but leaves the text blank, because the bundle needs `Object.hasOwn` (Chrome 93).

```bash
ANDBIBLE_EMU_WRITABLE_SYSTEM=1 scripts/andbible-emu.sh boot t9_api23
adb root && adb remount && adb shell rm -r /system/app/webview && adb shell 'stop; sleep 2; start'
until adb shell pm path android | grep -q package; do sleep 3; done
adb install -r webview-101.apk
```

Android 6's compiler has an x86-only bug: a float comparison with NaN counts as equal. A release (R8) build therefore
crashes on this AVD when the reading view opens ("The offset was read before being initialized"). Before installing a release
build, run `adb shell setprop dalvik.vm.dex2oat-filter interpret-only` (until the next reboot). Debug builds are not affected.

On API 28/29 a blank text with WebView 91 has the same cause (seen on API 23, not rechecked there): try 101.

In jailbee `ANDROID_AVD_HOME` is container-local (`~/.local/share/android-avd`), so every container
starts from a fresh AVD. AVDs used to live in the shared `~/.android`, where containers collided
("Another emulator instance is running") and old AVDs piled up on the host disk.

## Driving the emulator: `scripts/andbible-emu.sh`

Small helpers, all against the 5038 server:

| Subcommand | Purpose |
|------------|---------|
| `boot [avd]` / `kill` | boot detached (GPU mode and proxy as above) and wait for `sys.boot_completed`; refuses while any qemu runs / stop it and verify qemu is gone |
| `health` | emulator version, GPU mode, AVD and uptime, qemu threads and RSS, GPU buffers, last exit code |
| `install <apk>` | `adb install -r -d` |
| `wipe [pkg]` | `pm clear`, for a true first run |
| `push-module <zip> [pkg]` | push a Sword module zip (`mods.d/` + `modules/`) into the app's module dir |
| `start [pkg]`, `top` | force-stop and launch the launcher activity; show the resumed activity |
| `dump`, `texts`, `tap-text <regex>` | uiautomator XML; one line per node; tap the first matching node |
| `shot <name>` | screenshot to `.local/emu-verify/shots/<name>.png` |
| `crashes [pkg]`, `logmark` | FATAL/ANR lines since the last mark; clear logcat |

The default package is the debug build, `net.bible.android.activity.debug`. If the emulator
vanishes mid-session, `health` shows the exit code; boot it again and redo the current step, and
re-check pushed files (`push-module` runs `adb shell sync`, but a crash loses unflushed writes).
Note that `start` force-stops the app, so any in-app position is lost.

**Home-screen widgets: `place-widget`.** `scripts/andbible-emu.sh place-widget <content-desc-regex> [nth]`
long-presses an empty home-screen spot, opens the launcher's "Widgets" picker, expands the app's
section (`ANDBIBLE_WIDGET_APP`, default "Bible Study"), drags the `nth` entry whose content-description
matches to the home screen with `input draganddrop` and confirms a bind dialog. All five AndBible
entries share one label, so tell them apart by size: `'2 wide by 2 high'` entry 2 is the bookmark
widget, entry 1 the speak-text widget. It prints the new appwidget id and exits 0 only if
`dumpsys appwidget` lists a new id for the package. To clear all placed widgets:
`adb shell pm clear com.google.android.apps.nexuslauncher`.

**Local Nextcloud: `scripts/nextcloud-local.sh`.** `install|start|stop|status|selftest` for a throwaway
Nextcloud 35 (PHP built-in server, SQLite) from the pre-provisioned tarball in
`.local/emu-verify/nextcloud/`; admin `admin` / `andbible-test-pw`, data in `~/nextcloud-emu/`. The guest
reaches it at `http://10.0.2.2:8080`. `selftest` needs `"installed":true` from `status.php` and a 207 from
a DAV PROPFIND. Stop it and restore the guest `http_proxy` when you are done.

**Network.** In strict egress the guest reaches the network only through the container's proxy.
`boot` sets the guest's global proxy (`settings put global http_proxy`) to `$HTTPS_PROXY`
(`ANDBIBLE_EMU_PROXY` overrides it; empty disables) and checks that a tunnel works; `health` repeats
the check. Apps and the WebView then send `CONNECT host:443`, which the hostname allowlist accepts.
The emulator's own `-http-proxy` is not used: it tunnels every guest connection as
`CONNECT <ip>:443`, which a hostname allowlist rejects. For the same reason `boot` starts the
emulator with every `*_proxy` variable unset: the guest's default network is the netsim WiFi, and
`netsimd` (started by the emulator) takes an ambient `http_proxy` as its own `--http-proxy`. With it
set, every guest TCP connection over WiFi ends in "Connection refused", even to `10.0.2.2`, while the
cellular `eth0` path still works (verified on a fresh strict container, 2026-10-16).

## Hardware keys and secure screens: `key` and `emushot`

`scripts/andbible-emu.sh key <KEY_ names>` presses the named Linux input keys in order and releases
them in reverse with `sendevent` on the guest's "AT Translated Set 2 keyboard" device (needs `adb root`,
i.e. a userdebug image), so the app sees a real keyboard: `key KEY_A`, `key KEY_BACK`, `key KEY_SEARCH`,
`key KEY_LEFTALT KEY_O`. `adb emu event send EV_KEY:...` was tried first and does not reach the guest on
emulator 37.3.4 (E4a G2). Unlike `adb shell input keyevent` it goes through a real keyboard device.
Before classifying app behaviour, prove delivery with a harmless key (a letter into a focused search
field, read back). `key` leaves adbd running as root (it runs `adb root`); `adb unroot` undoes that.

`scripts/andbible-emu.sh emushot <name>` takes the screenshot on the emulator side
(`adb emu screenrecord screenshot`) and stores it like `shot`. It is meant for FLAG_SECURE (discrete)
screens, where `screencap` is black. It DOES bypass FLAG_SECURE on this emulator: its images show the
discrete content while `screencap` stays black. An `emushot` image is therefore not evidence that a
secure screen does not leak; it only shows what the app drew.

## Seeding a debuggable BibleView: `scripts/seed-emulator-webview-debug.sh`

```bash
scripts/seed-emulator-webview-debug.sh [--build] [--avd NAME] [--module FinRK]
```

Takes an empty environment to a debuggable BibleView in one idempotent command: AVD, then boot
detached, then install the debug APK (`--build` runs the slow Gradle assemble if no APK exists),
then seed a Sword module, restart the app and confirm the devtools socket exists.

The test Sword modules are not redistributable, so they are not in the repository. Place your own
copy at `.local/testmods.zip` (a ready `.sword` tree: `mods.d/` + `modules/`). `.local/` is
gitignored. Without a module the app shows no Bible text and there is nothing to debug.

The AVD is container-local, so a new container is seeded again (about a minute). The shared
`~/.android` keeps the debug signing key, so `adb install -r` of a new build still works.

## WebView DevTools from the shell: `scripts/webview-cdp.sh`

Chrome DevTools Protocol against the app's WebView on a phone or the emulator:

```bash
scripts/webview-cdp.sh <pkg> list                         # devtools targets
scripts/webview-cdp.sh <pkg> scripts [--filter S]         # bundled scripts
scripts/webview-cdp.sh <pkg> eval '<js>'                  # read/write live page state
scripts/webview-cdp.sh <pkg> tail [--seconds N] [--exceptions]
scripts/webview-cdp.sh <pkg> break eventbus.ts:61 [--eval '<js>'] [--seconds N] [--hold]
scripts/webview-cdp.sh <pkg> screenshot out.png           # the WebView only
```

Options: `--device <serial>`, `--socket <name>` (any devtools socket, e.g. Chrome's), `--seconds`.
Every mode exits by itself.

Which device: the script follows `ANDROID_ADB_SERVER_PORT`, so it agrees with the `adb` CLI.
Unset or 5037 is the phone; 5038 is the emulator. For the emulator either export 5038 or run the
script under `scripts/with-container-adb.sh`.

Why not `adb forward`: for a host-connected device the listener would open on the host, out of the
container's reach. `scripts/adb-localabstract-proxy.py` speaks the adb wire protocol itself and
binds the listener inside the container; `scripts/cdp.mjs` carries the session using Node's
built-in `WebSocket` (Node 21+), so no npm dependency is needed.

What it gives you over logcat:

- Attaching replays the page's whole console and exception backlog.
- Evaluation is two-way and the JS context persists between invocations.
- Breakpoints accept an original source path (`eventbus.ts:61`) because the Vite debug bundle
  ships inline sourcemaps.

Caveats: the bundle is minified, so locals in a paused frame have minified names and `--eval`
must use them. A breakpoint pause auto-resumes unless you pass `--hold`, which really freezes the
WebView on the device.

### Compose-hosted WebView: CSS `vh` resolves to 0

Symptom: a BibleView hosted in a Compose `AndroidView` renders modals or scroll areas empty or clipped, although
`window.innerHeight` and `document.documentElement.clientHeight` report the true size. Cause: Compose hands every hosted
view `WRAP_CONTENT` layout params; Chromium then forces zero layout height and `vh` units (and `calc()` using them, e.g.
`max-height: calc(100vh - ...)`, which clamps to `0px`) resolve to 0. Fix: give the WebView
`layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)` explicitly in the factory (`Modifier.fillMaxSize()` is not
enough). Diagnose with `scripts/webview-cdp.sh <pkg> eval` on a probe element with `height:100vh` (expect the viewport
height, not 0), or by logging `layoutParams` in `onMeasure` (`-2` = WRAP_CONTENT, `-1` = MATCH_PARENT). The fix lives in
`ComposeReadingViewHost`.
