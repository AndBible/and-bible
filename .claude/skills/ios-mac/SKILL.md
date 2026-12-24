---
name: ios-mac
description: >
  Use when AndBible iOS work needs real macOS: iosSimulatorArm64Test runs (kotlin-sword, kdom, sharedCore,
  sharedData, sharedLogic), linking the iOS framework, xcodebuild / XCUITest runs of iosApp,
  simulator screenshots, an iOS app crash, hang or blank WebView, Swift compilation, or any
  "verify on iOS" step that would otherwise wait for the macOS CI (`ios.yml`, `kotlin-sword-ios-tests`).
  Triggers: "aja iOS-testit", "testaa simulaattorilla", "aja macilla", "run the iOS tests",
  "check it on the simulator", "iOS runtime verification".
---

# iOS builds and tests on the remote Mac

A Mac reachable over SSH replaces the macOS CI for iOS verification: the working tree is rsynced
there (uncommitted changes included) and Gradle / xcodebuild run on it. One round takes minutes,
needs no push, and the results come back into the container. Do not wait for a CI run to verify
iOS work; CI still runs on pushes to `ios`, as a late extra signal only.

Plan work so most of it is verifiable on Linux (`jvmTest`, Robolectric, `linuxX64Test`, iOS compiles) or the Android
emulator, and batch the Mac-only steps (XCUITest, simulator walks, Native iOS tests, framework link): Mac runs are slow,
serialised by one lock and depend on the host ssh relay.

Everything goes through `scripts/mac-remote.sh` (`--help`-style usage at its top). Setup and the
Mac's configuration: `docs/ios-remote-mac.md`.

## Before the first call

`scripts/mac-remote.sh check`. If it says "no ssh config", the key is not mounted: ask the user
to run `jailbee mount mac-ssh <container>` on the host, and wait. A connection
`Connection closed by 127.0.0.1 port 2224` means the host's relay to the Mac is down or the
`mac-ssh` host port is not forwarded (`jailbee apply` on the host); check `ss -ltnp | grep 2224` here
and ask the user to check the relay service. A timeout on a direct address means the Mac's address
is missing from egress: ask for `jailbee net egress add <mac-ip>:22 --repo`. Never look for the key elsewhere.

## Quick reference

| Goal | Command | Measured |
|------|---------|-----------|
| CI `kotlin-sword-ios-tests` job (Native tests on the simulator) | `native-tests` | seconds if nothing changed; 3 min for the four small modules; +4 min when kotlin-sword recompiles |
| Only some modules | `native-tests kotlin-sword sharedCore` | |
| A real rerun on an unchanged tree (not `UP-TO-DATE`) | `native-tests --force sharedLogic sharedUi` | test-scoped rerun; compilation stays incremental |
| A whole checkpoint under one lock and one sync | `batch link native-tests "xcode-test iphone" "xcode-test ipad"` | stops at the first red step |
| Survey: every step runs even after a red (one UI class per step) | `batch --keep-going "xcode-test iphone -only-testing:iosAppUITests/A" "xcode-test iphone -only-testing:iosAppUITests/B"` | exit and marker name the first red; a lost session or a failed `link`/`gradle` step still stops it |
| What is running / who holds the Mac | `check` | seconds |
| Stop my own forgotten or hung run | `cancel` | seconds |
| UI smoke set (every Mac round that touches the app) | `xcode-test iphone --smoke` (and `ipad`) | see `iosApp/iosAppUITests/smoke-tests.txt`; target under 10 min per device |
| Full UI suite (batch ends only) | `MAC_TIMEOUT=5400 xcode-test iphone --parallel 2` (and `ipad`) | about 35 min of testing on iPhone with 2 clones (106 min serial, 2026-11-04) |
| CI `ios` job (bibleview-js, xcodegen, XCUITests, screenshots) | `xcode-test iphone --smoke` | CI runs the unit tests plus the smoke set |
| One UI test | `xcode-test iphone -only-testing:iosAppUITests/PocUITests/testEdgeSwipeBack` | |
| Release configuration, fresh install (`org.andbible.ios` uninstalled first; Release ignores debug launch args) | `xcode-test iphone --release -only-testing:iosAppUITests/OnboardingUITests/testFreshInstallOnboardingOpensReading` | ~15 min cold (Release K/N link), ~2 min warm |
| iPad screenshots (as CI) | `xcode-test ipad -only-testing:iosAppUITests/PocUITests/testScreenshotsAllScenarios` | |
| Any Gradle task | `gradle :sharedUi:linkDebugFrameworkIosSimulatorArm64` | |
| Build, install and launch the app by hand | `xcode-build iphone`, then `sim shot <name>` | 20 s warm |
| Any command in the remote tree (synced first; `run --no-sync` keeps the Mac tree as it is) | `run '<command>'` | |

