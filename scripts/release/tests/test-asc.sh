#!/usr/bin/env bash
# Tests for scripts/release/asc.sh without Apple: ASC_RUBY is a stub that records argv (+ the ASC_* env it was handed)
# to $STUB_DIR/calls and prints one canned JSON object per asc.rb subcommand (STUB_JSON_<sub>); the JSON shapes are
# stand-ins until the S1 spike is known.
# Run: bash scripts/release/tests/test-asc.sh [name-filter]
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPT="$(cd "$HERE/.." && pwd)/asc.sh"
T="$(mktemp -d)"
FILTER="${1:-}"
trap 'rm -rf "$T"' EXIT
pass=0; failn=0; cur=
fail() { echo "FAIL [$cur]: $*" >&2; : > "$T/failflag"; echo 1; }
SENTINEL="ASC-SENTINEL-$RANDOM$RANDOM$RANDOM"
export STUB_DIR="$T/stub"
mkdir -p "$T/sess" "$T/meta/en-US" "$T/shots" "$T/meta-nonotes/en-US"
echo "What is new" > "$T/meta/en-US/release_notes.txt"
echo "d" > "$T/meta-nonotes/en-US/description.txt"
printf -- '-----BEGIN PRIVATE KEY-----\n%s\n-----END PRIVATE KEY-----\n' "$SENTINEL" > "$T/sess/AuthKey.p8"
printf 'ASC_KEY_ID=KEY1234567\nASC_ISSUER_ID=issuer-uuid\nASC_TEAM_ID=TEAM123456\n' > "$T/sess/asc-api.env"
echo "What to test" > "$T/notes.txt"
printf 'contact_first_name: A\ncontact_last_name: B\ncontact_phone: "+358"\ncontact_email: a@b.c\ndemo_account_required: false\n' > "$T/review.yml"

cat > "$T/ruby" <<'EOS'
#!/usr/bin/env bash
# $1 = asc.rb path, $2 = subcommand
printf 'asc.rb %s | key=%s kid=%s\n' "${*:2}" "${ASC_KEY_FILE:-}" "${ASC_KEY_ID:-}" >> "$STUB_DIR/calls"
v="STUB_JSON_$2"
echo "some banner noise that is not json" >&2
echo "${!v:-{\}}"
exit "${STUB_RC:-0}"
EOS
chmod +x "$T/ruby"

run() {
    rm -f "$STUB_DIR/calls"; mkdir -p "$STUB_DIR"
    ASC_RUBY="$T/ruby" ASC_REVIEW_INFO="${ASC_REVIEW_INFO:-$T/review.yml}" RELEASE_SECRETS_DIR="$T/sess" bash "$SCRIPT" "$@" > "$T/stdout" 2> "$T/stderr"
    RC=$?; cat "$T/stdout" "$T/stderr" > "$T/out"
}
# Newest upload first, as asc.rb returns them. ASC stores build numbers without leading zeros, so the numbers do NOT
# sort lexicographically in upload order (71047 sorts after 151447); asc.sh must trust the order, not sort.
BUILDS='{"builds":[{"number":"2026.1210.40000","state":"PROCESSING","expired":false},{"number":"2026.1210.31500","state":"VALID","expired":true},{"number":"2026.1210.151447","state":"VALID","expired":false},{"number":"2026.1210.71047","state":"VALID","expired":false}]}'
calls() { cat "$STUB_DIR/calls" 2>/dev/null; }

