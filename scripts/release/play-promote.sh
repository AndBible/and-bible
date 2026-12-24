#!/usr/bin/env bash
# Google Play track promotion helper (production release pipeline, spec
# docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md §7.2, Android part). No build: it moves a
# versionCode that is already on a Play track to the next one with fastlane supply. The service-account JSON comes from
# the opened secrets bundle (lib-secrets.sh secrets_member) and is only ever passed as a file path.
#
# Usage:
#   play-promote.sh tracks <versionCode> [--out <dir>]
#       -> "tracks: internal beta" (the tracks holding it, or "tracks: none")
#   play-promote.sh promote --from internal|beta --to beta|production --version-code <n> [--rollout <f>]
#         [--notes-dir <fastlane/metadata/android>] [--with-listing [--force-images]] [--dry-run] [--out <dir>]
#         (--with-listing sends only the images whose SHA-256 is not in the store yet; --force-images sends all)
#       -> "promoted <n> <from> -> <to>" | "already on <to>: <n>" (exit 0) | "not on <from>: <n>" (exit 1)
#   play-promote.sh rollout --version-code <n> --fraction <f> [--dry-run] [--out <dir>]
#       -> "rollout <n> production <f>"
#   play-promote.sh listing --metadata-dir <fastlane/metadata/android> [--dry-run] [--out <dir>]
#       -> "listing uploaded": the store listing (title, descriptions, video, icon, feature graphic) of every locale
#          folder, nothing else (no track, build, changelogs or screenshots); with managed publishing it waits for Publish.
# --out <dir> holds the logs (default .local/release/play-promote); --dry-run prints the supply command, runs nothing.
# Needs RELEASE_SECRETS_DIR. Env: REPO_ROOT, FASTLANE (fastlane), PACKAGE (net.bible.android.activity).
#
# Everything that depends on fastlane's flags, output format and error texts (validated by the S2 spike) lives in the
# first block: supply_args, rollout_args, track_codes_cmd, parse_track_codes, is_not_on_source_error, is_no_inprogress_error.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="${REPO_ROOT:-$(cd "$HERE/../.." && pwd)}"
FASTLANE="${FASTLANE:-fastlane}"
PACKAGE="${PACKAGE:-net.bible.android.activity}"
TRACKS=(internal beta production)
die() { echo "play-promote: $*" >&2; exit 1; }
usage() { echo "usage: play-promote.sh tracks <vc> | promote --from F --to T --version-code N [...] | rollout --version-code N --fraction F | listing --metadata-dir D" >&2; exit 2; }

# shellcheck source=lib-secrets.sh
. "$HERE/lib-secrets.sh"

# ---- fastlane flag construction and output parsing (validated by the S2 spike) --------------------------------------

# supply_args <from> <to> <vc> <fraction|""> <notes-dir|""> <with-listing 0|1> <json> <force-images 0|1>: one supply argument per line.
# A promotion takes --track_promote_release_status (not --release_status); supply itself sets inProgress when --rollout
# is given, so --rollout is passed only for 0 < f < 1.
supply_args() {
    local from="$1" to="$2" vc="$3" frac="$4" notes="$5" listing="$6" json="$7" force="$8" skip=true
    printf '%s\n' --package_name "$PACKAGE" --track "$from" --track_promote_to "$to" --version_code "$vc" \
        --skip_upload_aab true --skip_upload_apk true --json_key "$json" --track_promote_release_status completed
    if [ -n "$frac" ] && ! frac_is_full "$frac"; then printf '%s\n' --rollout "$frac"; fi
    [ "$listing" = 1 ] && skip=false
    if [ -n "$notes" ]; then printf '%s\n' --metadata_path "$notes" --skip_upload_changelogs false
    else printf '%s\n' --skip_upload_changelogs true; fi
    printf '%s\n' --skip_upload_metadata "$skip" --skip_upload_images "$skip" --skip_upload_screenshots "$skip"
    [ "$listing" = 0 ] || [ "$force" = 1 ] || printf '%s\n' --sync_image_upload true
}

# rollout_args <vc> <fraction> <json>: raise the staged rollout of the inProgress production release in place
# (--track production --rollout <f>, no --track_promote_to).
rollout_args() {
    local vc="$1" frac="$2" json="$3"
    printf '%s\n' --package_name "$PACKAGE" --track production --version_code "$vc" --rollout "$frac" \
        --skip_upload_aab true --skip_upload_apk true --skip_upload_changelogs true --skip_upload_metadata true \
        --skip_upload_images true --skip_upload_screenshots true --json_key "$json"
}

