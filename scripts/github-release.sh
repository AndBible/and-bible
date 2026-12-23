#!/bin/bash
# GitHub release of an AndBible version that was already bumped (scripts/bump-version.sh) and shipped to the internal
# tracks (make release-internal) and tested there: tags the tested commit, pushes the branch and the tag, approves the
# deployments the tag's CI runs wait for and, for a test build, deletes the older test releases. Run it on the host
# (it pushes; a container cannot).
#
# Usage: scripts/github-release.sh [--beta | --test] [--commit <sha>] [--dry-run]
#   (make github-release | github-release-beta | github-release-test [COMMIT=<sha>] [DRY_RUN=1])
#   (no kind) production release, tag production-<versionCode>; needs an empty versionNameSuffix at the commit
#             Also pushes the F-Droid tag v<versionName>-fdroid at the same commit (skipped if it exists; a failure there never stops the release).
#   --beta    public beta, tag beta-<versionCode>; needs versionNameSuffix=-beta (beta cycle) or empty (stable cycle,
#             the same commit is later tagged production-<versionCode>) at the commit
#   --test    developer-only test build, tag test-<versionCode> (CI labels it -test); pushed without asking
#   --commit  the commit to tag: the one the internal release built (its summary prints the command). Default: the
#             commit of the local tag internal-<versionCode> that release-internal.sh sets, versionCode read at HEAD.
#   --dry-run run every check and print the plan; no tag, no push
# The versionCode, the suffix and the changelog are read at the tagged commit, never from the working tree, so commits
# made after the internal release do not change what is released. The commit must be an ancestor of HEAD (the pushed
# branch carries it).
# Env (tests): GH (gh), GIT_REMOTE (origin).

set -e

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

# Prints the SignPath approval reminder unless the "And Bible Builds" environment selects the test-signing
# policy (the workflow's default is release-signing): SignPath Foundation requires a person to approve every release signing request.
signpath_approval_reminder() {
    local env="And Bible Builds" policy org url="https://app.signpath.io"
    policy=$(gh variable get SIGNPATH_SIGNING_POLICY_SLUG --env "$env" 2>/dev/null || true)
    [[ "$policy" == "test-signing" ]] && return 0
    policy="${policy:-release-signing}"
    org=$(gh variable get SIGNPATH_ORGANIZATION_ID --env "$env" 2>/dev/null || true)
    [[ -n "$org" ]] && url="https://app.signpath.io/Web/$org/SigningRequests"
    printf '\a'
    echo "==> ACTION NEEDED: approve the Windows signing request ($policy) in SignPath: $url"
}

