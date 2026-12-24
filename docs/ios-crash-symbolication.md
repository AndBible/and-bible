# Symbolicating iOS crash reports

The iOS counterpart of the Android R8 mapping retention ([r8-obfuscation.md](r8-obfuscation.md), `scripts/retrace-crash.sh`).
An in-app crash report of the iOS app (also "iOS app on Mac") prints the app's own frames as offsets into its binary:

```
Build: 2026.1218.075621
    at 2   AndBible + 26314735
```

The Kotlin/Native framework (`SharedUi`, linked **statically**) and the Swift host are one image, `AndBible`, so one
dSYM covers all of it. Other images in the report (UIKitCore, QuartzCore, ...) are already named by the platform.

## Retention (what the release flow keeps)

- `scripts/release/mac/archive.sh` (on the Mac) runs `scripts/release/mac/pack-dsyms.sh` right after the archive step, also
  on the `reuse` path and before any export or upload. It packs every dSYM of the xcarchive (`dSYMs/`) into
  `build/release/testflight-<build>/dsym-<build>.tar.gz` plus `dsym-<build>.uuids` (UUID, architecture, dSYM name). An
  archive without `AndBible.app.dSYM`, or an app dSYM without DWARF (other dSYMs without DWARF only warn), fails the build (`result=FAIL dsyms`, nothing uploaded).
- `scripts/release/ios-build.sh` copies both next to the build's `artifact.env`:
  `.local/release/<versionCode>/ios/dsym-<build>.tar.gz`, `dsym-<build>.uuids`, and records `DSYM`, `DSYM_SHA256` and
  `DSYM_UUIDS` (`name:arch:uuid,...`) in `artifact.env`. If the tarball cannot be brought home although the run passed, it
  prints an ERROR with the fetch command and exits 5.
- **Keep them forever**, like `android/mapping-<versionName>.txt`. Nothing deletes them: `mac-remote.sh cleanup` and prune
  only touch the Mac, and the release skill's cleanup rule for `.local/release/<versionCode>/` keeps `ios/dsym-*`.
  Size: about 28 MB per build (the app's dSYM is ~125 MB unpacked).
- App Store Connect also receives the symbols (`uploadSymbols` in the export options), which serves Apple's own crash
  reports (Xcode Organizer); the in-app reports of this project need the local copy.
- The dSYMs of 48 builds from before this retention (2026-11-03 to 2026-12-21, 6.0.1294 = build 2026.1218.075621 included)
  were recovered from old xcarchives on the Mac on 2026-12-24: `.local/ios-dsyms/dsym-<build>.tar.gz`, which the script
  searches first. They are the only copies: never delete them. A build missing from both places cannot be symbolicated; a
  rebuild of the same commit is **not** the same binary (different UUID, other offsets).

## Symbolicating a report

```bash
scripts/retrace-ios-crash.sh report.txt                          # dSYM found by the report's "Build:" line
scripts/retrace-ios-crash.sh --dsym dsym-<build>.tar.gz report.txt   # or a directory, an AndBible.app.dSYM, a DWARF file
```

It looks in `$ANDBIBLE_DSYMS_DIR` (default `.local/ios-dsyms`) and `.local/release/*/ios/` for `dsym-<build>.tar.gz`, warns when
the report's `Version:` differs from the `artifact.env` next to it, and prints the report with
`[function (file:line)]` appended to each `AndBible + <offset>` frame. Kotlin functions appear as `kfun:<package>.<Class>#<method>(...)`
with the library source path (kotlinx.coroutines, Compose, stdlib) or ours; Swift as mangled `$s6iosApp...` names; inlined
frames are joined with `<-`. `main (iOSApp.swift)` is the app start. Line `:0:0` means the function is known but the
compiler recorded no line for that address (typical of Kotlin synthetic bridges).

How it works (`scripts/ios_symbolicate.py`): the offset is relative to the image base, i.e. the load address of the Mach-O
header, which is the dSYM's `__TEXT` segment `vmaddr` (0x100000000 for the app); the tool reads that from the Mach-O header,
adds it to the offset, subtracts one (frames are return addresses, like `atos`) and asks `llvm-symbolizer` for the
function and line. The `UUID` printed on stderr is the dSYM's; `dwarfdump --uuid` of the user's binary must match it.

Needs `llvm-symbolizer`: `apt install llvm` (any version), or set `LLVM_SYMBOLIZER`; the copy in Android Studio's
`plugins/android-ndk/.../lldb/bin` and the NDK are found automatically. On a Mac, `atos -o AndBible.app.dSYM/Contents/Resources/DWARF/AndBible -arch arm64 -l 0x100000000 <0x100000000+offset-1>` is the Mac-side equivalent (not exercised here).

## Why the dSYM has Kotlin symbols (checked 2026-12-21)

An unsigned Release archive of the app (the `archive.sh` xcodebuild line) produces `dSYMs/AndBible.app.dSYM` (125 MB,
~447 000 symbols) with `DEBUG_INFORMATION_FORMAT=dwarf-with-dsym` (Xcode's Release default) and **no** change to the Kotlin
build: the K/N Release framework already carries light debug info (function names and file:line, including inlined
frames). The archive has no separate dSYM for `SharedUi`, because the framework is static. The widget extension has its own
(`AndBibleWidgets.appex.dSYM`). The end-to-end proof (synthetic report from `nm` addresses of that archive's binary) is in
`docs/superpowers/status/` (ios-dsym-retention).

## Tests

`bash scripts/release/tests/test-mac-archive.sh`, `bash scripts/release/tests/test-ios-build.sh`,
`bash scripts/tests/retrace-ios-crash-test.sh`, `python3 -m unittest scripts/tests/test_ios_symbolicate.py` (the last one runs a
real arm64 dSYM fixture, `scripts/tests/fixtures/ios-dsym/`, through llvm-symbolizer when installed).
