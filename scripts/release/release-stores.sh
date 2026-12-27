#!/usr/bin/env bash
# Store promotion, publish and status of an already uploaded build (production release pipeline, spec
# docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md §7.2-7.4, §6.4). No build: the store is the
# source of truth for the versionCode in version.properties.
#
# Usage:
#   release-stores.sh promote --to beta|production [--platform android|ios|both] [--hold] [--from internal]
#         [--rollout <f>] [--screenshots keep|all] [--dry-run]
#   release-stores.sh publish [--platform android|ios|both] [--rollout <f>] [--dry-run]
#   release-stores.sh status  [--platform android|ios|both]
#   (make release-promote TO=.. [PLATFORM= HOLD=1 FROM=internal ROLLOUT= SCREENSHOTS=keep|all DRY_RUN=1];
#    make release-publish [PLATFORM= ROLLOUT= DRY_RUN=1]; make release-status [PLATFORM=])
# promote  Android: play-promote.sh tracks -> source track check -> promote (rollout 1.0 unless --rollout; --hold = completed,
#          managed publishing keeps it unpublished). iOS: asc.sh build -> beta | production (--hold = release type manual). Production needs the build in the public beta
#          group with externalBuildState IN_BETA_TESTING (asc.sh --require-beta) unless --from internal.
#          Production screenshots: only what differs from the store is uploaded (checksums); --screenshots all sends every image,
#          --screenshots keep does not look at them (and skips the Play listing texts).
# publish  iOS: asc.sh state, then release (only from PENDING_DEVELOPER_RELEASE). Android: --rollout <f> raises the production
#          rollout (1.0 completes it); the marker android.rollout of a partial promote only prints a hint (never completes a rollout); without
#          --rollout both possible next steps are printed. Whenever iOS is released while Android is wanted and no rollout is known, the
#          release may be a held launch: the maintainer must confirm that Play Console shows it approved (tty question, or
#          PLAY_APPROVED=yes), asked in the preflight, never gated on PLAY_MANAGED_PUBLISHING (publish runs days later).
# status   play-promote.sh tracks + asc.sh build + asc.sh state; no store write.
# Order: release lock -> preflight (no secrets; every miss listed with its fix) -> stale RAM dir sweep -> ONE gpg decrypt of
# the bundle into RAM -> Android and iOS branches in the background, each in its own process group -> wait -> wipe the RAM dir
# -> summary .local/release/<versionCode>/<cmd>[-<to>]/summary.txt (branch logs android.log, ios.log next to it).
# On INT/TERM/HUP both branches get TERM (KILL after RELEASE_KILL_WAIT s) and the RAM dir is wiped. Exit 0 iff no branch failed.
# Env (tests): PLAY_PROMOTE, ASC, CHECK_TEXTS (helper paths), SHOTS_DIR (store-screenshots), RELEASE_LOCK_FILE, REPO_ROOT, CURL,
#      FASTLANE, JAILBEE_ETC, RELEASE_SECRETS_SRC, RELEASE_KILL_WAIT (120), RELEASE_RAMDIR_MOUNT=none (tests only),
#      FASTLANE_IMAGES (scripts/store-shots/fastlane-images.sh), PLAY_MANAGED_PUBLISHING=on (the maintainer's confirmation for
#      --hold), PLAY_APPROVED=yes (non-tty publish confirmation).
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="${REPO_ROOT:-$(cd "$HERE/../.." && pwd)}"
PLAY_PROMOTE="${PLAY_PROMOTE:-$HERE/play-promote.sh}"
ASC="${ASC:-$HERE/asc.sh}"
CHECK_TEXTS="${CHECK_TEXTS:-$HERE/check-store-texts.py}"
SHOTS_DIR="${SHOTS_DIR:-$REPO/store-screenshots}"
CURL="${CURL:-curl}"
FASTLANE="${FASTLANE:-fastlane}"
JAILBEE_ETC="${JAILBEE_ETC:-/etc/jailbee}"
JQ="${JQ:-jq}"
ASC_RUBY="${ASC_RUBY:-ruby}"
# The App Review contact file asc.sh production reads (same default as asc.sh).
REVIEW_INFO="${ASC_REVIEW_INFO:-$REPO/fastlane/review_information.local.yml}"
SRC="${RELEASE_SECRETS_SRC:-$HOME/.release-secrets}"
KILL_WAIT="${RELEASE_KILL_WAIT:-120}"
PLAY_HOSTS=(androidpublisher.googleapis.com oauth2.googleapis.com www.googleapis.com)
# The App Store Connect API host; the screenshot upload hosts are unknown until the first production run.
ASC_HOSTS=(api.appstoreconnect.apple.com)
ANDROID_NOTES="${ANDROID_NOTES:-$REPO/fastlane/metadata/android}"
IOS_METADATA="${IOS_METADATA:-$REPO/fastlane/metadata/ios}"
FASTLANE_IMAGES="${FASTLANE_IMAGES:-$REPO/scripts/store-shots/fastlane-images.sh}"
# Same rule as play-promote.sh valid_frac: 0 < f <= 1.
valid_frac() { [[ "$1" =~ ^(0?\.[0-9]+|1(\.0+)?)$ ]] && ! [[ "$1" =~ ^0?\.0+$ ]]; }

