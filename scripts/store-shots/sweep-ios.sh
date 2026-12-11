#!/usr/bin/env bash
# App Store sweep on the shared Mac (ios-mac skill rules; ask the maintainer before a run, they say when it is free).
#   scripts/store-shots/sweep-ios.sh [--langs a,b] [--devices iphone,ipad] [--shots id,id] [--force] [--until HH:MM]
# One Mac session per batch of at most 4 languages; ends every session with `mac-remote.sh cleanup` (trap), also on
# failure. Stops between languages at --until (Helsinki time) or when .local/store-shots/STOP exists (the maintainer
# wants the Mac back): finishes the current language, cleans up, and the next run resumes from RunState.
# Per language and device: ios-capture.sh (build, seed, XCUITest, raws), check-shots, frame.
set -uo pipefail
langs="" devices="iphone,ipad" only="" force=() until=""
while [ $# -gt 0 ]; do case "$1" in
    --langs) langs="$2"; shift 2 ;;
    --devices) devices="$2"; shift 2 ;;
    --shots) only="$2"; shift 2 ;;
    --force) force=(--force); shift ;;
    --until) until="$2"; shift 2 ;;
    *) echo "unknown arg $1" >&2; exit 2 ;;
esac; done
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
work="${STORE_SHOTS_WORK:-$repo/.local/store-shots}"
mkdir -p "$work"
deadline=""
[ -n "$until" ] && { deadline=$("$here/run.sh" sweep-deadline --until "$until") || exit 2; }
targets=""
case ",$devices," in *,iphone,*) targets="ios-iphone-69" ;; esac
case ",$devices," in *,ipad,*) targets="${targets:+$targets,}ios-ipad-13" ;; esac
plan_args=(--platform ios --targets "$targets" "${force[@]}")
[ -n "$langs" ] && plan_args+=(--langs "$langs")
[ -n "$only" ] && plan_args+=(--shots "$only")
plan=$("$here/run.sh" sweep-plan "${plan_args[@]}") || exit 1
[ -n "$plan" ] || { echo "sweep-ios: nothing pending"; exit 0; }
# From here on a Mac session may start: always end it with a cleanup (also on failure).
trap '"$repo/scripts/mac-remote.sh" cleanup >/dev/null 2>&1 || true' EXIT
log="$work/sweep-ios.log"
rc_all=0
stopped=0
# Group by language (a language's devices run together), sessions of at most 4 languages.
mapfile -t order < <(printf '%s\n' "$plan" | cut -f2 | awk '!seen[$0]++')
count=0
for lang in "${order[@]}"; do
    if [ -e "$work/STOP" ] || { [ -n "$deadline" ] && [ "$(date +%s)" -ge "$deadline" ]; }; then
        echo "sweep-ios: stopping before $lang (until/STOP); run again to resume"; stopped=1; break
    fi
    count=$((count + 1))
    if [ $((count % 4)) -eq 1 ] && [ "$count" -gt 1 ]; then "$repo/scripts/mac-remote.sh" cleanup >/dev/null 2>&1 || true; fi
    while IFS=$'\t' read -r target l shots <&3; do
        [ "$l" = "$lang" ] || continue
        device=iphone; [ "$target" = ios-ipad-13 ] && device=ipad
        echo "== $device $lang ($shots)" | tee -a "$log"
        "$here/ios-capture.sh" --device "$device" --lang "$lang" --shots "$shots" --keep >>"$log" 2>&1 \
            || { echo "capture incomplete: $device $lang" | tee -a "$log"; rc_all=1; }
    done 3<<<"$plan"   # fd 3: ios-capture/ssh must not eat the plan from stdin
    "$here/run.sh" check-shots --lang "$lang" 2>&1 | tail -n 20 | tee -a "$log"
    "$here/run.sh" frame --lang "$lang" --platform ios >>"$log" 2>&1 || { echo "frame failed: $lang" | tee -a "$log"; rc_all=1; }
done
"$here/run.sh" status --all | tail -n 4
[ "$stopped" = 1 ] && exit 3
exit "$rc_all"