# Follow a tag push for the released commit, allowing five minutes of host/GitHub clock skew.
# Approval means the gated job left waiting; Desktop additionally waits for its conclusion.
# Args: workflow, tag, timeout, interval, gated job, commit, push time (UTC), wait for completion.
approve_workflow_deployments() (
    local workflow="$1" tag="$2" timeout="$3" interval="$4" follow_job="$5"
    local commit="$6" pushed_at="$7" wait_for_completion="${8:-false}"
    local deadline=$((SECONDS + timeout)) next_progress=$((SECONDS + 60)) run_id=""
    local url="https://github.com/AndBible/and-bible/actions/workflows/$workflow"
    local run_status="" job_state="" deployments="" approved="" started="" denied_warned="" lookup_warned=""
    local error_file error="" eid can_approve args ids approved_ids=" "
    error_file=$(mktemp) || return 1
    trap 'rm -f "$error_file"' EXIT

    # Separate successful stdout from diagnostics; one stderr file belongs to this waiter.
    approval_lookup() {
        local target="$1" endpoint="$2" query="$3" response=""
        if response=$(gh api --method GET "$endpoint" --jq "$query" 2>"$error_file"); then
            printf -v "$target" '%s' "$response"
            return 0
        fi
        error=$(< "$error_file")
        if [[ "$error" =~ HTTP[[:space:]](401|404) ||
            ( "$error" =~ HTTP[[:space:]]403 && ! "$error" =~ [Rr][Aa][Tt][Ee].?[Ll][Ii][Mm][Ii][Tt] ) ||
            ( -z "$run_id" && "$error" =~ HTTP[[:space:]]422 ) ]]; then
            echo "WARNING: Deployment approval lookup failed for $workflow ($tag): ${error//$'\n'/ }. Check: $url" >&2
            exit 1
        fi
        if [[ -z "$lookup_warned" ]]; then
            echo "WARNING: Deployment approval lookup failed for $workflow ($tag); retrying until the deadline. Check: $url" >&2
            lookup_warned=1
        fi
        return 1
    }

    echo "Waiting for $workflow run of $tag and gated job $follow_job..."
    while (( SECONDS < deadline )); do
        if (( SECONDS >= next_progress )); then
            echo "Still waiting for $workflow ($tag), job $follow_job. Check: $url"
            next_progress=$((SECONDS + 60))
        fi
        if [[ -z "$run_id" ]]; then
            approval_lookup run_id "repos/{owner}/{repo}/actions/workflows/$workflow/runs?branch=$tag&event=push&per_page=100" \
                "[.workflow_runs[] | select(.head_sha == \"$commit\" and .head_branch == \"$tag\" and .event == \"push\" and .created_at >= (\"$pushed_at\" | fromdateiso8601 - 300 | todateiso8601))] | max_by(.created_at) | .id // empty" || true
            [[ -z "$run_id" ]] || url="https://github.com/AndBible/and-bible/actions/runs/$run_id"
        fi
        # Read jobs AFTER run status, so a just-completed run has fresh job evidence.
        if [[ -n "$run_id" ]] &&
            approval_lookup run_status "repos/{owner}/{repo}/actions/runs/$run_id" '"\(.status) \(.conclusion)"' &&
            approval_lookup job_state "repos/{owner}/{repo}/actions/runs/$run_id/jobs" ".jobs[] | select(.name == \"$follow_job\") | \"\\(.status) \\(.conclusion)\""; then
            if [[ "$job_state" == queued* || "$job_state" == in_progress* || "$job_state" == 'completed success' ]]; then
                if [[ -z "$approved" ]]; then
                    approved=1
                    echo "Deployment approved for $workflow run $run_id ($follow_job left waiting)"
                    [[ "$wait_for_completion" == true ]] || return 0
                fi
                if [[ "$job_state" == in_progress* && -z "$started" ]]; then
                    started=1
                    signpath_approval_reminder
                fi
            fi
            if [[ "$job_state" == completed* || "$run_status" == completed* ]]; then
                local terminal_state="$run_status"
                [[ "$job_state" != completed* ]] || terminal_state="$job_state"
                if [[ -n "$approved" ]]; then
                    echo "$follow_job: ${terminal_state#completed } ($url)"
                    [[ "$job_state" == 'completed success' ]]
                    return
                fi
                local not_run=""
                [[ "$job_state" != 'completed skipped' && "$job_state" != waiting* ]] || not_run=" without the gated job running"
                echo "Run/job completed (${terminal_state#completed })$not_run: $workflow ($tag), $follow_job. Check: $url" >&2
                return 1
            fi
            if approval_lookup deployments "repos/{owner}/{repo}/actions/runs/$run_id/pending_deployments" '.[] | "\(.environment.id) \(.current_user_can_approve == true)"'; then
                args=(); ids=""
                while read -r eid can_approve; do
                    [[ -n "$eid" && "$approved_ids" != *" $eid "* ]] || continue
                    if [[ "$can_approve" == true ]]; then
                        args+=(-F "environment_ids[]=$eid"); ids+=" $eid "
                    elif [[ -z "$denied_warned" ]]; then
                        echo "WARNING: Current user cannot approve a pending deployment for $workflow ($tag). Check: $url" >&2
                        denied_warned=1
                    fi
                done <<< "$deployments"
                if (( ${#args[@]} )); then
                    if error=$(gh api "repos/{owner}/{repo}/actions/runs/$run_id/pending_deployments" --method POST "${args[@]}" \
                        -f state=approved -f comment="Approved via github-release script" 2>&1 >/dev/null); then
                        approved_ids+="$ids"
                    else
                        echo "Deployment approval POST failed; retrying: ${error//$'\n'/ }. Check: $url" >&2
                    fi
                fi
            fi
        fi
        sleep "$interval"
    done
    local detail=""
    [[ -z "$approved" || "$job_state" != queued* ]] || detail=" Deployment approved; $follow_job is waiting for a runner."
    echo "WARNING: Deployment approval/job wait for $workflow ($tag) exceeded $timeout seconds.$detail ACTION NEEDED: check manually: $url" >&2
    return 1
)

# Reports the outcome of the Desktop run's windows-store job (the Microsoft Store submission of a beta-* or production-*
# tag; there is none for test-* tags). Information only: the job is independent of the GitHub release, so this prints a
# line or a warning and always returns 0; a Store failure never changes the script's exit status. The job's own
# environment approval is given by approve_workflow_deployments (same environment as windows-sign).
# Args: tag, commit, push time (UTC), timeout seconds (default 1800), poll interval (default 30).
report_store_result() (
    local tag="$1" commit="$2" pushed_at="$3" timeout="${4:-1800}" interval="${5:-30}"
    local target kind="" run_id="" published_by="" state="" url="https://github.com/AndBible/and-bible/actions/workflows/desktop.yml"
    local partner_center="https://partner.microsoft.com/dashboard/products/9MZ52K1LQRBZ/overview"
    local deadline=$((SECONDS + timeout))
    case "$tag" in
        beta-*) kind=beta ;;
        production-*) kind=production ;;
        *) return 0 ;;
    esac
    while :; do
        if [[ -z "$run_id" ]]; then
            run_id=$(gh api --method GET "repos/{owner}/{repo}/actions/workflows/desktop.yml/runs?branch=$tag&event=push&per_page=100" \
                --jq "[.workflow_runs[] | select(.head_sha == \"$commit\" and .head_branch == \"$tag\" and .event == \"push\" and .created_at >= (\"$pushed_at\" | fromdateiso8601 - 300 | todateiso8601))] | max_by(.created_at) | .id // empty" 2>/dev/null || true)
            [[ -z "$run_id" ]] || url="https://github.com/AndBible/and-bible/actions/runs/$run_id"
        fi
        if [[ -n "$run_id" ]]; then
            state=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                --jq '.jobs[] | select(.name == "windows-store") | "\(.status) \(.conclusion)"' 2>/dev/null || true)
            case "$state" in
                "completed success")
                    # Task 3's windows-store job marks a version the beta tag already made public with a step named
                    # "Already published by beta-<n>"; there is no submission to review then.
                    published_by=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                        --jq '.jobs[] | select(.name == "windows-store") | .steps[] | select((.name | ascii_downcase | startswith("already published by beta-")) and .conclusion == "success") | .name | ascii_downcase | ltrimstr("already published by ")' 2>/dev/null | head -n 1 || true)
                    if [[ "$kind" == production && -n "$published_by" ]]; then
                        echo "Store: production version already public (published by $published_by)"
                    elif [[ "$kind" == beta ]]; then
                        # Unset means none, as in the workflow; an unreadable variable (gh also fails for a variable that is not set) keeps the neutral line.
                        if target=$(gh variable get WINDOWS_STORE_BETA_TARGET --env "And Bible Builds" 2>/dev/null); then
                            case "${target:-none}" in
                                none) echo "Store: beta not submitted (WINDOWS_STORE_BETA_TARGET is none or unset; only production tags go to the Store)" ;;
                                public) echo "Store: public beta submitted and committed (live for everyone after certification; no further step)" ;;
                                flight) echo "Store: Beta flight submitted (it goes live after certification; no further step)" ;;
                                *) echo "Store: beta submitted and committed (WINDOWS_STORE_BETA_TARGET is '$target'; goes live after certification, no further step)" ;;
                            esac
                        else
                            echo "Store: beta target WINDOWS_STORE_BETA_TARGET could not be read (none or unset: nothing was submitted; public: submitted and committed, live for everyone after certification; flight: the Beta flight submitted)"
                        fi
                    else
                        echo "Store: production submission committed (live for everyone after certification; no further step; status in Partner Center: $partner_center)"
                    fi
                    return 0 ;;
                completed*)
                    echo "WARNING: Store: the windows-store job ended '${state#completed }'; the GitHub release is not affected. Run: $url" >&2
                    return 0 ;;
            esac
        fi
        if (( SECONDS >= deadline )); then
            echo "WARNING: Store: the windows-store job did not finish within $timeout seconds (${state:-not found}); check the run: $url" >&2
            return 0
        fi
        sleep "$interval"
    done
)