usage() {
    echo "usage: release-stores.sh promote --to beta|production [--platform android|ios|both] [--hold] [--from internal] [--rollout F] [--screenshots keep|all] [--dry-run]" >&2
    echo "       release-stores.sh publish [--platform ...] [--rollout F] [--dry-run] | status [--platform ...]" >&2
    exit 2
}
die() { echo "release: $*" >&2; exit 1; }

CMD="${1:-}"; [ $# -eq 0 ] || shift
case "$CMD" in promote|publish|status) ;; *) usage ;; esac
PLATFORM=both; TO=""; HOLD=0; FROM=""; ROLLOUT=""; SHOTS=check; DRY=0
while [ $# -gt 0 ]; do
    case "$1" in
    --platform) [ $# -ge 2 ] || usage; PLATFORM="$2"; shift 2 ;;
    --dry-run) [ "$CMD" != status ] || usage; DRY=1; shift ;;
    --to) [ "$CMD" = promote ] && [ $# -ge 2 ] || usage; TO="$2"; shift 2 ;;
    --hold) [ "$CMD" = promote ] || usage; HOLD=1; shift ;;
    --from) [ "$CMD" = promote ] && [ $# -ge 2 ] || usage; FROM="$2"; shift 2 ;;
    --rollout) [ "$CMD" != status ] && [ $# -ge 2 ] || usage; ROLLOUT="$2"; shift 2 ;;
    --screenshots) [ "$CMD" = promote ] || usage
        case "${2:-}" in keep|all) SHOTS="$2" ;; *) usage ;; esac; shift 2 ;;
    *) usage ;;
    esac
done
case "$PLATFORM" in android|ios|both) ;; *) usage ;; esac
if [ "$CMD" = promote ]; then
    case "$TO" in beta|production) ;; *) usage ;; esac
    case "$FROM" in ""|internal) ;; *) usage ;; esac
fi
WANT_A=0; WANT_I=0
[ "$PLATFORM" = ios ] || WANT_A=1
[ "$PLATFORM" = android ] || WANT_I=1

# shellcheck source=lib-secrets.sh
. "$HERE/lib-secrets.sh"
VERSION_FILE="$REPO/version.properties"
# shellcheck source=../lib-version.sh
. "$REPO/scripts/lib-version.sh"

container_name() {
    local n=""
    [ -f "$JAILBEE_ETC/container.json" ] && n=$(sed -n 's/.*"short_name": *"\([^"]*\)".*/\1/p' "$JAILBEE_ETC/container.json" | head -n 1)
    echo "${n:-$(uname -n)}"
}
CONTAINER=$(container_name)

# 1. One release run per container: the stale-dir sweep below must never meet a live run's RAM dir.
exec 9> "${RELEASE_LOCK_FILE:-/tmp/andbible-release-$(id -u).lock}"
flock -n 9 || die "another release run is active in this container (or secrets-pack.sh is running)"

