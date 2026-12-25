#!/usr/bin/env bash
# Fail when Android code calls an API newer than minSdk (23) without a version check: Android lint limited to NewApi and
# InlinedApi, for :app and the Android code of the shared modules (#4354: such a call crashed every start on Android 6).
#
#   scripts/check-api-level.sh [extra Gradle arguments]
#
# Exit 0: no findings. Exit 1: findings (printed), a failed build, or a shared module that lint did not analyse.
# There is no baseline on purpose. Fix a finding with a version check that lint can follow, or @RequiresApi on a function
# whose callers check; use @Suppress("NewApi") only on the smallest scope, with the reason beside it.
# Pure JVM code (kotlin-sword, kdom, third-party libraries) is not covered: scripts/check-dex-api-level.py checks that in
# the R8 output of a release build (./gradlew :app:checkDexApiLevelStandardGithubRelease).
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

report=app/build/reports/lint-results-standardGithubDebug.txt
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
rm -f "$report"

./gradlew --console=plain -PapiLevelLint :app:lintStandardGithubDebug "$@" >"$log" 2>&1
status=$?

if [ $status -ne 0 ]; then
    if [ -f "$report" ] && grep -qE ': Error: .*\[(NewApi|InlinedApi)\]' "$report"; then
        grep -E ': Error: ' "$report" | sed "s#^$PWD/##"
        echo "check-api-level: FAILED, calls newer than minSdk (details: $report)" >&2
    else
        tail -40 "$log"
        echo "check-api-level: FAILED, the build did not finish" >&2
    fi
    exit 1
fi

# A module without its own lint task is skipped silently, so check that each one was analysed (UP-TO-DATE and FROM-CACHE
# count: the result is of the same inputs).
analysed() {
    grep -qE "^> Task $1( UP-TO-DATE| FROM-CACHE)?\$" "$log" && return
    echo "check-api-level: FAILED, lint did not run $1" >&2
    exit 1
}
[ -f "$report" ] || { echo "check-api-level: FAILED, no report at $report" >&2; exit 1; }
builds="$(grep -l 'android.kotlinMultiplatformLibrary' */build.gradle.kts)"
[ -n "$builds" ] || { echo "check-api-level: FAILED, found no shared Android modules" >&2; exit 1; }
for build in $builds; do analysed ":${build%%/*}:lintAnalyzeAndroidMain"; done
analysed ":app:lintAnalyzeStandardGithubDebug"
echo "check-api-level: OK, no NewApi/InlinedApi findings"
