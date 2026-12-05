# Task 6 report: release-stores.sh and Make targets

Status: DONE.
Files: scripts/release/release-stores.sh, scripts/release/tests/test-release-stores.sh, Makefile (release-promote,
release-publish, release-status, .PHONY).
Tests: test-release-stores.sh 11/11 (red first: 10 failed with no script); test-release-internal.sh 33/33 unchanged.
bash -n clean; shellcheck not installed.

Decisions / concerns
- Screenshot validator: scripts/store-shots has only per-image storeshots.validate (no set-level entry point), so the
  script counts PNGs per device folder of every locale (android phone/seven-inch/ten-inch min 2; ios
  iphone-6.9/iphone-6.5/ipad-13 min 1). Size/RGB checks are not done. SHOTS_DIR overrides store-screenshots.
- Publish needs to know about a partial rollout; the API is not asked. A production promote records its fraction in
  .local/release/<vc>/promote-production/android.rollout; publish raises the rollout only if that file says < 1.0,
  otherwise it prints the "click Publish in Play Console now" line. In a fresh container with a partial rollout and no
  marker, publish prints the Publish step instead (hint, not enforced).
- Held-launch confirmation applies to `publish` with platform both and PLAY_MANAGED_PUBLISHING=on; tty prompt, else
  PLAY_APPROVED=yes; checked in preflight, before decrypt.
- --hold with --rollout is refused (hold sends completed). --hold needs PLAY_MANAGED_PUBLISHING=on only if android is wanted.
- The "HEAD has internal-<n> tag" check from spec 7.2 is deliberately absent (spec 6.4: tags are hints; the store decides:
  android checks the source track, iOS needs a processed build). Source track check passes if the target track already holds it.
- iOS beta uses fastlane/metadata/ios/en-US/release_notes.txt as --whats-new (IOS_WHATS_NEW overrides); it is not checked by
  the orchestrator (asc.sh does). Android promote passes --notes-dir fastlane/metadata/android, plus --with-listing for
  production unless --screenshots keep. These paths were my choice.
- Status writes only logs under .local/release/<vc>/status/. publish skips decrypt (and bundle check) when only Android
  without partial rollout is wanted. ASC_HOSTS marked "adjust after S1".
- Dry run: preflight, then prints the plan; no decrypt, no helper calls.