VC=$(version_code) || die "no versionCode in version.properties"
# TestFlight "What to Test" is the English Play changelog (spec 7.1); release_notes.txt is only the App Store What's New.
IOS_WHATS_NEW="${IOS_WHATS_NEW:-$ANDROID_NOTES/en-US/changelogs/$VC.txt}"
SUFFIX=$(_version_get versionNameSuffix 2>/dev/null || true)
LABEL="$CMD${TO:+-$TO}"
RUN_ROOT="$REPO/.local/release/$VC"
RUN_DIR="$RUN_ROOT/$LABEL"
SUMMARY="$RUN_DIR/summary.txt"
ROLLOUT_MARK="$RUN_ROOT/promote-production/android.rollout"   # fraction of the last production promote of this versionCode
PARTIAL=""   # publish: the production rollout fraction to set on Android ("" = none given)
MARK_HINT=""   # publish: a partial rollout recorded by the last production promote (only a hint, spec 7.3)
if [ "$CMD" = publish ]; then
    PARTIAL="$ROLLOUT"   # completing a staged rollout needs an explicit ROLLOUT, 1.0 completes it
    if [ -z "$ROLLOUT" ] && [ -f "$ROLLOUT_MARK" ]; then
        MARK_HINT=$(head -n 1 "$ROLLOUT_MARK")
        [ "$MARK_HINT" != 1.0 ] && [ "$MARK_HINT" != 1 ] || MARK_HINT=""
    fi
fi
if [ "$CMD" = promote ]; then
    if [ "$TO" = beta ] || [ "$FROM" = internal ]; then SRC_TRACK=internal; else SRC_TRACK=beta; fi
    RO="${ROLLOUT:-1.0}"
fi

# 2. Preflight: no secrets, nothing written; collect every miss with its fix.
MISSES=()
miss() { MISSES+=("$1"); }
[ -d "$JAILBEE_ETC" ] || miss "not in a JailBee container (the release runs only in one)"
if [ "$CMD" != status ]; then
    dirty=$(git -C "$REPO" status --porcelain --ignore-submodules=none -- . ':(exclude)docs/superpowers' ':(exclude)app/src/test/roborazzi' ':(exclude,glob)fastlane/metadata/android/*/images/**' 2>&1)
    [ -z "$dirty" ] || miss "the tree is not clean (commit or stash; docs/superpowers is ignored): $(printf '%s' "$dirty" | head -n 5 | tr '\n' ' ')"
fi
NEED_PLAY=$WANT_A
[ "$CMD" != publish ] || [ -n "$PARTIAL" ] || NEED_PLAY=0
NEED_SECRETS=1
[ "$CMD" != publish ] || [ "$WANT_I" = 1 ] || [ -n "$PARTIAL" ] || NEED_SECRETS=0
# A dry run decrypts nothing and contacts no store: no mount, no egress.
[ "$DRY" = 0 ] || { NEED_SECRETS=0; NEED_PLAY=0; }
if [ "$NEED_SECRETS" = 1 ]; then
    if [ ! -d "$SRC" ]; then
        miss "the release-secrets mount is missing; on the host: jailbee mount release-secrets $CONTAINER --for 2h"
    elif [ ! -f "$SRC/$SECRETS_BUNDLE_NAME" ]; then
        miss "no secrets bundle $SRC/$SECRETS_BUNDLE_NAME; pack it once: scripts/release/secrets-pack.sh"
    fi
fi
probe_hosts() {   # probe_hosts <label> <host...>
    local label="$1" h code; shift
    for h in "$@"; do
        code=$("$CURL" -sS -m 10 -o /dev/null -w '%{http_code}' "https://$h/" 2>/dev/null)
        [ -n "$code" ] && [ "$code" != 000 ] || miss "$label host $h is blocked; on the host: jailbee net egress add $h $CONTAINER"
    done
}
if [ "$NEED_PLAY" = 1 ]; then
    command -v "$FASTLANE" >/dev/null 2>&1 || miss "fastlane is not on PATH (it comes with the JailBee image)"
    probe_hosts Play "${PLAY_HOSTS[@]}"