# Approves the deployment the Desktop run's flathub-update job waits for. It uses the environment "And Bible Builds" like
# windows-sign, but asks only after the flatpak build (up to two hours) finished, long after approve_workflow_deployments
# approved that environment, so it needs its own, later approval. Only beta-* and production-* tags have the job.
# Returns 0 once the job left waiting, 1 (with a warning) on timeout or lookup failure; the caller ignores the status:
# a Flathub problem never changes the release.
# Args: tag, commit, push time (UTC), timeout seconds (default 14400), poll interval (default 30).
approve_flathub_deployment() (
    local tag="$1" commit="$2" pushed_at="$3" timeout="${4:-14400}" interval="${5:-30}" job="${6:-flathub-update}" label="${7:-Flathub}"
    local run_id="" state="" run_status="" deployments="" eid can_approve args
    local url="https://github.com/AndBible/and-bible/actions/workflows/desktop.yml"
    local deadline=$((SECONDS + timeout)) post_warned=""
    case "$tag" in
        beta-*|production-*) ;;
        *) return 0 ;;
    esac
    while (( SECONDS < deadline )); do
        if [[ -z "$run_id" ]]; then
            run_id=$(gh api --method GET "repos/{owner}/{repo}/actions/workflows/desktop.yml/runs?branch=$tag&event=push&per_page=100" \
                --jq "[.workflow_runs[] | select(.head_sha == \"$commit\" and .head_branch == \"$tag\" and .event == \"push\" and .created_at >= (\"$pushed_at\" | fromdateiso8601 - 300 | todateiso8601))] | max_by(.created_at) | .id // empty" 2>/dev/null || true)
            [[ -z "$run_id" ]] || url="https://github.com/AndBible/and-bible/actions/runs/$run_id"
        fi
        if [[ -n "$run_id" ]]; then
            state=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                --jq ".jobs[] | select(.name == \"$job\") | \"\(.status) \(.conclusion)\"" 2>/dev/null || true)
            run_status=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id" --jq '.status' 2>/dev/null || true)
            case "$state" in
                "completed skipped"*)
                    # The flatpak job failed, so the update job never ran: nothing to approve.
                    echo "$label: the run ended without a $job approval ($url)" >&2
                    return 1 ;;
                queued*|in_progress*|completed*)
                    echo "$label deployment approved ($job: ${state%% *})"
                    return 0 ;;
                waiting*)
                    deployments=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/pending_deployments" \
                        --jq '.[] | "\(.environment.id) \(.current_user_can_approve == true)"' 2>/dev/null || true)
                    args=()
                    while read -r eid can_approve; do
                        [[ -n "$eid" && "$can_approve" == true ]] && args+=(-F "environment_ids[]=$eid")
                    done <<< "$deployments"
                    if (( ${#args[@]} )); then
                        if ! gh api "repos/{owner}/{repo}/actions/runs/$run_id/pending_deployments" --method POST "${args[@]}" \
                            -f state=approved -f comment="Approved via github-release script" > /dev/null 2>&1 && [[ -z "$post_warned" ]]; then
                            echo "WARNING: $label: the deployment approval POST failed; retrying. Check: $url" >&2
                            post_warned=1
                        fi
                    elif [[ -z "$post_warned" ]]; then
                        echo "WARNING: $label: the $job job waits for an approval this user cannot give. Check: $url" >&2
                        post_warned=1
                    fi ;;
            esac
            # The run ended without the job ever waiting (for example the flatpak build failed): nothing to approve.
            if [[ "$run_status" == completed && -z "$state" ]] || [[ "$state" == "completed"* ]]; then
                echo "$label: the run ended without a $job approval ($url)" >&2
                return 1
            fi
        fi
        sleep "$interval"
    done
    echo "WARNING: $label: $job was not approved within $timeout seconds; approve it by hand: $url" >&2
    return 1
)

# Prints the outcome of the Desktop run's snap-publish job (Snap Store upload of a beta-* or production-* tag; only when
# SNAP_ENABLED is true): "Snap: <channel> revision <n>" from the job's own "Snap published:" log line. Warnings only;
# always returns 0 (a store problem never changes the release).
# Usage: report_snap_result <tag> <commit> <pushed_at> [timeout_s] [interval_s]
report_snap_result() (
    local tag="$1" commit="$2" pushed_at="$3" timeout="${4:-2400}" interval="${5:-30}"
    local run_id="" state="" jid="" line="" url="https://github.com/AndBible/and-bible/actions/workflows/desktop.yml"
    local deadline=$((SECONDS + timeout))
    case "$tag" in
        beta-*|production-*) ;;
        *) return 0 ;;
    esac
    while :; do
        if [[ -z "$run_id" ]]; then
            run_id=$(gh api --method GET "repos/{owner}/{repo}/actions/workflows/desktop.yml/runs?branch=$tag&event=push&per_page=100" \
                --jq "[.workflow_runs[] | select(.head_sha == \"$commit\" and .head_branch == \"$tag\" and .event == \"push\" and .created_at >= (\"$pushed_at\" | fromdateiso8601 - 300 | todateiso8601))] | max_by(.created_at) | .id // empty" 2>/dev/null || true)
            [[ -z "$run_id" ]] || url="https://github.com/AndBible/and-bible/actions/runs/$run_id"
        fi
        if [[ -n "$run_id" ]]; then
            state=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                --jq '.jobs[] | select(.name == "snap-publish") | "\(.status) \(.conclusion)"' 2>/dev/null || true)
            case "$state" in
                "completed success")
                    jid=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                        --jq '.jobs[] | select(.name == "snap-publish") | .id' 2>/dev/null | head -n 1)
                    line=$([[ -z "$jid" ]] || gh api "repos/{owner}/{repo}/actions/jobs/$jid/logs" 2>/dev/null | grep -oE 'Snap published: [a-z]+ revision [0-9a-z]+' | head -n 1 || true)
                    if [[ -n "$line" ]]; then echo "Snap: ${line#Snap published: }"
                    else echo "WARNING: Snap: the snap-publish job succeeded but its revision line was not found; check the run: $url" >&2; fi
                    return 0 ;;
                completed*)
                    echo "WARNING: Snap: the snap-publish job ended '${state#completed }'; the GitHub release is not affected. Run: $url" >&2
                    return 0 ;;
            esac
        fi
        if (( SECONDS >= deadline )); then
            echo "WARNING: Snap: the snap-publish job did not finish within $timeout seconds (${state:-not found}); check the run: $url" >&2
            return 0
        fi
        sleep "$interval"
    done
)