**UI test tiers (issue #3949).** The smoke set is the default UI check of a Mac round; the full set (no `--smoke`) is a
batch-end gate. `--parallel N` (2 is the tested value on the 16 GiB Mac) runs the classes in N simulator clones and appends
each clone's app log to `app-<device>.log`. Before every `xcode-test` the script prepares the simulator's local Files storage
(`iosApp/scripts/prepare-ui-test-files.sh`: removes earlier runs' export folders, seeds `H2 Fixtures` and `H2 Backup`; the
KJV fixture is packaged from `~/.sword` into `tmp/h2-files/h2-kjv.zip` on sync), so a fresh or cleaned simulator needs no
hand seeding. The app log no longer carries XCTest's own `com.apple.dt.xctest` chatter (`MAC_APP_LOG_XCTEST=1` keeps it). In
parallel mode xcodebuild prints no per-test failure messages: read them from the attachments (`tree-<failure>` names) or the
`.xcresult`.

Results land in `.local/mac/<container>/`: `native-tests/<module>/test-results/…/*.xml`,
`xcode/xcodebuild-<device>.log`, `xcode/app-<device>.log` (the app's unified log during the run),
`xcode/screenshots-<device>/<Test>/<name>.png` (read them with the Read tool), `shots/`, `crashes/`.
The `xcode/…` and `native-tests/<module>` paths are links to the **latest** run; every run keeps its own
Xcode evidence in `runs/<run-id>/xcode/step<N>-<device>/` and Native XML/HTML/status in
`runs/<run-id>/native-tests/step<N>/<module>/`. A later run never overwrites them, but retention still
keeps only the newest 20 run directories (`MAC_KEEP_RUNS`). Preserve durable verification evidence in the status note.

Every lock-taking call also writes a run record `runs/<run-id>/`: `meta` (command, local pid, token),
`output.log` (everything the call printed, including a `heartbeat` line every 2 minutes while a step
runs, with the idle time of the newest remote log), `steps` and, when the call ends (also on timeout,
failure, SIGTERM/INT/HUP), `exit` (code, reason, end time, failing step). No `exit` file and a dead pid
means the call was killed hard (`check` calls that LOST).

## Queue control

`scripts/mac-remote.sh queue` lists all waiting tickets in admission order. Only the orchestrator
may control tickets in its own group (its children inherit `JAILBEE_ORCHESTRATOR`):

```bash
scripts/mac-remote.sh queue priority <ticket> 10  # higher first, FIFO within equal priority
scripts/mac-remote.sh queue reserve 120          # prints a reservation ticket; expires in 120 seconds
scripts/mac-remote.sh queue release <ticket>     # pass the printed reservation ticket
```

Reservations expire 1-3600 seconds after creation and never interrupt the current holder. Dead or
cancelled waiters are removed. Controls are cooperative shared-account safeguards, not authentication.
Never use `unlock` to jump the queue; wait normally or have the orchestrator adjust its own entries.

## Shared tree and compatibility

New clients use `~/work/shared/and-bible` by default: build outputs and DerivedData stay warm when
another container syncs its sources. `MAC_OWN_TREE=1 scripts/mac-remote.sh ...` opts into a private tree.
Standalone `sync` also takes the execution lock. Keep old scripts on their default private paths;
never configure an old client with `MAC_WORKDIR=work/shared` (its standalone sync is unlocked).
New and old clients respect the same `~/work/.build-lock`, but FIFO fairness applies only among new
queued clients; old clients can still overtake them.

`run --no-sync`, `batch --no-sync` and shared `fetch` require this client's last completed sync owner;
resync after another client hands the tree over. Native evidence lives under
`runs/<id>/native-tests/step<N>/<module>`; latest links are conveniences, not another run's proof.
`run` captures only newly created/changed release/shots artifacts before releasing the lock.
`reset-tree` explicitly clears selected-tree build/.gradle/.kotlin/node_modules caches under the lock;
use it only for broken state. Safe custom workdirs are `work/<name>`; nested/symlink aliases and custom
Gradle user homes fail closed.

`MAC_SLOTS` is 1; larger values fail closed while legacy clients exist. Parallelism requires retiring
old clients, separate warm trees, explicit per-run simulator UDIDs for all operations (including
shutdown), and a measured memory budget on the 16 GiB Mac (Release's compiler alone has an 8 GiB heap).
Do not attempt concurrent light jobs by bypassing the lock.

## Running

- Steps longer than a few minutes (`native-tests`, `xcode-test`, `xcode-build`, cold Gradle): Bash
  `run_in_background: true` with output redirected to a file, then wait for the completion
  notification. Do not poll, do not sleep. Shorter steps: foreground with `timeout: 600000`.
- **Several containers share the Mac.** One Mac-wide lock (`~/work/.build-lock`) lets only one heavy
  step run at a time (16 GiB RAM, shared with the owner's session). `gradle`, `native-tests`,
  `xcode-test`, `xcode-build`, `run` and the simulator-driving `sim boot|shot|launch|shutdown` take
  it; new-client `sync` and shared-tree `fetch` also take it for coherent source/result ownership.
  `check` and read-only `sim list|log|sample|crashes` do not. A call that finds the lock
  taken waits, printing the holder every 5 minutes (`MAC_LOCK_WAIT`, default 90 min). Waiting
  behind another container's run is normal: do not `unlock`, do not retry in a loop. When the wait
  message says "held by this container: probably a forgotten run of yours (local pid N)", the holder
  is your own old run: `check` shows it, `cancel` stops it and frees the lock.
- **Chain steps with `batch`, never with `;` or several separate calls.** `batch <step>...` takes the
  lock once, syncs once, runs the steps in order and stops at the first failing step; nobody can
  slip in between two steps and a red step cannot start the next one. Each step is one quoted
  argument: `batch link native-tests "xcode-test iphone -only-testing:iosAppUITests/X" "xcode-test ipad"`
  (`link` = Gradle `:sharedUi:linkDebugFrameworkIosSimulatorArm64`; steps are split on whitespace, no
  inner quoting). The exit code is the failing step's; the output ends with a per-step result list.
- **No dead-lock waits.** The lock records its owner (token, container, pid, process start time). A waiter
  breaks the lock by itself when the holder process is gone (killed, Mac rebooted, pid reused by
  another process); only one waiter wins the break. A holder (or waiter) whose container side
  disappears cleanly (ssh connection closed: local job terminated, session ended) is stopped on the Mac by a
  watchdog within ~10 s (`check` shows its last lines). If the connection merely goes silent (network
  down, or the local script SIGKILLed so its ssh child lingers), the Mac frees the lock by itself after
  `MAC_IDLE_MAX` seconds (default 1800) without the next step or the end of the session, and the
  step's own timeout covers a running step; `cancel` is the fast way for your own run. Only the owner token releases a
  lock, so a finished run never frees another run's lock. Therefore: a waiting Mac call belongs to the
  controller, in the background; a subagent never starts one (it cannot wait that long). `unlock` is
  only for a case `check` shows as stuck (a holder that is alive but wedged for another container);
  for your own runs use `cancel`.
- **`check` and `cancel`.** `check` lists this container's last 5 runs (running with elapsed time and
  `output.log` idle time and the last heartbeat, exited with code and reason, or LOST), then the Mac:
  lock holder with its age and "holder is THIS container (local pid N, run R)" when it is yours, and the
  idle time of the remote `build/*.log` files. `cancel [run-id]` kills this container's running
  mac-remote process trees by pid (never `pkill -f`) and releases the Mac lock only if its owner token
  belongs to those runs (it waits for the Mac-side session to end, then kills it). Run `check` before starting a new Mac run when an earlier one may be alive.
- Between two separate calls another container may use the simulator (e.g. between `xcode-build`
  and `sim shot`). If a screenshot shows something unexpected, repeat the pair.
- **Overlap the container and the Mac: they are different machines.** Mac runs do not count against
  the container's one-Gradle-run rule. The working tree is copied to the Mac when the call starts
  (after the lock is acquired, so a run that waited behind another container still runs the tree as it
  was when it actually started), so the usual pattern is: start the Mac round in the background, then run
  the container gate (verify, jvmTest, assemble) in the foreground at the same time, and read both
  results. Editing files after the call printed `synced` does not affect that Mac run; edits made while
  it waits for the lock are included. `run` syncs too; `run --no-sync` (and `batch --no-sync`) run in the
  Mac tree as it is only while this client still owns the last completed sync. After another client's
  source handoff, resync instead of inspecting their results as yours.
- Mac runs enable the local Gradle build cache, including Gradle invoked inside Xcode. Test task
  outputs are excluded: tests must not be restored `FROM-CACHE`. Compilation may be cached.
  Count results from the fetched XML (classes, tests, failures, skipped), not from
  "BUILD SUCCESSFUL": a filter matching nothing is green too. A test task reported `UP-TO-DATE` did
  not run: its inputs equal an earlier run's, whose XML you are reading. That is a valid result for
  an unchanged module; to force a real rerun (e.g. "three consecutive runs" for a flake check) use
  `native-tests --force <modules>`, which reruns selected tests without rerunning compilation. Do not use the
  plain `gradle` step for `iosSimulatorArm64Test` tasks: it boots no simulator (sharedCore/sharedUi
  tests crash with SIGTRAP) and the script warns about it.
- `xcode-test` exports only the screenshots the tests attach themselves (mostly
  `testScreenshotsAllScenarios`); a single other test yields none. For visual proof of a state use
  `xcode-build iphone` (it waits for the launch to settle) and then `sim shot <name>`.
- The repo lives only in the container. The Mac gets a plain working tree (no `.git`; a one-commit
  stub repo satisfies `:app`'s `git describe`) and a stub Android SDK in `local.properties`. Keep it
  that way: no git operations on the Mac, no commits needed before a run. When a status line must
  name what was tested, commit first and record the container's hash.

## Debugging on the simulator

| Symptom | Do |
|---------|----|
| App crashed | `sim crashes` → `.local/mac/<container>/crashes/*.ips` (crashed thread, Kotlin/Native frames) |
| App hangs or spins | `sim sample` (5 s stack sample of AndBibleDev; main thread first) |
| What did the app log | `sim log [minutes]`; during XCUITest runs `xcode/app-<device>.log` |
| See the screen now | `sim shot <name>` |
| Reproduce by hand | `xcode-build iphone` (installs + launches), `sim launch`, `sim shot`, `sim log 2` |
| Screenshot or launch on a specific device (two simulators booted, `sim shot` shows the wrong home screen, `sim launch` says "failed to open") | `xcode-build` prints the UDID it used; then `run "xcrun simctl launch <UDID> org.andbible.ios.dev; sleep 12; xcrun simctl io <UDID> screenshot build/shots/x.png"` and `fetch build/shots/x.png` |
| Need something else (lldb, defaults, simctl) | `run '<command>'`, e.g. `run 'xcrun simctl get_app_container booted org.andbible.ios.dev data'` |

A framework link that fails only on the Mac with an `ObjCExportMapper` `AssertionError` after new public `:sharedUi` API:
see `references/runtime-traps.md` ("Kotlin/Native and ObjC export"; hide the declarations with `@HiddenFromObjC`).

A Native-only failure in kdom reproduces faster in the container (`:kdom:linuxX64Test`); everything
using Foundation/UIKit needs the Mac.

## Writing and reading UI tests

`references/xcuitest-traps.md`: launch arguments that stop state leaking between classes
(`-task6ResetCrashState`, `-standardTestFixture`, `-openDocument KJV`, `-resetDatabases`), night-mode and
discrete-alert conventions, the first-run flow, runtime-independent assertions, reading a fetched `.xcresult`
on Linux, the https E2E sync fixture (`scripts/e2e-sync-fixture.sh run|reset`), and why a Release "fresh
install" on a Mac is a legacy-data migration (`MAC_RELEASE_KEEP_INSTALL=1`). A new test class belongs in a
full-suite run before it counts as green.

`references/runtime-traps.md`: iOS and Mac runtime traps (empty bands and floating sheets in the Designed-for-iPad Mac app,
Kotlin/Native ObjC export and runtime class names, WKWebView page background, checklist for merging parallel iOS stream
branches).

## Mac facts that differ from CI

- Xcode 27.2 (App Store, `/Applications/Xcode.app`, since 2026-12-12) with the iOS 27.2 and 26.5 runtimes
  (CI: Xcode 26.0.1 on macos-15; Xcode 27 only on the `xcode-27` runner label, #4316). `iPhone 16` is created on
  first use; iPads use `iPad Air 11-inch (M4)` (Xcode 26.6 has no M2 type).
- XCUITests run over SSH without a GUI session or Automation Mode.
- 16 GiB RAM shared with the owner's own session: Gradle peaks at ~4.6 GB during the framework link.
  `check` and each lock acquisition print the free memory. Runs of all containers reuse one warm
  Gradle daemon while `gradle.properties` (JVM args) is the same, so `check` should show 1; after the last Mac step of a session: `cleanup` (see "Clean up after use"; it takes the lock, so it never cuts another
  container's run short; the next run boots the simulator again).
- Known red on the Mac exactly as on CI: `KeychainSelfTests` -34018 (simulator app unsigned; status
  backlog item), not a setup problem. The host app is ad-hoc signed for the simulator in `iosApp/project.yml`
  (test targets without an Info.plist must stay unsigned); Kotlin/Native test binaries have no keychain at
  all and must use an in-memory `SecretStore`. Keychain item-not-found (-25300) must return null, never throw.
- Never install software or change settings on the Mac yourself; the build user is not an admin.
  Missing tool: tell the user what to install (`docs/ios-remote-mac.md`).

## Clean up after use

The Mac (16 GiB RAM, a nearly full disk) is cleaned like `.local/`: whatever a session used is released when it ends.

- `gradle`, `native-tests`, `xcode-*`, `run` and `batch` shut down all simulators at the end of their locked session, success or
  failure, and print a line saying which (opt out: `MAC_KEEP_SIM=1` or `--keep-sim`).
- `sim boot|shot|launch|log` keep the simulator booted for the call sequence; end it with `sim shutdown`.
- **Every Mac session ends with `scripts/mac-remote.sh cleanup`; a child runs it before `done`.** It shuts down simulators
  under the execution lock and prints memory/disk. In the shared tree, it preserves warm compilation outputs,
  node_modules and daemons; it removes only successfully captured scratch whose receipt, source owner and content still
  match this client. Foreign/changed scratch and shared-tree processes are report-only. `--derived-data` explicitly drops
  tree-local `build/dd-*`, not Xcode's global ModuleCache/SDKStatCaches. In a private tree it retains the existing cleanup:
  own leftovers killed, old release archives pruned (newest kept), shots removed and optional own DerivedData removed.
- `check` shows leftovers and the disk report (every tree's size and last modification; a warning above 85 % full).
- Above 85 % full: do not delete anything yourself. `prune --trees <names>` / `--older-than <days>` / `--sims` is a dry run (it
  lists what would go, with sizes) and `--yes` deletes other containers' trees: only the orchestrator runs it, with names the
  maintainer gave. A child never uses `--yes`.

## Long runs: how the controller waits

A UI class takes 1-25 minutes, a multi-class batch can take over an hour. Waiting badly costs more than the run.

- Start the run as the background command itself (`run_in_background`); the harness notifies on exit. Never
  wrap it in a poll loop, and never `pgrep -f`/`pkill -f` a text that occurs in your own command line (the
  waiter matches itself and hangs forever; `pkill -f` kills your own shell, exit 144).
- **`run` is a bounded, synced step, not a raw shell.** `run <command>` syncs the tree with `--delete` first
  (use `run --no-sync` to keep the Mac tree as it is), is limited by `MAC_TIMEOUT` (default 3000 s; a long
  script such as the I3b `run-on-mac.sh generate` flow may need e.g. `MAC_TIMEOUT=7200`), and runs the
  command with `bash -c` in the tree, so the script's helper functions (`sim_boot`, `sim_udid`) are not
  available in it. On timeout the whole process group of the command is killed (exit 142).
- Every remote step has a built-in wall-clock limit (`MAC_TIMEOUT`: 2400 s for `xcode-test`, 3000 s for the
  rest, per step; a step-level watchdog kills everything the step started, including npm/xcodegen/simulator
  boot, `MAC_STEP_MARGIN` = 600 s after that). A stuck step ends by itself, the exit code is 142 and the run's `exit` marker says
  `timeout`; a `batch` then stops there. For a full UI suite pass `MAC_TIMEOUT=5400` (with `--parallel 2`, about 35 min of testing).
- Prompt-cache TTL is one hour. If a wait will exceed ~55 minutes, schedule a wake-up no later than minute 55
  (`CronCreate` / `ScheduleWakeup`) so the session never goes cold on a long wait, and use it to check
  `check`, the log's mtime and the result.
- Check on every long job at least every 30 minutes with `scripts/mac-remote.sh check` (state, elapsed,
  `output.log` idle time, last heartbeat, remote log idle time), even when a notification is expected: a run
  whose remote logs have been idle for 30 minutes is suspect, not "still running". If it is hung,
  `cancel` it; do not wait for the timeout.
- Before starting a new Mac run, `check` for an old run of your own (`RUNNING`, or the lock held by
  "THIS container"); `cancel` it first instead of queueing behind it.