fi
[ "$WANT_I" = 0 ] || [ -f "$IOS_WHATS_NEW" ] || miss "no TestFlight What to Test file $IOS_WHATS_NEW (the English Play changelog; run the store texts step)"
[ "$WANT_I" = 0 ] || [ "$DRY" = 1 ] || probe_hosts "App Store Connect" "${ASC_HOSTS[@]}"

# count_images <dir>: image files directly in <dir> (the promoted store sets are NN.jpg; PNG and JPEG both count)
count_images() { find "$1" -maxdepth 1 -type f \( -name '*.png' -o -name '*.jpg' -o -name '*.jpeg' \) 2>/dev/null | wc -l; }
# check_shots: the #4021 pipeline (scripts/store-shots) has no validate entry point for a committed set (storeshots.validate
# checks one image against a target), so count images per device folder: Play min 2, App Store min 1, per required size.
check_shots() {
    local plat="$1" min="$2" devs="$3" base loc d n found=0 bad=""
    base="$SHOTS_DIR/$plat"
    for loc in "$base"/*/; do
        [ -d "$loc" ] || continue
        found=1
        for d in $devs; do
            n=$(count_images "$loc$d")
            [ "$n" -ge "$min" ] || bad="$bad $(basename "$loc")/$d($n<$min)"
        done
    done
    if [ "$found" = 0 ]; then echo "no $plat locale folders in $base"; return 1; fi
    [ -z "$bad" ] || { echo "too few images:$bad"; return 1; }
}

[ -z "$ROLLOUT" ] || valid_frac "$ROLLOUT" || miss "--rollout must be a fraction above 0 and up to 1.0 (got '$ROLLOUT')"
if [ "$CMD" = promote ]; then
    [ "$TO" != beta ] || [ -z "$ROLLOUT" ] || miss "--rollout is only for --to production (a beta promote has no staged rollout)"
    if [ "$HOLD" = 1 ]; then
        [ "$TO" = production ] || miss "--hold is only for --to production (a beta promote has nothing to hold)"
        [ "${PLAY_MANAGED_PUBLISHING:-}" = on ] || [ "$WANT_A" = 0 ] ||
            miss "--hold needs managed publishing on in Play Console; turn it on, then run with PLAY_MANAGED_PUBLISHING=on"
        [ -z "$ROLLOUT" ] || miss "--hold sends the release completed; do not combine it with --rollout"
    fi
    if [ "$TO" = production ]; then
        [ -z "$SUFFIX" ] || miss "versionNameSuffix is '$SUFFIX': a production release needs an empty suffix (make bump-version SUFFIX=)"
        if [ "$SHOTS" != keep ]; then
            if [ "$WANT_A" = 1 ] && ! out=$(check_shots android 2 "phone seven-inch ten-inch"); then
                miss "store screenshots (android): $out; approve a set (#4021) or pass --screenshots keep"
            elif [ "$WANT_A" = 1 ] && ! out=$("$FASTLANE_IMAGES" --check --src "$SHOTS_DIR" --dest "$ANDROID_NOTES" 2>&1); then
                miss "store screenshots (android, fastlane-images.sh --check): $(printf '%s' "$out" | tail -n 3 | tr '\n' ' ')"
            fi
            if [ "$WANT_I" = 1 ] && ! out=$(check_shots ios 1 "iphone-6.9 iphone-6.5 ipad-13"); then
                miss "store screenshots (ios): $out; approve a set (#4021) or pass --screenshots keep"
            fi
        fi
    fi
    if [ "$TO" = production ] && [ "$WANT_I" = 1 ]; then   # what asc.sh production would only find out after the touch
        if [ -f "$REVIEW_INFO" ]; then :
        elif [ "$DRY" = 1 ]; then echo "[dry-run] note: the App Review contact file $REVIEW_INFO would be required in a real run (asc.sh skips it in dry mode)"
        else miss "no App Review contact file $REVIEW_INFO (see fastlane/review_information.example.yml; the file is git-ignored)"; fi
        command -v "$JQ" >/dev/null 2>&1 || miss "jq is not on PATH (asc.sh needs it)"
        command -v "$ASC_RUBY" >/dev/null 2>&1 || miss "ruby is not on PATH (asc.rb needs ruby with fastlane's spaceship)"
        n=0
        for ld in "$IOS_METADATA"/*/; do
            case "$(basename "$ld")" in default|review_information|trade_representative_contact_information|\*) continue ;; esac
            n=$((n + 1))
            [ -f "${ld}release_notes.txt" ] || miss "missing ${ld}release_notes.txt (App Store What's New is required for every locale)"
        done
        [ "$n" -gt 0 ] || miss "no App Store locale folders in $IOS_METADATA"
    fi
    if ! out=$("$CHECK_TEXTS" --mode "$TO" --platform "$PLATFORM" 2>&1); then
        miss "store texts fail check-store-texts.py --mode $TO: $(printf '%s' "$out" | tail -n 3 | tr '\n' ' ')"
    fi
