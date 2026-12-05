#!/usr/bin/env bash
# App Store Connect helper (production release pipeline, spec
# docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md §7.2, iOS part). No build: it works on a
# build that is already in App Store Connect. All Apple calls are made by asc.rb (spaceship / Spaceship::ConnectAPI),
# which prints exactly one JSON object on stdout; this script validates arguments, picks the build, and formats the
# one-line results. The API key (AuthKey.p8 from the opened secrets bundle) is only ever passed as a file path.
#
# Usage (every subcommand also takes --dry-run: prints the planned asc.rb calls, contacts nothing):
#   asc.sh build <versionCode>
#       -> "build 6.0.<n> <buildNumber> <processingState>" (newest processed build) | exit 1 "no processed build of 6.0.<n>"
#   asc.sh beta <versionCode> --whats-new <file>
#       -> "beta 6.0.<n> <build> group=<name> review=<state>" | "already in <name>"
#   asc.sh production <versionCode> --release-type manual|after-approval --metadata <dir>
#         (--screenshots <dir> | --keep-screenshots)
#       -> "submitted 6.0.<n> <build> type=<t>" | "already submitted" (version WAITING_FOR_REVIEW / IN_REVIEW)
#   asc.sh state <versionCode>   -> "state 6.0.<n> <appStoreState>" ("none" when the version does not exist yet)
#   asc.sh release <versionCode> -> "released 6.0.<n>"; exit 1 unless the state is PENDING_DEVELOPER_RELEASE
# Needs RELEASE_SECRETS_DIR (members AuthKey.p8, asc-api.env) except with --dry-run.
# Env: ASC_RUBY (ruby; the stub in tests), ASC_BETA_GROUP (external group name), ASC_REVIEW_INFO (App Review contact
# YAML, default fastlane/review_information.local.yml; keys in review_information.example.yml), REPO_ROOT.
#
# S1 results are built in (group name, exact appStoreState strings, build lookup by exact version "6.0.<n>"); the Apple
# calls live in asc.rb, the JSON shapes in parse_builds / parse_state ("processed" = state VALID).
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="${REPO_ROOT:-$(cd "$HERE/../.." && pwd)}"
ASC_RUBY="${ASC_RUBY:-ruby}"
APP_ID="org.andbible.ios"
# S1: the beta group behind the public TestFlight link (id 25ae0fc1-0fc1-4c93-9a38-27c123c12099).
DEFAULT_BETA_GROUP="Public AndBible IOS Beta"
BETA_GROUP="${ASC_BETA_GROUP:-$DEFAULT_BETA_GROUP}"
REVIEW_INFO="${ASC_REVIEW_INFO:-$REPO/fastlane/review_information.local.yml}"
die() { echo "asc: $*" >&2; exit 1; }
usage() { echo "usage: asc.sh build|state|release <vc> | beta <vc> --whats-new F | production <vc> --release-type T --metadata D (--screenshots D|--keep-screenshots) [--dry-run]" >&2; exit 2; }

# shellcheck source=lib-secrets.sh
. "$HERE/lib-secrets.sh"

# ---- JSON shapes returned by asc.rb (S1) ----------------------------------------------------------------

# parse_builds: stdin is asc.rb's `builds` object {"builds":[{"number","state"}]}; prints "<number> <state>" of the newest
# processed build (state VALID), "newest" = highest build number (they are sortable timestamps like 2026.1210.031500).
parse_builds() {
    jq -r '[.builds[]? | select(.state == "VALID")] | sort_by(.number) | last // empty | "\(.number) \(.state)"'
}
# parse_state: stdin is {"state": "<appStoreState>"|null}; prints the state or "none".
parse_state() { jq -r '.state // "none"'; }

# ---------------------------------------------------------------------------------------------------------------------

DRY=0
KEY_FILE=""; ENV_FILE=""