test_build_picks_newest_processed_non_expired_in_upload_order() {
    STUB_JSON_builds="$BUILDS" run build 1300
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "build 6.0.1300 2026.1210.151447 VALID" ] || return "$(fail "out: $(cat "$T/stdout")")"
    case "$(calls)" in *"builds --version 6.0.1300"*) ;; *) return "$(fail "$(calls)")" ;; esac
}
# --require-beta: asc.rb is asked with --group and reports in_group/external_state; only a build in the public group that is
# IN_BETA_TESTING qualifies, even when a newer VALID build of the same version exists outside it.
BETA_BUILDS='{"builds":[{"number":"2026.1210.151447","state":"VALID","expired":false,"in_group":false,"external_state":"READY_FOR_BETA_SUBMISSION"},{"number":"2026.1210.71047","state":"VALID","expired":false,"in_group":true,"external_state":"IN_BETA_TESTING"}]}'
test_build_require_beta_prefers_the_build_in_the_group() {
    STUB_JSON_builds="$BETA_BUILDS" run build 1300 --require-beta
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "build 6.0.1300 2026.1210.71047 VALID" ] || return "$(fail "out: $(cat "$T/stdout")")"
    case "$(calls)" in *"builds --version 6.0.1300 --group Public AndBible IOS Beta"*) ;; *) return "$(fail "no --group: $(calls)")" ;; esac
}
test_build_require_beta_refuses_when_not_in_beta_testing() {
    local j
    for j in '{"builds":[{"number":"1","state":"VALID","expired":false,"in_group":true,"external_state":"WAITING_FOR_BETA_REVIEW"}]}' \
        '{"builds":[{"number":"1","state":"VALID","expired":false,"in_group":false,"external_state":"IN_BETA_TESTING"}]}' \
        '{"builds":[{"number":"1","state":"VALID","expired":true,"in_group":true,"external_state":"IN_BETA_TESTING"}]}' '{"builds":[]}'; do
        STUB_JSON_builds="$j" run build 1300 --require-beta
        [ "$RC" = 1 ] || return "$(fail "rc=$RC for $j")"
        grep -q "Public AndBible IOS Beta" "$T/stderr" && grep -q "IN_BETA_TESTING" "$T/stderr" || return "$(fail "message: $(cat "$T/stderr")")"
    done
}
test_build_without_require_beta_keeps_newest_valid() {
    STUB_JSON_builds="$BETA_BUILDS" run build 1300
    [ "$(cat "$T/stdout")" = "build 6.0.1300 2026.1210.151447 VALID" ] || return "$(fail "out: $(cat "$T/stdout")")"
    case "$(calls)" in *"--group"*) return "$(fail "asked for the group: $(calls)")" ;; esac
}
test_production_require_beta_submits_the_beta_build() {
    STUB_JSON_state='{"state":null}' STUB_JSON_builds="$BETA_BUILDS" STUB_JSON_production='{"submitted":true}' \
        run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots --require-beta
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    case "$(calls | grep '^asc.rb production')" in *"--build 2026.1210.71047"*) ;; *) return "$(fail "$(calls)")" ;; esac
    STUB_JSON_state='{"state":null}' STUB_JSON_builds='{"builds":[]}' run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots --require-beta
    [ "$RC" = 1 ] || return "$(fail "refusal rc=$RC")"
}
test_build_none_fails() {
    STUB_JSON_builds='{"builds":[{"number":"2026.1210.40000","state":"PROCESSING","expired":false},{"number":"2026.1209.1","state":"VALID","expired":true}]}' run build 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "no processed build of 6.0.1300" "$T/stderr" || return "$(fail "$(cat "$T/out")")"
}
test_asc_failure_is_failure() {
    STUB_RC=3 run build 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
}
test_beta_adds_to_group() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":false,"review":"WAITING_FOR_REVIEW"}' run beta 1300 --whats-new "$T/notes.txt"
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "beta 6.0.1300 2026.1210.151447 group=Public AndBible IOS Beta review=WAITING_FOR_REVIEW" ] || return "$(fail "out: $(cat "$T/stdout")")"
    case "$(calls)" in *"beta --version 6.0.1300 --build 2026.1210.151447 --group Public AndBible IOS Beta --whats-new $T/notes.txt"*) ;; *) return "$(fail "$(calls)")" ;; esac
}
test_beta_default_group_is_public_testflight_group() {
    grep -q 'DEFAULT_BETA_GROUP="Public AndBible IOS Beta"' "$SCRIPT" || return "$(fail "default group constant")"
}
test_beta_group_override() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":false,"review":"APPROVED"}' ASC_BETA_GROUP="Public Link" run beta 1300 --whats-new "$T/notes.txt"
    case "$(cat "$T/stdout")" in *"group=Public Link review=APPROVED") ;; *) return "$(fail "$(cat "$T/out")")" ;; esac
}
test_beta_already_in_group_is_pass() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":true,"review":"APPROVED"}' run beta 1300 --whats-new "$T/notes.txt"
    [ "$RC" = 0 ] || return "$(fail "rc=$RC")"
    [ "$(cat "$T/stdout")" = "already in Public AndBible IOS Beta" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_beta_rerun_retry_prints_result_line() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":false,"review":"WAITING_FOR_BETA_REVIEW"}' run beta 1300 --whats-new "$T/notes.txt"
    [ "$RC" = 0 ] || return "$(fail "rc=$RC")"
    case "$(cat "$T/stdout")" in "beta 6.0.1300 "*" review=WAITING_FOR_BETA_REVIEW") ;; *) return "$(fail "$(cat "$T/stdout")")" ;; esac
}
test_beta_needs_notes_file() {
    STUB_JSON_builds="$BUILDS" run beta 1300 --whats-new "$T/nope.txt"
    [ "$RC" != 0 ] || return "$(fail "missing notes accepted")"
    [ -z "$(calls)" ] || return "$(fail "contacted Apple: $(calls)")"
}
test_production_manual_sets_release_type() {
    STUB_JSON_state='{"state":null}' STUB_JSON_builds="$BUILDS" STUB_JSON_production='{"submitted":true}' \
        run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "submitted 6.0.1300 2026.1210.151447 type=manual" ] || return "$(fail "out: $(cat "$T/stdout")")"
    local l; l=$(calls | grep '^asc.rb production')
    case "$l" in *"--version 6.0.1300"*"--build 2026.1210.151447"*"--release-type MANUAL"*"--metadata $T/meta"*"--keep-screenshots"*) ;; *) return "$(fail "$l")" ;; esac
    case "$l" in *"--review-info $T/review.yml"*"--encryption false"*"--third-party-content false"*"--idfa false"*) ;; *) return "$(fail "answers: $l")" ;; esac
}
test_force_screenshots_is_passed_on() {
    STUB_JSON_state='{"state":null}' STUB_JSON_builds="$BUILDS" STUB_JSON_production='{"submitted":true}' \
        run production 1300 --release-type manual --metadata "$T/meta" --screenshots "$T/shots" --force-screenshots
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    calls | grep '^asc.rb production' | grep -q -- "--screenshots $T/shots --force-screenshots" || return "$(fail "$(calls)")"
    run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots --force-screenshots
    [ "$RC" != 0 ] || return "$(fail "keep and force accepted together")"
}
test_production_after_approval() {
    STUB_JSON_state='{"state":"PREPARE_FOR_SUBMISSION"}' STUB_JSON_builds="$BUILDS" STUB_JSON_production='{"submitted":true}' \
        run production 1300 --release-type after-approval --metadata "$T/meta" --screenshots "$T/shots"
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    local l; l=$(calls | grep '^asc.rb production')
    case "$l" in *"--release-type AFTER_APPROVAL"*"--screenshots $T/shots"*) ;; *) return "$(fail "$l")" ;; esac
    case "$l" in *"--force-screenshots"*) return "$(fail "forced by default: $l")" ;; esac
    [ "$(cat "$T/stdout")" = "submitted 6.0.1300 2026.1210.151447 type=after-approval" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_production_refuses_missing_metadata_dir() {
    STUB_JSON_builds="$BUILDS" run production 1300 --release-type manual --metadata "$T/nodir" --keep-screenshots
    [ "$RC" != 0 ] || return "$(fail "rc=0")"
    [ -z "$(calls)" ] || return "$(fail "contacted Apple: $(calls)")"
}
test_production_refuses_bad_release_type() {
    run production 1300 --release-type sometime --metadata "$T/meta" --keep-screenshots
    [ "$RC" != 0 ] || return "$(fail "rc=0")"
}
test_production_already_submitted() {
    local s
    for s in WAITING_FOR_REVIEW IN_REVIEW PENDING_DEVELOPER_RELEASE PENDING_APPLE_RELEASE PROCESSING_FOR_APP_STORE ACCEPTED READY_FOR_SALE; do
        STUB_JSON_state="{\"state\":\"$s\"}" STUB_JSON_builds="$BUILDS" run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots
        [ "$RC" = 0 ] || return "$(fail "rc=$RC")"
        [ "$(cat "$T/stdout")" = "already submitted $s" ] || return "$(fail "out: $(cat "$T/stdout")")"
        case "$(calls)" in *"asc.rb production"*) return "$(fail "submitted again")" ;; esac
    done
}
test_production_refuses_missing_release_notes() {
    STUB_JSON_builds="$BUILDS" run production 1300 --release-type manual --metadata "$T/meta-nonotes" --keep-screenshots
    [ "$RC" != 0 ] || return "$(fail "rc=0")"
    grep -q "release_notes.txt" "$T/stderr" || return "$(fail "$(cat "$T/stderr")")"
    [ -z "$(calls)" ] || return "$(fail "contacted Apple")"
}
test_production_refuses_missing_review_info() {
    ASC_REVIEW_INFO="$T/none.yml" STUB_JSON_builds="$BUILDS" run production 1300 --release-type manual --metadata "$T/meta" --keep-screenshots
    [ "$RC" != 0 ] || return "$(fail "rc=0")"
}
test_beta_submission_error_fails() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":false,"review":"READY_FOR_BETA_SUBMISSION","submission_error":"boom"}' run beta 1300 --whats-new "$T/notes.txt"
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "boom" "$T/stderr" || return "$(fail "$(cat "$T/stderr")")"
}
test_state_line() {
    STUB_JSON_state='{"state":"PENDING_DEVELOPER_RELEASE"}' run state 1300
    [ "$(cat "$T/stdout")" = "state 6.0.1300 PENDING_DEVELOPER_RELEASE" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_release_refuses_unless_pending() {
    STUB_JSON_state='{"state":"IN_REVIEW"}' run release 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "IN_REVIEW" "$T/stderr" || return "$(fail "state not named: $(cat "$T/stderr")")"
    case "$(calls)" in *"asc.rb release"*) return "$(fail "released anyway")" ;; esac
}
test_release_when_pending() {
    STUB_JSON_state='{"state":"PENDING_DEVELOPER_RELEASE"}' STUB_JSON_release='{"released":true}' run release 1300
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "released 6.0.1300" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_dry_run_contacts_nothing() {
    local c
    for c in "build 1300" "beta 1300 --whats-new $T/notes.txt" "state 1300" "release 1300" \
        "production 1300 --release-type manual --metadata $T/meta --keep-screenshots"; do
        # shellcheck disable=SC2086
        run $c --dry-run
        [ "$RC" = 0 ] || return "$(fail "rc=$RC for $c: $(cat "$T/out")")"
        [ -z "$(calls)" ] || return "$(fail "contacted Apple for $c")"
        grep -q '^\[dry-run\]' "$T/stdout" || return "$(fail "no plan for $c: $(cat "$T/out")")"
    done
}
test_dry_run_without_secrets() {
    rm -f "$STUB_DIR/calls"
    ASC_RUBY="$T/ruby" env -u RELEASE_SECRETS_DIR bash "$SCRIPT" build 1300 --dry-run > "$T/stdout" 2>&1 || return "$(fail "rc: $(cat "$T/stdout")")"
    grep -q '<session>/AuthKey.p8' "$T/stdout" || return "$(fail "$(cat "$T/stdout")")"
}
test_bad_version_code() {
    run build x; [ "$RC" != 0 ] || return "$(fail "accepted x")"
    run build; [ "$RC" != 0 ] || return "$(fail "accepted none")"
}
test_key_never_logged() {
    STUB_JSON_builds="$BUILDS" STUB_JSON_beta='{"already":false,"review":"X"}' run beta 1300 --whats-new "$T/notes.txt"
    grep -q "key=$T/sess/AuthKey.p8 kid=KEY1234567" "$STUB_DIR/calls" || return "$(fail "key not passed as path: $(calls)")"
    if grep -q "$SENTINEL" "$T/out" "$STUB_DIR/calls"; then return "$(fail "sentinel leaked")"; fi
    STUB_RC=1 run build 1300
    if grep -q "$SENTINEL" "$T/out"; then return "$(fail "sentinel leaked on failure")"; fi
    run build 1300 --dry-run
    if grep -q "$SENTINEL" "$T/out"; then return "$(fail "sentinel leaked in dry-run")"; fi
}

test_gem_contract() {
    if ! ruby -e 'require "spaceship"' 2> /dev/null; then echo "NOTE: spaceship not loadable, gem-contract test skipped" >&2; return 0; fi
    ruby "$HERE/test-asc-contract.rb" > "$T/contract.out" 2>&1 || return "$(fail "$(tail -30 "$T/contract.out")")"
}

for f in $(declare -F | awk '{print $3}' | grep '^test_'); do
    [[ -z "$FILTER" || "$f" == *"$FILTER"* ]] || continue
    cur="$f"; rm -f "$T/failflag"
    "$f"
    if [ -e "$T/failflag" ]; then failn=$((failn+1)); else pass=$((pass+1)); fi
done
echo "asc tests: $pass passed, $failn failed"
[ "$failn" = 0 ]