fi
CONFIRM_PLAY=0
if [ "$CMD" = publish ] && [ "$WANT_A" = 1 ] && [ "$WANT_I" = 1 ] && [ -z "$PARTIAL" ]; then
    CONFIRM_PLAY=1   # maybe a held launch: iOS goes live only after the maintainer confirms that Play shows the release approved
    [ "${PLAY_APPROVED:-}" = yes ] && CONFIRM_PLAY=0
fi
[ "$DRY" = 0 ] || CONFIRM_PLAY=0
if [ ${#MISSES[@]} -eq 0 ] && [ "$CONFIRM_PLAY" = 1 ] && [ -t 0 ]; then
    read -r -p "Does Play Console show the release approved and ready to publish? [y/N] " ans
    case "$ans" in y|Y|yes) CONFIRM_PLAY=0 ;; esac
fi
[ "$CONFIRM_PLAY" = 0 ] || miss "held launch: confirm that Play Console shows the release approved and ready to publish, then run with PLAY_APPROVED=yes"
if [ ${#MISSES[@]} -gt 0 ]; then
    echo "release: preflight failed, nothing was decrypted:" >&2
    printf '  - %s\n' "${MISSES[@]}" >&2
    exit 1
fi
[ "$DRY" = 1 ] || [ "$NEED_SECRETS" = 0 ] || secrets_sweep_stale

exec 3>&1
APID=""; IPID=""
# A dry run runs the same branch functions with --dry-run on every helper call (their argument checks run, nothing is
# contacted, written or decrypted).
DF=(); [ "$DRY" = 0 ] || DF=(--dry-run)

# ---- branches ---------------------------------------------------------------------------------------------------------
android_promote() {
    local out tracks args=() ok=0 t
    say() { echo "[android] $*" >&3; }
    if [ "$DRY" = 0 ]; then
        out=$("$PLAY_PROMOTE" tracks "$VC" --out "$RUN_DIR/play") || { echo "$out"; return 1; }
        echo "$out"
        tracks=$(printf '%s\n' "$out" | sed -n 's/^tracks: //p' | tail -n 1)
        for t in $tracks; do [ "$t" != "$SRC_TRACK" ] && [ "$t" != "$TO" ] || ok=1; done
        if [ "$ok" = 0 ]; then
            echo "versionCode $VC is not on Play track $SRC_TRACK (tracks: ${tracks:-none}); run make release-internal first"
            case " $tracks " in *" internal "*) [ "$TO" != production ] ||
                echo "it is on internal only: promote it to beta first (make release-promote TO=beta) or skip the beta period with FROM=internal" ;; esac
            return 1
        fi
    fi
    if [ "$TO" = production ] && [ "$SHOTS" != keep ] && [ "$DRY" = 0 ]; then
        say "copying the approved screenshots into $ANDROID_NOTES"
        "$FASTLANE_IMAGES" --src "$SHOTS_DIR" --dest "$ANDROID_NOTES" || { echo "fastlane-images.sh failed"; return 1; }
    fi
    args=(promote --from "$SRC_TRACK" --to "$TO" --version-code "$VC" --notes-dir "$ANDROID_NOTES" --out "$RUN_DIR/play")
    [ "$TO" != production ] || args+=(--rollout "$RO")   # play-promote refuses --rollout for --to beta
    [ "$TO" != production ] || [ "$SHOTS" = keep ] || args+=(--with-listing)
    [ "$TO" != production ] || [ "$SHOTS" != all ] || args+=(--force-images)
    say "promote $SRC_TRACK -> $TO$([ "$TO" = production ] && echo " (rollout $RO)")"
    "$PLAY_PROMOTE" "${args[@]}" "${DF[@]}" || return 1
    if [ "$TO" = production ] && [ "$DRY" = 0 ]; then mkdir -p "$(dirname "$ROLLOUT_MARK")"; echo "$RO" > "$ROLLOUT_MARK"; fi
}
ios_promote() {
    local rt=after-approval out rb=() shots=(--screenshots "$SHOTS_DIR/ios")
    case "$SHOTS" in keep) shots=(--keep-screenshots) ;; all) shots+=(--force-screenshots) ;; esac
    say() { echo "[ios] $*" >&3; }
    [ "$HOLD" = 0 ] || rt=manual
    # Production goes out only from a build the maintainer has tested in the public beta; FROM=internal skips that check.
    [ "$TO" != production ] || [ "$FROM" = internal ] || rb=(--require-beta)
    [ "${#rb[@]}" = 0 ] || say "the build must be in the beta group and IN_BETA_TESTING (FROM=internal skips this)"
    out=$("$ASC" build "$VC" "${rb[@]}" "${DF[@]}") || { echo "$out"; return 1; }
    echo "$out"
    if [ "$TO" = beta ]; then
        say "TestFlight external group"
        "$ASC" beta "$VC" --whats-new "$IOS_WHATS_NEW" "${DF[@]}"
    else
        say "submit for App Store review (release type $rt)"
        "$ASC" production "$VC" --release-type "$rt" --metadata "$IOS_METADATA" "${shots[@]}" "${rb[@]}" "${DF[@]}"
    fi
}
android_publish() {
    if [ -n "$PARTIAL" ]; then
        "$PLAY_PROMOTE" rollout --version-code "$VC" --fraction "$PARTIAL" --out "$RUN_DIR/play" "${DF[@]}"
    else
        echo "no rollout given and none recorded: nothing raised"
    fi
}
ios_publish() {
    local out st
    if [ "$DRY" = 1 ]; then "$ASC" state "$VC" --dry-run && "$ASC" release "$VC" --dry-run; return; fi
    out=$("$ASC" state "$VC") || { echo "$out"; return 1; }
    echo "$out"
    st=$(printf '%s\n' "$out" | sed -n 's/^state [^ ]* //p' | tail -n 1)
    case "$st" in   # a rerun after the release went through: nothing to do
    READY_FOR_SALE|PENDING_APPLE_RELEASE|PROCESSING_FOR_APP_STORE) echo "already released: App Store state is $st"; return 0 ;;
    esac
    if [ "$st" != PENDING_DEVELOPER_RELEASE ]; then
        echo "not due: App Store state is ${st:-unknown} (releasing needs PENDING_DEVELOPER_RELEASE)"
        [ "$st" != REJECTED ] || echo "see the App Store Connect resolution centre"
        return 1
    fi
    "$ASC" release "$VC"
}
android_status() { "$PLAY_PROMOTE" tracks "$VC" --out "$RUN_DIR/play"; }
ios_status() {
    local rc=0
    "$ASC" build "$VC" || rc=1
    # Informational: the build a production promote would take (in the beta group, IN_BETA_TESTING); not a status failure.
    "$ASC" build "$VC" --require-beta 2>&1 | sed 's/^/beta check: /'
    [ "${PIPESTATUS[0]}" = 0 ] || echo "beta check: no such build; production would be refused (FROM=internal skips the check)"
    "$ASC" state "$VC" || rc=1
    return "$rc"
}

