#!/usr/bin/env bash
# Overnight Google Play sweep: captures every pending (target, language, shots), checks and frames them.
#   scripts/store-shots/sweep-android.sh [--langs a,b | --tier 1|2|all] [--targets play-phone,play-seven,play-ten]
#       [--shots id,id] [--force] [--until HH:MM] [--apk <apk>]
# Target-major: boots one AVD, runs every pending language on it, then the next AVD (android-capture.sh boots only
# when the running AVD differs). Per language: prepare-lang.sh + capture (android-capture.sh), check-shots, frame.
# Stops between languages at --until (Helsinki time) or when .local/store-shots/STOP exists. Resumes from RunState
# (a recorded shot is never captured again; a recorded shot with a failed check only with --force).
# Always ends with the emulator killed. Needs the APK (./gradlew assembleStandardGithubDebug) and, for a language,
# its demo content and modules (prepare-lang.sh).
set -uo pipefail
langs="" tier="all" targets="" only="" force=() until="" apk=()
while [ $# -gt 0 ]; do case "$1" in
    --langs) langs="$2"; shift 2 ;;
    --tier) tier="$2"; shift 2 ;;
    --targets) targets="$2"; shift 2 ;;
    --shots) only="$2"; shift 2 ;;
    --force) force=(--force); shift ;;
    --until) until="$2"; shift 2 ;;
    --apk) apk=(--apk "$2"); shift 2 ;;
    *) echo "unknown arg $1" >&2; exit 2 ;;
esac; done
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
work="${STORE_SHOTS_WORK:-$repo/.local/store-shots}"
mkdir -p "$work"
trap '"$repo/scripts/andbible-emu.sh" kill >/dev/null 2>&1 || true' EXIT
deadline=""
[ -n "$until" ] && { deadline=$("$here/run.sh" sweep-deadline --until "$until") || exit 2; }
plan_args=(--platform android --tier "$tier" "${force[@]}")
[ -n "$langs" ] && plan_args+=(--langs "$langs")
[ -n "$targets" ] && plan_args+=(--targets "$targets")
[ -n "$only" ] && plan_args+=(--shots "$only")
plan=$("$here/run.sh" sweep-plan "${plan_args[@]}") || exit 1
[ -n "$plan" ] || { echo "sweep-android: nothing pending"; exit 0; }
log="$work/sweep-android.log"
echo "sweep-android: $(printf '%s\n' "$plan" | wc -l) batches, log $log"
rc_all=0
while IFS=$'\t' read -r target lang shots <&3; do
    if [ -e "$work/STOP" ] || { [ -n "$deadline" ] && [ "$(date +%s)" -ge "$deadline" ]; }; then
        echo "sweep-android: stopping before $target $lang (until/STOP); resume by running again"; break
    fi
    echo "== $target $lang ($shots)" | tee -a "$log"
    "$here/android-capture.sh" --target "$target" --lang "$lang" --shots "$shots" "${apk[@]}" >>"$log" 2>&1 \
        || { echo "capture incomplete: $target $lang" | tee -a "$log"; rc_all=1; }
    "$here/run.sh" check-shots --lang "$lang" --target "$target" 2>&1 | tail -n 20 | tee -a "$log"
    "$here/run.sh" frame --lang "$lang" --platform android >>"$log" 2>&1 || { echo "frame failed: $lang" | tee -a "$log"; rc_all=1; }
done 3<<<"$plan"   # fd 3: the commands inside must not eat the plan from stdin
"$here/run.sh" status --all | tail -n 4
exit "$rc_all"