# listing_args <metadata-dir> <json>: upload the store listing: texts, video and the images (icon, feature graphic),
# not the screenshots (supply without a track change).
listing_args() {
    printf '%s\n' --package_name "$PACKAGE" --metadata_path "$1" --skip_upload_aab true --skip_upload_apk true \
        --skip_upload_changelogs true --skip_upload_metadata false --skip_upload_images false \
        --skip_upload_screenshots true --json_key "$2"
}

# track_codes_cmd <track> <json>: the argv (one per line) listing a track's version codes.
track_codes_cmd() {
    printf '%s\n' run google_play_track_version_codes "package_name:$PACKAGE" "track:$1" "json_key:$2"
}

# parse_track_codes: stdin is the action's log; only its `[hh:mm:ss]: Result: [1, 2, 3]` line carries the codes (other
# lines, timestamps included, are ignored).
parse_track_codes() {
    local line
    line=$(grep -E 'Result: ' | grep -oE '\[[0-9, ]*\]' | tail -n 1)
    printf '%s\n' "$line" | tr -c '0-9\n' ' ' | tr -s ' ' '\n' | grep -E '^[0-9]+$' || true
}

# is_not_on_source_error <log>: supply failed because the source track holds no release.
is_not_on_source_error() { grep -qE "Track '[a-z]+' doesn't have any releases" "$1"; }

# is_no_inprogress_error <log>: a rollout raise found no inProgress release on production.
is_no_inprogress_error() { grep -qF 'Unable to find the requested release on track' "$1"; }

# ---------------------------------------------------------------------------------------------------------------------

frac_is_full() { [ "$1" = 1 ] || [ "$1" = 1.0 ] || [ "$1" = 1.00 ]; }
valid_frac() { [[ "$1" =~ ^(0?\.[0-9]+|1(\.0+)?)$ ]] && ! [[ "$1" =~ ^0?\.0+$ ]]; }
rank() { case "$1" in internal) echo 1 ;; beta) echo 2 ;; production) echo 3 ;; *) echo 0 ;; esac; }

JSON=""
OUT="$REPO/.local/release/play-promote"
DRY=0

# track_holds <track> <vc>: 0 iff the track holds the version code. Exit 1 via die when the listing fails.
track_holds() {
    local track="$1" vc="$2" argv=() out rc
    mapfile -t argv < <(track_codes_cmd "$track" "$JSON")
    mkdir -p "$OUT"
    out=$("$FASTLANE" "${argv[@]}" 2> "$OUT/tracks-$track.err"); rc=$?
    printf '%s\n' "$out" > "$OUT/tracks-$track.log"
    [ "$rc" = 0 ] || die "listing track $track failed (rc=$rc); see $OUT/tracks-$track.log"
    printf '%s\n' "$out" | parse_track_codes | grep -qx "$vc"
}

run_supply() {   # run_supply <argv...>: logs to $OUT/supply.log; json key is a path only
    local shown="" a
    if [ "$DRY" = 1 ]; then
        for a in "$@"; do
            if [ "$a" = "$JSON" ]; then shown+=" <session>/play-service-account.json"; else shown+=" $(printf '%q' "$a")"; fi
        done
        echo "[dry-run] $FASTLANE supply$shown > $OUT/supply.log"
        return 0
    fi
    mkdir -p "$OUT"
    "$FASTLANE" supply "$@" > "$OUT/supply.log" 2>&1
}

open_json() {
    if [ "$DRY" = 1 ] && [ -z "${RELEASE_SECRETS_DIR:-}" ]; then JSON="<session>/play-service-account.json"; return; fi
    JSON=$(secrets_member play-service-account.json) || die "no open secrets bundle"
}

cmd_tracks() {
    local vc="${1:-}" t found=()
    [[ "$vc" =~ ^[0-9]+$ ]] || usage
    open_json
    for t in "${TRACKS[@]}"; do track_holds "$t" "$vc" && found+=("$t"); done
    echo "tracks: ${found[*]:-none}"
}

