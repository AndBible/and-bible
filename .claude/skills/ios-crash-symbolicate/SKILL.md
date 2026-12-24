---
name: ios-crash-symbolicate
description: >
  Use whenever an in-app AndBible iOS crash report, bug report or crash log has to be read: native frames such as
  `AndBible + 26314735`, `Platform: iOS app on Mac`, a `Build: 2026.MMDD.HHMMSS` line, a TestFlight or App Store crash,
  a Kotlin/Native stack without function names. Also when asked where the iOS dSYMs of a release are kept.
  Triggers: "symbolicate", "symbolikoi", "iOS crash", "iOS-kaatuminen", "dSYM", "AndBible + offset", "crash report
  from iOS", "pura iOS-kaatumisloki".
---

# Symbolicating an iOS crash report

Full background and troubleshooting: [docs/ios-crash-symbolication.md](../../../docs/ios-crash-symbolication.md).

```bash
scripts/retrace-ios-crash.sh report.txt            # dSYM looked up by the report's `Build:` line
scripts/retrace-ios-crash.sh --dsym dsym-<build>.tar.gz report.txt
```

- It prints the report with `[function (file:line)]` after every `AndBible + <offset>` frame (other images, e.g. UIKitCore,
  are already symbolicated by the platform).
- The dSYMs of every release build are kept forever as `.local/release/<versionCode>/ios/dsym-<build>.tar.gz`
  (`scripts/release/ios-build.sh`); `artifact.env` there has their UUIDs and SHA-256. No dSYM for the build: it was
  built before the retention (or the file was deleted); say so, do not guess offsets against another build.
- Needs `llvm-symbolizer` (`apt install llvm`, or `LLVM_SYMBOLIZER=...`; the Android Studio / NDK copy is found automatically).
- Never delete those tarballs (release skill, section 7).