# A separate watchdog bounds the optional GitHub calls on Linux and macOS, even if gh handles SIGALRM itself.
bounded_gh() (
    local limit="$1"; shift
    perl -e '
        my $limit = shift;
        my $pid = fork();
        exit 127 unless defined $pid;
        if (!$pid) { exec @ARGV or exit 127; }
        $SIG{ALRM} = sub { kill "KILL", $pid; waitpid $pid, 0; exit 124; };
        alarm $limit;
        waitpid $pid, 0;
        my $status = $?;
        alarm 0;
        exit(($status & 127) ? 128 + ($status & 127) : $status >> 8);
    ' "$limit" "${GH:-gh}" "$@"
)

# The official Flatpak and apt repositories each publish one asset of the production release. Wait for that public
# asset, then start the repository's publish workflow without waiting for deployment. Failures never change the release
# status. The last word of the asset description is its short name.
# Usage: publish_package_repository <label> <repo> <asset> <asset description> <tag> [timeout_s=1800] [interval_s=30]
publish_package_repository() (
    local label="$1" repo="$2" asset="$3" description="$4" tag="$5" timeout="${6:-1800}" interval="${7:-30}"
    [[ "$tag" =~ ^production-[1-9][0-9]*$ ]] || return 0

    local workflow=publish.yml deadline=$((SECONDS + timeout)) remaining ready="" dispatched_at run_url response error_file read_error=""
    local -a dispatch=(workflow run "$workflow" -R "$repo" -f "tag=$tag")
    if ! error_file=$(mktemp 2>/dev/null); then
        printf 'WARNING: %s: could not create a temporary file. Once the asset is available, run: gh %s\n' "$label" "${dispatch[*]}" >&2
        return 0
    fi
    trap 'rm -f "$error_file"' EXIT
    if (( timeout > 0 )); then
        printf 'Waiting up to %s seconds for the published %s (Ctrl-C skips %s; if you skip it, run once the %s is published: gh %s)\n' \
            "$timeout" "$description" "$label" "${description##* }" "${dispatch[*]}"
    fi
    while :; do
        remaining=$((deadline - SECONDS))
        (( timeout == 0 )) && remaining=10
        (( remaining > 0 )) || break
        if response=$(bounded_gh "$remaining" api --method GET "repos/{owner}/{repo}/releases/tags/$tag" \
            --jq ".draft == false and .prerelease == false and any(.assets[]; .name == \"$asset\" and .state == \"uploaded\")" \
            2>"$error_file"); then
            read_error=""
            if [[ "$response" == true ]] && (( timeout == 0 || SECONDS < deadline )); then
                ready=1
                break
            fi
        elif grep -q 'HTTP 404' "$error_file"; then
            read_error=""
        else
            read_error=1
        fi
        (( timeout == 0 )) && break
        remaining=$((deadline - SECONDS))
        (( remaining > 0 )) || break
        sleep "$((interval < remaining ? interval : remaining))" || break
    done
    if [[ -z "$ready" ]]; then
        if [[ -n "$read_error" ]]; then
            printf 'WARNING: %s: could not check the published release. Once the asset is available, run: gh %s\n' "$label" "${dispatch[*]}" >&2
        else
            printf 'WARNING: %s: %s is not on the published release. Once it is available, run: gh %s\n' \
                "$label" "$asset" "${dispatch[*]}" >&2
        fi
        return 0
    fi

    # The skew window can contain earlier runs for this tag. Record them before dispatch so a run
    # already visible in GitHub is not reported as the receipt while the new run is still indexing.
    local runs_endpoint="repos/$repo/actions/workflows/$workflow/runs?event=workflow_dispatch&per_page=30"
    local run_match=".workflow_runs[] | select(.display_title == \"Publish $tag\")"
    local previous_runs
    previous_runs=$(bounded_gh 10 api --method GET "$runs_endpoint" --jq "[$run_match | .html_url]" 2>/dev/null) || previous_runs=""
    dispatched_at=$(date -u +%Y-%m-%dT%H:%M:%SZ) || dispatched_at=""
    if ! response=$(bounded_gh 30 "${dispatch[@]}" 2>/dev/null); then
        printf 'WARNING: %s: could not dispatch %s. Check Actions before retrying: gh %s\n' "$label" "$workflow" "${dispatch[*]}" >&2
        return 0
    fi
    if [[ "$response" =~ ^https://github\.com/$repo/actions/runs/[0-9]+$ ]]; then
        printf '%s: %s\n' "$label" "$response"
        return 0
    fi
    deadline=$((SECONDS + 60))
    while [[ -n "$dispatched_at" && -n "$previous_runs" ]]; do
        remaining=$((deadline - SECONDS))
        (( remaining > 0 )) || break
        if run_url=$(bounded_gh "$remaining" api --method GET "$runs_endpoint" \
            --jq "[$run_match | select(.created_at >= (\"$dispatched_at\" | fromdateiso8601 - 300 | todateiso8601)) | .html_url | select(. as \$url | $previous_runs | index(\$url) == null)] | if length == 1 then .[0] else empty end" \
            2>/dev/null) && (( SECONDS < deadline )) && [[ "$run_url" =~ ^https://github\.com/$repo/actions/runs/[0-9]+$ ]]; then
            # GitHub can index an earlier dispatch late, so a lookup is not a receipt.
            printf '%s: started; possible run: %s\n' "$label" "$run_url"
            return 0
        fi
        remaining=$((deadline - SECONDS))
        (( remaining > 0 )) || break
        sleep "$((interval < remaining ? interval : remaining))" || break
    done
    printf '%s: started; see https://github.com/%s/actions\n' "$label" "$repo"
    return 0
)

# Publish to the enabled package repositories, Flatpak first. They share one time limit: when an asset is missing, the
# second one checks once instead of waiting for the full time again. Failures never change the release status.
# Usage: publish_package_repositories <flatpak: true|false> <apt: true|false> <tag> <timeout_s>
publish_package_repositories() {
    local flatpak="$1" apt="$2" tag="$3" timeout="$4" deadline=$((SECONDS + $4)) remaining
    if [[ "$flatpak" == true ]]; then
        publish_package_repository Flatpak AndBible/flatpak "andbible-desktop-$tag-linux-x64.tar.gz" 'Linux tarball' \
            "$tag" "$timeout" || true
    fi
    if [[ "$apt" == true ]]; then
        remaining=$((deadline - SECONDS))
        publish_package_repository Apt AndBible/deb "andbible-desktop-$tag-amd64.deb" 'Debian package' \
            "$tag" "$((remaining >= 10 ? remaining : 0))" || true  # 0 is one check of up to 10 seconds
    fi
}

# True when the repository variable <switch> is "true"; otherwise prints why the publish is skipped.
# Usage: package_repository_enabled <label> <switch> <asset description> <manual command>
package_repository_enabled() {
    local label="$1" switch="$2" description="$3" manual="$4" value
    # Listing distinguishes an unset variable from a failed lookup (get errors in both cases).
    if ! value=$(bounded_gh 10 variable list --json name,value \
        --jq ".[] | select(.name == \"$switch\") | .value" 2>/dev/null); then
        printf 'WARNING: %s: could not read %s. Once the %s is published, run: %s\n' "$label" "$switch" "$description" "$manual" >&2
        return 1
    fi
    [[ "$value" != true ]] || return 0
    echo "$label: disabled ($switch not true)"
    return 1
}

# Prints the Flathub update pull request that the desktop workflow's flathub-update job opened for a beta-* or
# production-* tag: "Flathub: <PR url> (beta|stable)", with a hint when it still needs a merge click. Warnings only;
# the return code is always 0 (a Flathub problem never changes the release).
# Usage: report_flathub_result <tag> <commit> <pushed_at> [timeout_s] [interval_s]
report_flathub_result() (
    # flathub_job_log_says_up_to_date <run id>: the job's "already up to date" no-op (logged, exit 0, no PR); false when unreadable.
    flathub_job_log_says_up_to_date() {
        local jid
        jid=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$1/jobs" \
            --jq '.jobs[] | select(.name == "flathub-update") | .id' 2>/dev/null | head -n 1)
        [[ -n "$jid" ]] && gh api "repos/{owner}/{repo}/actions/jobs/$jid/logs" 2>/dev/null | grep -q 'already up to date for'
    }
    local tag="$1" commit="$2" pushed_at="$3" timeout="${4:-1800}" interval="${5:-30}"
    local channel="" run_id="" state="" pr="" pr_state="" auto=""
    local repo=flathub/org.andbible.AndBible
    local url="https://github.com/AndBible/and-bible/actions/workflows/desktop.yml"
    local deadline=$((SECONDS + timeout))
    case "$tag" in
        beta-*) channel=beta ;;
        production-*) channel=stable ;;
        *) return 0 ;;
    esac
    while :; do
        if [[ -z "$run_id" ]]; then
            run_id=$(gh api --method GET "repos/{owner}/{repo}/actions/workflows/desktop.yml/runs?branch=$tag&event=push&per_page=100" \
                --jq "[.workflow_runs[] | select(.head_sha == \"$commit\" and .head_branch == \"$tag\" and .event == \"push\" and .created_at >= (\"$pushed_at\" | fromdateiso8601 - 300 | todateiso8601))] | max_by(.created_at) | .id // empty" 2>/dev/null || true)
            [[ -z "$run_id" ]] || url="https://github.com/AndBible/and-bible/actions/runs/$run_id"
        fi
        if [[ -n "$run_id" ]]; then
            state=$(gh api --method GET "repos/{owner}/{repo}/actions/runs/$run_id/jobs" \
                --jq '.jobs[] | select(.name == "flathub-update") | "\(.status) \(.conclusion)"' 2>/dev/null || true)
            case "$state" in
                "completed success")
                    pr=$(gh pr list -R "$repo" --head "update-$tag" --state all --json url,state,autoMergeRequest \
                        --jq '.[0] // empty | "\(.url) \(.state) \(.autoMergeRequest != null)"' 2>/dev/null || true)
                    if [[ -z "$pr" ]] && flathub_job_log_says_up_to_date "$run_id"; then
                        echo "Flathub: no change ($channel): the Flathub repository is already up to date"
                    elif [[ -z "$pr" ]]; then
                        echo "WARNING: Flathub: the flathub-update job succeeded but no pull request update-$tag was found in $repo; check the run: $url" >&2
                    else
                        read -r pr pr_state auto <<< "$pr"
                        echo "Flathub: $pr ($channel)"
                        if [[ "$pr_state" == OPEN && "$auto" != true ]]; then
                            echo "Flathub: auto-merge is not enabled; merge the pull request by hand once Flathub's test build passes"
                        fi
                    fi
                    return 0 ;;
                completed*)
                    echo "WARNING: Flathub: the flathub-update job ended '${state#completed }'; the GitHub release is not affected. Run: $url" >&2
                    return 0 ;;
            esac
        fi
        if (( SECONDS >= deadline )); then
            echo "WARNING: Flathub: the flathub-update job did not finish within $timeout seconds (${state:-not found}); check the run: $url" >&2
            return 0
        fi
        sleep "$interval"
    done
)