# run_branch <name> <function>: background job (own process group via set -m); records "rc seconds" in .status.
run_branch() {
    local name="$1" fn="$2" t0 rc
    t0=$(date +%s)
    "$fn" > "$RUN_DIR/$name.log" 2>&1
    rc=$?
    echo "$rc $(( $(date +%s) - t0 ))" > "$RUN_DIR/$name.status"
    if [ "$rc" = 0 ]; then echo "[$name] PASS" >&3; else echo "[$name] FAIL (rc $rc); see $RUN_DIR/$name.log" >&3; fi
    return "$rc"
}

alive() { [ -n "$1" ] && kill -0 -- -"$1" 2>/dev/null; }
descendants() {
    local p c
    for p in "$@"; do
        for c in $(pgrep -P "$p" 2>/dev/null); do echo "$c"; descendants "$c"; done
    done
}
any_alive() { local p; for p in "$@"; do kill -0 "$p" 2>/dev/null && return 0; done; return 1; }
# stop_branches: TERM both process groups, wait up to KILL_WAIT s, then KILL.
stop_branches() {
    local i kids p
    kids=$(descendants $APID $IPID)
    for p in $APID $IPID; do kill -TERM -- -"$p" 2>/dev/null; done
    for p in $kids; do kill -TERM "$p" 2>/dev/null; done
    for ((i = 0; i < KILL_WAIT * 10; i++)); do alive "$APID" || alive "$IPID" || any_alive $kids || break; sleep 0.1; done
    if alive "$APID"; then kill -KILL -- -"$APID" 2>/dev/null; fi
    if alive "$IPID"; then kill -KILL -- -"$IPID" 2>/dev/null; fi
    for p in $kids; do kill -KILL "$p" 2>/dev/null; done
    wait 2>/dev/null
}
on_exit() {
    local rc=$?
    trap '' INT TERM HUP
    trap - EXIT
    if alive "$APID" || alive "$IPID"; then stop_branches; fi
    secrets_close
    exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

# 3. Plan, then the one decrypt (the YubiKey touch).
echo "release: $CMD${TO:+ to $TO}, platform $PLATFORM, versionCode $VC$([ "$HOLD" = 1 ] && echo ', hold (managed publishing)')"
case "$CMD" in
promote) A_FN=android_promote; I_FN=ios_promote ;;
publish) A_FN=android_publish; I_FN=ios_publish ;;
status) A_FN=android_status; I_FN=ios_status ;;
esac
if [ "$DRY" = 1 ]; then
    echo "[dry-run] no store write, no decrypt; every helper runs with --dry-run:"
    unset RELEASE_SECRETS_DIR
    drc=0
    [ "$WANT_A" = 0 ] || "$A_FN" || drc=1
    [ "$WANT_I" = 0 ] || "$I_FN" || drc=1
    exit "$drc"