open_key() {
    if [ "$DRY" = 1 ] && [ -z "${RELEASE_SECRETS_DIR:-}" ]; then
        KEY_FILE="<session>/AuthKey.p8"; ASC_KEY_ID="<key-id>"; ASC_ISSUER_ID="<issuer-id>"; ASC_TEAM_ID="<team-id>"; return
    fi
    ENV_FILE=$(secrets_member asc-api.env) && KEY_FILE=$(secrets_member AuthKey.p8) || die "no open secrets bundle"
    ASC_KEY_ID=$(sed -n 's/^ASC_KEY_ID=//p' "$ENV_FILE" | head -n 1)
    ASC_ISSUER_ID=$(sed -n 's/^ASC_ISSUER_ID=//p' "$ENV_FILE" | head -n 1)
    ASC_TEAM_ID=$(sed -n 's/^ASC_TEAM_ID=//p' "$ENV_FILE" | head -n 1)
    [ -n "$ASC_KEY_ID" ] && [ -n "$ASC_ISSUER_ID" ] || die "asc-api.env lacks ASC_KEY_ID or ASC_ISSUER_ID"
}

# asc_rb <sub> <args...>: runs asc.rb; stdout is its one JSON object. Stderr goes to the caller's stderr.
asc_rb() {
    local sub="$1"; shift
    if [ "$DRY" = 1 ]; then echo "[dry-run] $ASC_RUBY asc.rb $sub $* (key $KEY_FILE)" >&2; return 0; fi
    ASC_KEY_FILE="$KEY_FILE" ASC_KEY_ID="$ASC_KEY_ID" ASC_ISSUER_ID="$ASC_ISSUER_ID" ASC_TEAM_ID="$ASC_TEAM_ID" ASC_APP_ID="$APP_ID" \
        "$ASC_RUBY" "$HERE/asc.rb" "$sub" "$@" || die "asc.rb $sub failed"
}
plan() { [ "$DRY" = 1 ] && echo "[dry-run] $*"; return 0; }   # human-readable plan line on stdout

VC=""; VER=""
need_vc() { [[ "${1:-}" =~ ^[0-9]+$ ]] || usage; VC="$1"; VER="6.0.$VC"; }

# find_build: sets BUILD (number) or dies "no processed build of 6.0.<n>".
find_build() {
    local json line
    json=$(asc_rb builds --version "$VER") || exit 1
    line=$(printf '%s' "$json" | parse_builds)
    [ -n "$line" ] || die "no processed build of $VER"
    BUILD="${line% *}"; BSTATE="${line#* }"
}
get_state() { local json; json=$(asc_rb state --version "$VER") || exit 1; printf '%s' "$json" | parse_state; }

cmd_build() {
    need_vc "${1:-}"; open_key
    if [ "$DRY" = 1 ]; then asc_rb builds --version "$VER"; plan "pick the newest processed build of $VER"; return 0; fi
    find_build
    echo "build $VER $BUILD $BSTATE"
}