# Retry wrapper for GPG/network operations that may fail due to YubiKey timeout
# Usage: retry_command <description> <command...>
retry_command() {
    local desc="$1"
    shift
    local max_retries=3
    local attempt=1
    while true; do
        if "$@"; then
            return 0
        fi
        if [[ $attempt -ge $max_retries ]]; then
            echo -e "${RED}$desc failed after $max_retries attempts.${NC}"
            return 1
        fi
        echo -e "${YELLOW}$desc failed (attempt $attempt/$max_retries). Touch YubiKey and press Enter to retry...${NC}"
        read -r
        attempt=$((attempt + 1))
    done
}


KIND=production
COMMIT_ARG=""
DRY=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --beta) [[ "$KIND" == production ]] || { echo -e "${RED}Error: --beta and --test cannot be combined${NC}"; exit 1; }; KIND=beta; shift ;;
        --test) [[ "$KIND" == production ]] || { echo -e "${RED}Error: --beta and --test cannot be combined${NC}"; exit 1; }; KIND=test; shift ;;
        --commit) [[ $# -ge 2 && -n "$2" ]] || { echo -e "${RED}Error: --commit needs a value${NC}"; exit 1; }; COMMIT_ARG="$2"; shift 2 ;;
        --dry-run) DRY=true; shift ;;
        *) echo -e "${RED}Error: Unknown argument: $1${NC}"; exit 1 ;;
    esac