fi
mkdir -p "$RUN_DIR"
rm -f "$RUN_DIR"/android.status "$RUN_DIR"/ios.status
if [ "$NEED_SECRETS" = 1 ]; then secrets_open_bundle || exit 1; fi

# 4. Both branches in parallel, each in its own process group.
T0=$(date +%s)
set -m
# stdin /dev/null: a background job of a job-control shell that reads the terminal is stopped (SIGTTIN) for good.
[ "$WANT_A" = 0 ] || { run_branch android "$A_FN" < /dev/null & APID=$!; }
[ "$WANT_I" = 0 ] || { run_branch ios "$I_FN" < /dev/null & IPID=$!; }
set +m
[ -z "$APID" ] || wait "$APID"
[ -z "$IPID" ] || wait "$IPID"
APID=""; IPID=""
secrets_close

# 5. Summary.
status_of() {   # status_of <name> <wanted>: PASS|FAIL|SKIPPED and the last log line
    local s last
    [ "$2" = 1 ] || { echo "SKIPPED -"; return; }
    last=$(grep -v '^\s*$' "$RUN_DIR/$1.log" 2>/dev/null | tail -n 1)
    s=$(cat "$RUN_DIR/$1.status" 2>/dev/null) || { echo "FAIL no result"; return; }
    if [ "${s%% *}" = 0 ]; then echo "PASS ${last:--}"; else echo "FAIL ${last:--}"; fi
}
A_LINE=$(status_of android "$WANT_A"); A_ST=${A_LINE%% *}
I_LINE=$(status_of ios "$WANT_I"); I_ST=${I_LINE%% *}
retry_line() {   # retry_line <platform>
    local extra=""
    # publish: ROLLOUT only matters to Android, so only its retry line carries it
    [ "$CMD" = promote ] || { echo "retry: make release-$CMD PLATFORM=$1$([ "$1" = android ] && echo "${ROLLOUT:+ ROLLOUT=$ROLLOUT}")"; return; }
    [ "$HOLD" = 0 ] || extra="$extra HOLD=1 PLAY_MANAGED_PUBLISHING=on"
    [ "$FROM" != internal ] || extra="$extra FROM=internal"
    [ -z "$ROLLOUT" ] || extra="$extra ROLLOUT=$ROLLOUT"
    [ "$SHOTS" = check ] || extra="$extra SCREENSHOTS=$SHOTS"
    echo "retry: make release-promote TO=$TO PLATFORM=$1$extra"
}
{
    echo "release-$LABEL $(date -u +%Y-%m-%dT%H:%M:%SZ) versionCode $VC platform $PLATFORM total $(( $(date +%s) - T0 ))s"
    echo "android $A_LINE"
    echo "ios $I_LINE"
    [ "$A_ST" != FAIL ] || retry_line android
    [ "$I_ST" != FAIL ] || retry_line ios
    if [ "$A_ST" != FAIL ] && [ "$I_ST" != FAIL ]; then
        case "$CMD:$TO" in
        promote:beta) echo "next: beta period; then make release-promote TO=production" ;;
        promote:production)
            if [ "$HOLD" = 1 ]; then echo "next: when both stores approve, make release-publish (status: make release-status)"
            else echo "next: goes live after store review (status: make release-status)"; fi ;;
        publish:*)
            if [ "$WANT_A" = 1 ] && [ -z "$PARTIAL" ]; then
                echo "next: click Publish in Play Console now if the release is held by managed publishing (then turn managed publishing off); otherwise raise a staged rollout: make release-publish PLATFORM=android ROLLOUT=<f>"
            fi
            if [ "$WANT_A" = 1 ] && [ -z "$PARTIAL" ] && [ -n "$MARK_HINT" ]; then
                echo "hint: the last production promote of $VC left the Play rollout at $MARK_HINT; publish never completes it by itself: make release-publish PLATFORM=android ROLLOUT=1.0 (or another fraction)"
            fi ;;
        esac
    fi
    if [ "$CMD" = promote ] && [ "$TO" = production ] && [ "$WANT_A" = 1 ] && [ "$SHOTS" != keep ]; then
        echo "next: commit the copied screenshots (fastlane/metadata/android/*/images) after the run"
    fi
    echo "host: jailbee unmount release-secrets $CONTAINER"
    if [ "$NEED_PLAY" = 1 ]; then for h in "${PLAY_HOSTS[@]}"; do echo "host: jailbee net egress rm $h $CONTAINER"; done; fi
    if [ "$WANT_I" = 1 ]; then for h in "${ASC_HOSTS[@]}"; do echo "host: jailbee net egress rm $h $CONTAINER"; done; fi
} > "$SUMMARY"
cat "$SUMMARY"
if [ "$CMD" = status ]; then
    for n in android ios; do [ -f "$RUN_DIR/$n.log" ] && { echo "--- $n"; cat "$RUN_DIR/$n.log"; }; done
fi
[ "$A_ST" != FAIL ] && [ "$I_ST" != FAIL ]