cmd_promote() {
    local from="" to="" vc="" frac="" notes="" listing=0 force=0 argv=() rc
    while [ $# -gt 0 ]; do
        case "$1" in
        --from|--to|--version-code|--rollout|--notes-dir) [ $# -ge 2 ] || usage ;;&
        --from) from="$2"; shift 2 ;; --to) to="$2"; shift 2 ;; --version-code) vc="$2"; shift 2 ;;
        --rollout) frac="$2"; shift 2 ;; --notes-dir) notes="$2"; shift 2 ;;
        --with-listing) listing=1; shift ;; --force-images) force=1; shift ;; *) usage ;;
        esac
    done
    [ "$(rank "$from")" -ge 1 ] && [ "$(rank "$to")" -ge 2 ] && [ "$(rank "$to")" -gt "$(rank "$from")" ] || die "bad --from/--to ($from -> $to)"
    [[ "$vc" =~ ^[0-9]+$ ]] || die "bad --version-code '$vc'"
    [ -z "$frac" ] || valid_frac "$frac" || die "bad --rollout '$frac' (0 < f <= 1)"
    [ -z "$notes" ] || [ -d "$notes" ] || die "no notes dir $notes"
    [ "$listing" = 0 ] || [ -n "$notes" ] || die "--with-listing needs --notes-dir"
    [ "$force" = 0 ] || [ "$listing" = 1 ] || die "--force-images needs --with-listing"
    [ -z "$frac" ] || [ "$to" = production ] || die "--rollout only applies to --to production"
    # supply skips notes silently when the default-language changelog is missing, so check it here.
    [ -z "$notes" ] || [ -f "$notes/en-US/changelogs/$vc.txt" ] || die "missing $notes/en-US/changelogs/$vc.txt"
    open_json
    if [ "$DRY" = 1 ]; then
        mapfile -t argv < <(supply_args "$from" "$to" "$vc" "$frac" "$notes" "$listing" "$JSON" "$force")
        run_supply "${argv[@]}"; return 0
    fi
    if track_holds "$to" "$vc"; then echo "already on $to: $vc"; return 0; fi
    track_holds "$from" "$vc" || { echo "not on $from: $vc"; return 1; }
    mapfile -t argv < <(supply_args "$from" "$to" "$vc" "$frac" "$notes" "$listing" "$JSON" "$force")
    run_supply "${argv[@]}"; rc=$?
    if [ "$rc" != 0 ]; then
        is_not_on_source_error "$OUT/supply.log" && { echo "not on $from: $vc"; return 1; }
        die "fastlane supply failed (rc=$rc); see $OUT/supply.log"
    fi
    [ "$listing" = 0 ] || echo "images: $(grep -c 'Skipping upload of' "$OUT/supply.log") unchanged, $(grep -cE 'Uploading (screenshot|image file)' "$OUT/supply.log") uploaded"
    echo "promoted $vc $from -> $to"
}

cmd_rollout() {
    local vc="" frac="" argv=() rc
    while [ $# -gt 0 ]; do
        case "$1" in
        --version-code|--fraction) [ $# -ge 2 ] || usage ;;&
        --version-code) vc="$2"; shift 2 ;; --fraction) frac="$2"; shift 2 ;; *) usage ;;
        esac
    done
    [[ "$vc" =~ ^[0-9]+$ ]] || die "bad --version-code '$vc'"
    valid_frac "$frac" || die "bad --fraction '$frac' (0 < f <= 1)"
    open_json
    mapfile -t argv < <(rollout_args "$vc" "$frac" "$JSON")
    if [ "$DRY" = 1 ]; then run_supply "${argv[@]}"; return 0; fi
    track_holds production "$vc" || { echo "not on production: $vc"; return 1; }
    run_supply "${argv[@]}"; rc=$?
    if [ "$rc" != 0 ]; then
        if is_no_inprogress_error "$OUT/supply.log"; then
            # Fully rolled out already: no inProgress release left to raise.
            frac_is_full "$frac" && { echo "rollout $vc production already complete"; return 0; }
        fi
        is_no_inprogress_error "$OUT/supply.log" && die "no inProgress release on production for $vc; see $OUT/supply.log"
        die "fastlane supply failed (rc=$rc); see $OUT/supply.log"
    fi
    echo "rollout $vc production $frac"
}

cmd_listing() {
    local dir="" argv=()
    while [ $# -gt 0 ]; do
        case "$1" in --metadata-dir) [ $# -ge 2 ] || usage; dir="$2"; shift 2 ;; *) usage ;; esac
    done
    [ -n "$dir" ] && [ -d "$dir" ] || die "no metadata dir '$dir'"
    open_json
    mapfile -t argv < <(listing_args "$dir" "$JSON")
    run_supply "${argv[@]}" || die "fastlane supply failed (rc=$?); see $OUT/supply.log"
    [ "$DRY" = 1 ] || echo "listing uploaded"
}

[ $# -ge 1 ] || usage
SUB="$1"; shift
# Pull the global flags (--out, --dry-run) out of the remaining args.
rest=()
while [ $# -gt 0 ]; do
    case "$1" in --out) OUT="${2:-}"; [ -n "$OUT" ] || usage; shift 2 ;; --dry-run) DRY=1; shift ;; *) rest+=("$1"); shift ;; esac
done
case "$SUB" in
tracks) cmd_tracks "${rest[@]}" ;;
promote) cmd_promote "${rest[@]}" ;;
rollout) cmd_rollout "${rest[@]}" ;;
listing) cmd_listing "${rest[@]}" ;;
*) usage ;;
esac