done
GH="${GH:-gh}"
REMOTE="${GIT_REMOTE:-origin}"
die() { echo -e "${RED}Error: $*${NC}" >&2; exit 1; }

REPO_ROOT=$(git rev-parse --show-toplevel)
cd "$REPO_ROOT"
CHANGELOG_DIR="fastlane/metadata/android/en-US/changelogs"

# Reads key $2 of version.properties at commit $1 (trimmed like lib-version.sh).
prop_at() {
    local line val
    line=$(git show "$1:version.properties" | grep -m1 "^$2=") || return 1
    val="${line#*=}"
    val="${val#"${val%%[![:space:]]*}"}"
    printf '%s\n' "${val%"${val##*[![:space:]]}"}"
}

# 1. The commit.
if [[ -n "$COMMIT_ARG" ]]; then
    COMMIT=$(git rev-parse --verify --quiet "$COMMIT_ARG^{commit}") || die "no commit '$COMMIT_ARG'"
else
    HEAD_CODE=$(prop_at HEAD versionCode) || die "no versionCode in version.properties at HEAD"
    COMMIT=$(git rev-parse --verify --quiet "refs/tags/internal-$HEAD_CODE^{commit}") \
        || die "no local tag internal-$HEAD_CODE; pass the commit the internal release built: COMMIT=<sha> (its summary prints the command)"
fi
git merge-base --is-ancestor "$COMMIT" HEAD || die "commit ${COMMIT:0:10} is not an ancestor of HEAD; check out the branch that carries it"

# 2. Version, suffix and changelog at that commit.
CODE=$(prop_at "$COMMIT" versionCode) || die "no versionCode at ${COMMIT:0:10}"
[[ "$CODE" =~ ^[1-9][0-9]*$ ]] || die "versionCode '$CODE' at ${COMMIT:0:10} is not a canonical positive integer"
MM=$(prop_at "$COMMIT" versionMajorMinor) || die "no versionMajorMinor at ${COMMIT:0:10}"
SUFFIX=$(prop_at "$COMMIT" versionNameSuffix || true)
case "$KIND" in
    beta) [[ "$SUFFIX" == -beta || -z "$SUFFIX" ]] || die "a beta release needs versionNameSuffix=-beta or an empty one at ${COMMIT:0:10} (found '$SUFFIX')" ;;
    production) [[ -z "$SUFFIX" ]] || die "a production release needs an empty versionNameSuffix at ${COMMIT:0:10} (found '$SUFFIX'); use --beta or --test" ;;
esac
git cat-file -e "$COMMIT:$CHANGELOG_DIR/$CODE.txt" 2>/dev/null || die "no changelog $CHANGELOG_DIR/$CODE.txt at ${COMMIT:0:10}"
if [[ "$KIND" == test ]]; then
    RELEASE_NAME="$MM.$CODE-test"   # CI builds a test-X tag with -PversionNameSuffix=-test (build-apk.yml)
    TAG_NAME="test-$CODE"; TAG_MESSAGE="Test release $RELEASE_NAME"
elif [[ "$KIND" == beta ]]; then
    RELEASE_NAME="$MM.$CODE$SUFFIX"
    TAG_NAME="beta-$CODE"; TAG_MESSAGE="Beta release $RELEASE_NAME"
else
    RELEASE_NAME="$MM.$CODE"
    TAG_NAME="production-$CODE"; TAG_MESSAGE="Release $RELEASE_NAME"
fi

# 3. The tag must be new, locally and on the remote.
git rev-parse --verify --quiet "refs/tags/$TAG_NAME" >/dev/null && die "tag $TAG_NAME already exists locally"
if REMOTE_TAGS=$(git ls-remote --tags "$REMOTE" "refs/tags/$TAG_NAME" 2>/dev/null); then
    [[ -z "$REMOTE_TAGS" ]] || die "tag $TAG_NAME already exists on $REMOTE"