cmd_beta() {
    need_vc "${1:-}"; shift
    local notes=""
    while [ $# -gt 0 ]; do case "$1" in --whats-new) notes="${2:-}"; shift 2 ;; *) usage ;; esac; done
    [ -n "$notes" ] && [ -f "$notes" ] || die "no --whats-new file '$notes'"
    open_key
    if [ "$DRY" = 1 ]; then
        asc_rb builds --version "$VER"
        asc_rb beta --build "<newest processed build>" --group "$BETA_GROUP" --whats-new "$notes"
        plan "add the build to beta group '$BETA_GROUP', set What to Test, submit for beta review if needed"; return 0
    fi
    find_build
    local json already review
    json=$(asc_rb beta --build "$BUILD" --group "$BETA_GROUP" --whats-new "$notes") || exit 1
    already=$(printf '%s' "$json" | jq -r '.already // false')
    review=$(printf '%s' "$json" | jq -r '.review // "unknown"')
    if [ "$already" = true ]; then echo "already in $BETA_GROUP"; return 0; fi
    echo "beta $VER $BUILD group=$BETA_GROUP review=$review"
}

cmd_production() {
    need_vc "${1:-}"; shift
    local rtype="" meta="" shots="" keep=0 rt
    while [ $# -gt 0 ]; do
        case "$1" in
        --release-type) rtype="${2:-}"; shift 2 ;; --metadata) meta="${2:-}"; shift 2 ;;
        --screenshots) shots="${2:-}"; shift 2 ;; --keep-screenshots) keep=1; shift ;; *) usage ;;
        esac
    done
    case "$rtype" in manual) rt=MANUAL ;; after-approval) rt=AFTER_APPROVAL ;; *) die "bad --release-type '$rtype' (manual|after-approval)" ;; esac
    [ -n "$meta" ] && [ -d "$meta" ] || die "no metadata dir '$meta'"
    if [ "$keep" = 1 ]; then [ -z "$shots" ] || die "--screenshots and --keep-screenshots are exclusive"
    else [ -n "$shots" ] && [ -d "$shots" ] || die "give --screenshots <dir> or --keep-screenshots"; fi
    [ "$DRY" = 1 ] || [ -f "$REVIEW_INFO" ] || die "no App Review contact file $REVIEW_INFO (see fastlane/review_information.example.yml)"
    open_key
    local shotargs=(--keep-screenshots)
    [ "$keep" = 1 ] || shotargs=(--screenshots "$shots")
    # Submission answers: export compliance = ITSAppUsesNonExemptEncryption in Info.plist (false), no third-party content
    # unless the maintainer's checklist says otherwise, no IDFA.
    local answers=(--encryption false --third-party-content false --idfa false)
    if [ "$DRY" = 1 ]; then
        asc_rb state --version "$VER"
        asc_rb builds --version "$VER"
        asc_rb production --version "$VER" --build "<newest processed build>" --release-type "$rt" --metadata "$meta" \
            "${shotargs[@]}" --review-info "$REVIEW_INFO" "${answers[@]}"
        plan "create or reuse version $VER, upload listing, select build, release type $rt, submit for review"; return 0
    fi
    local st; st=$(get_state)
    case "$st" in WAITING_FOR_REVIEW|IN_REVIEW) echo "already submitted"; return 0 ;; esac
    find_build
    asc_rb production --version "$VER" --build "$BUILD" --release-type "$rt" --metadata "$meta" \
        "${shotargs[@]}" --review-info "$REVIEW_INFO" "${answers[@]}" > /dev/null || exit 1
    echo "submitted $VER $BUILD type=$rtype"
}

cmd_state() {
    need_vc "${1:-}"; open_key
    if [ "$DRY" = 1 ]; then asc_rb state --version "$VER"; plan "read the App Store state of $VER"; return 0; fi
    echo "state $VER $(get_state)"
}

cmd_release() {
    need_vc "${1:-}"; open_key
    if [ "$DRY" = 1 ]; then asc_rb state --version "$VER"; asc_rb release --version "$VER"; plan "release $VER if PENDING_DEVELOPER_RELEASE"; return 0; fi
    local st; st=$(get_state)
    [ "$st" = PENDING_DEVELOPER_RELEASE ] || die "refusing to release $VER: state is $st, not PENDING_DEVELOPER_RELEASE"
    asc_rb release --version "$VER" > /dev/null || exit 1
    echo "released $VER"
}

[ $# -ge 1 ] || usage
SUB="$1"; shift
rest=()
for a in "$@"; do if [ "$a" = --dry-run ]; then DRY=1; else rest+=("$a"); fi; done
case "$SUB" in
build) cmd_build "${rest[@]}" ;;
beta) cmd_beta "${rest[@]}" ;;
production) cmd_production "${rest[@]}" ;;
state) cmd_state "${rest[@]}" ;;
release) cmd_release "${rest[@]}" ;;
*) usage ;;
esac