else
    echo -e "${YELLOW}Warning: could not list the tags of $REMOTE; the push will tell.${NC}"
fi

# Production also publishes the F-Droid tag (the same name `make fdroid-release` creates), so it is not a host step of
# its own; `make fdroid-release` stays for a manual tag at HEAD.
FDROID_TAG=""
[[ "$KIND" != production ]] || FDROID_TAG="v$RELEASE_NAME-fdroid"

echo -e "${GREEN}GitHub $KIND release $RELEASE_NAME${NC}"
echo "  commit:    $(git log -1 --format='%h %s' "$COMMIT")"
echo "  tag:       $TAG_NAME"
AHEAD=$(git rev-list --count "$COMMIT"..HEAD)
[[ "$AHEAD" == 0 ]] || echo "  note:      HEAD is $AHEAD commit(s) ahead; they are pushed with the branch but not released"
echo "  changelog: $CHANGELOG_DIR/$CODE.txt"
echo "=========================="
git show "$COMMIT:$CHANGELOG_DIR/$CODE.txt"
echo "=========================="
if [[ "$DRY" == true ]]; then
    echo "[dry-run] git tag -a $TAG_NAME ${COMMIT:0:10}; git push $REMOTE; git push $REMOTE $TAG_NAME"
    [[ -z "$FDROID_TAG" ]] || echo "[dry-run] git tag -a $FDROID_TAG ${COMMIT:0:10}; git push $REMOTE $FDROID_TAG (unless it exists)"
    exit 0
fi

# 4. Tag and push.
if [[ "$KIND" == test ]]; then
    push_response=y
else
    echo -e "${YELLOW}Tag ${COMMIT:0:10} as $TAG_NAME and push the branch and the tag to GitHub? (y/n)${NC}"
    read -r push_response
fi
[[ "$push_response" =~ ^[Yy]$ ]] || { echo "Aborted; nothing was tagged or pushed."; exit 1; }
git tag -a "$TAG_NAME" -m "$TAG_MESSAGE" "$COMMIT"
echo -e "${GREEN}✓ Tag $TAG_NAME created${NC}"
retry_command "Push to GitHub" git push "$REMOTE"
# Capture before pushing: the workflow may be registered before git push returns.
TAG_PUSHED_AT=$(date -u +%Y-%m-%dT%H:%M:%SZ)
retry_command "Push tag to GitHub" git push "$REMOTE" "$TAG_NAME"
echo -e "${GREEN}✓ Branch and tag pushed${NC}"
if [[ -n "$FDROID_TAG" ]]; then
    # Never fatal (set -e is on): the release itself (CI approvals, signing) must go on, so the tag and its push are one
    # tested condition. `make fdroid-release` is no fallback: it tags HEAD and fails on an existing tag.
    FDROID_HAND="git tag -a $FDROID_TAG -m 'F-Droid release $RELEASE_NAME' ${COMMIT:0:10} && git push $REMOTE $FDROID_TAG"
    if git rev-parse --verify --quiet "refs/tags/$FDROID_TAG" >/dev/null || [[ -n "$(git ls-remote --tags "$REMOTE" "refs/tags/$FDROID_TAG" 2>/dev/null)" ]]; then
        echo -e "${YELLOW}Note: F-Droid tag $FDROID_TAG already exists; not touched. To move it to ${COMMIT:0:10} by hand: git tag -d $FDROID_TAG; git push $REMOTE --delete $FDROID_TAG; then $FDROID_HAND${NC}"
    elif git tag -a "$FDROID_TAG" -m "F-Droid release $RELEASE_NAME" "$COMMIT"; then
        if git push "$REMOTE" "$FDROID_TAG"; then
            echo -e "${GREEN}✓ F-Droid tag $FDROID_TAG pushed${NC}"
        else
            echo -e "${YELLOW}WARNING: F-Droid tag $FDROID_TAG was created locally but not pushed; push it by hand: git push $REMOTE $FDROID_TAG${NC}" >&2
        fi
    else
        echo -e "${YELLOW}WARNING: F-Droid tag $FDROID_TAG could not be created; do it by hand: $FDROID_HAND${NC}" >&2
    fi
fi

# 5. Approve the deployments the tag's CI runs wait for (environment "And Bible Builds" needs approval). The Desktop
# workflow's windows-sign job (SignPath) asks only after the ~20 minute Windows build, so its waiter runs in the
# background while the APK approval and the release cleanup go on; the script waits for it at the end.
DESKTOP_WAITER_PID=""
FLATHUB_WAITER_PID=""
# Flathub automation is parked: the flathub-update job runs only when the repository variable FLATHUB_ENABLED is "true".
# A failed lookup counts as disabled.
FLATHUB_ENABLED_VALUE=$(command "$GH" variable get FLATHUB_ENABLED 2>/dev/null || true)
FLATHUB_ON=false
[[ "$FLATHUB_ENABLED_VALUE" == true ]] && FLATHUB_ON=true
# Snap Store publishing is gated the same way by the repository variable SNAP_ENABLED (the snap build itself always runs).
SNAP_WAITER_PID=""
SNAP_ENABLED_VALUE=$(command "$GH" variable get SNAP_ENABLED 2>/dev/null || true)
SNAP_ON=false
[[ "$SNAP_ENABLED_VALUE" == true ]] && SNAP_ON=true
if command -v "$GH" >/dev/null 2>&1; then
    gh() { command "$GH" "$@"; }   # `command`: never this function itself when GH=gh
    approve_workflow_deployments desktop.yml "$TAG_NAME" 14400 30 windows-sign "$COMMIT" "$TAG_PUSHED_AT" true \
        > >(sed -u 's/^/[Windows signing] /') 2>&1 &
    DESKTOP_WAITER_PID=$!
    echo "Windows signing approval runs in the background; the script waits for it at the end."
    # flathub-update asks for its own approval only after the flatpak build, so it gets its own, later waiter.
    case "$FLATHUB_ON:$TAG_NAME" in
        true:beta-*|true:production-*)
            approve_flathub_deployment "$TAG_NAME" "$COMMIT" "$TAG_PUSHED_AT" 14400 30 \
                > >(sed -u 's/^/[Flathub] /') 2>&1 &
            FLATHUB_WAITER_PID=$!
            echo "Flathub deployment approval runs in the background too." ;;
    esac
    # snap-publish asks for its own approval after the snap build, so it gets a waiter too. Both waiters approve the
    # same "And Bible Builds" environment, so approving one approves both; harmless.
    case "$SNAP_ON:$TAG_NAME" in
        true:beta-*|true:production-*)
            approve_flathub_deployment "$TAG_NAME" "$COMMIT" "$TAG_PUSHED_AT" 14400 30 snap-publish Snap \
                > >(sed -u 's/^/[Snap] /') 2>&1 &
            SNAP_WAITER_PID=$!
            echo "Snap Store deployment approval runs in the background too." ;;
    esac
    if ! approve_workflow_deployments build-apk.yml "$TAG_NAME" 900 5 build "$COMMIT" "$TAG_PUSHED_AT"; then
        echo -e "${YELLOW}WARNING: APK deployment approval failed; the release needs manual attention at the URL above.${NC}" >&2
    fi

    # Keep only the most recent test release.
    if [[ "$KIND" == test ]]; then
        echo "Cleaning up old test releases (keeping only the most recent)..."
        OLD_RELEASES=$(gh release list --limit 200 --json tagName \
            --jq '[.[] | select(.tagName | startswith("test-"))] | .[1:] | .[].tagName' 2>/dev/null || echo "")
        while IFS= read -r tag; do
            [[ -n "$tag" ]] || continue
            echo "  Deleting: $tag"
            gh release delete "$tag" --yes --cleanup-tag 2>/dev/null || echo "  Warning: Could not delete $tag"
        done <<< "$OLD_RELEASES"
    fi
else
    echo -e "${YELLOW}Warning: $GH not found; approve the deployments of the tag's CI runs by hand.${NC}"
fi

FLATPAK_REPO_ON=false APT_REPO_ON=false
SIGNING_HINT="Ctrl-C only stops waiting"
if [[ "$KIND" == production ]]; then
    FLATPAK_MANUAL="gh workflow run publish.yml -R AndBible/flatpak -f tag=$TAG_NAME"
    APT_MANUAL="gh workflow run publish.yml -R AndBible/deb -f tag=$TAG_NAME"
    if package_repository_enabled Flatpak FLATPAK_REPO_ENABLED 'Linux tarball' "$FLATPAK_MANUAL"; then FLATPAK_REPO_ON=true; fi
    if package_repository_enabled Apt APT_REPO_ENABLED 'Debian package' "$APT_MANUAL"; then APT_REPO_ON=true; fi
    case "$FLATPAK_REPO_ON:$APT_REPO_ON" in
        true:true) SIGNING_HINT="Ctrl-C at this or a later wait also skips Flatpak and Apt; if you skip them, run once the Linux packages are published: $FLATPAK_MANUAL; $APT_MANUAL" ;;
        true:false) SIGNING_HINT="Ctrl-C at this or a later wait also skips Flatpak; if you skip it, run once the Linux tarball is published: $FLATPAK_MANUAL" ;;
        false:true) SIGNING_HINT="Ctrl-C at this or a later wait also skips Apt; if you skip it, run once the Debian package is published: $APT_MANUAL" ;;
    esac
fi

# release-assets needs windows-sign; if signing did not finish, only check for packages already published.
PACKAGE_WAIT_SECONDS=0
if [[ -n "$DESKTOP_WAITER_PID" ]]; then
    echo "Waiting for the Desktop workflow's Windows signing (up to 4 hours, including the SignPath approval; $SIGNING_HINT)..."
    if wait "$DESKTOP_WAITER_PID"; then
        PACKAGE_WAIT_SECONDS=1800
        echo -e "${GREEN}✓ Windows packages signed${NC}"
    else
        echo -e "${YELLOW}Warning: Windows signing did not finish successfully; see the [Windows signing] lines above.${NC}"
    fi
    # The Microsoft Store submission (beta and production tags) runs beside the signing and never gates the release.
    report_store_result "$TAG_NAME" "$COMMIT" "$TAG_PUSHED_AT" || true
    # The Flathub update pull request (needs the flatpak build first, so it usually finishes last).
    if [[ -n "$FLATHUB_WAITER_PID" ]]; then
        echo "Waiting for the Flathub deployment approval (the flatpak build comes first; Ctrl-C only stops waiting)..."
        wait "$FLATHUB_WAITER_PID" || echo -e "${YELLOW}Warning: the Flathub approval did not complete; see the [Flathub] lines above.${NC}"
    fi
    if [[ "$FLATHUB_ON" == true ]]; then
        report_flathub_result "$TAG_NAME" "$COMMIT" "$TAG_PUSHED_AT" || true
    else
        echo "Flathub: disabled (FLATHUB_ENABLED not true)"
    fi
    if [[ -n "$SNAP_WAITER_PID" ]]; then
        echo "Waiting for the Snap Store deployment approval (the snap build comes first; Ctrl-C only stops waiting)..."
        wait "$SNAP_WAITER_PID" || echo -e "${YELLOW}Warning: the Snap approval did not complete; see the [Snap] lines above.${NC}"
    fi
    if [[ "$SNAP_ON" == true ]]; then
        report_snap_result "$TAG_NAME" "$COMMIT" "$TAG_PUSHED_AT" || true
    else
        echo "Snap: disabled (SNAP_ENABLED not true)"
    fi
fi
publish_package_repositories "$FLATPAK_REPO_ON" "$APT_REPO_ON" "$TAG_NAME" "$PACKAGE_WAIT_SECONDS"
echo -e "${GREEN}GitHub release $RELEASE_NAME ($TAG_NAME) started.${NC}"
