#!/usr/bin/env bash
# Prepares the first submission of AndBible to Flathub: writes .local/flathub-submission/<tag>/ with the exact files of
# the `new-pr` branch (manifest pinned to <tag>/<commit>, both source lists, flathub.json, launcher) and a
# README-maintainer.txt of the host steps. Reuses flathub-update.sh for the pinning. Nothing here touches the network.
#
# Usage: prepare-flathub-submission.sh <tag> <commit>
# Env: FLATHUB_SUBMISSION_ROOT (default: <repo>/.local/flathub-submission), PACKAGING_DIR (tests).
# Exit: 0 done; 1 pinning refused (see flathub-update.sh); 2 bad arguments.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
ROOT="${FLATHUB_SUBMISSION_ROOT:-$REPO/.local/flathub-submission}"

if [[ $# -ne 2 ]]; then echo "Usage: $0 <tag> <commit>" >&2; exit 2; fi
TAG="$1"; COMMIT="$2"
[[ "$TAG" =~ ^(beta|production)-[0-9]+$ ]] || { echo "ERROR: tag must be beta-<n> or production-<n>, got '$TAG'" >&2; exit 2; }
[[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]] || { echo "ERROR: commit must be a full 40-character SHA, got '$COMMIT'" >&2; exit 2; }

OUT="$ROOT/$TAG"
STAGE="$(mktemp -d "$ROOT.XXXXXX" 2>/dev/null || { mkdir -p "$(dirname "$ROOT")"; mktemp -d "$ROOT.XXXXXX"; })"
trap 'rm -rf "$STAGE"' EXIT

bash "$HERE/flathub-update.sh" "$STAGE" "$TAG" "$COMMIT"

cat > "$STAGE/README-maintainer.txt" <<TXT
AndBible first Flathub submission for $TAG ($COMMIT)
This directory holds exactly the files of the pull request. README-maintainer.txt itself is not part of it.
Do these steps on the host (a push needs the hardware key); the container cannot do them.

1. Fork https://github.com/flathub/flathub (the fork must include all branches, not only master).
2. Clone the fork and create a branch from the new-pr branch:
     git clone --branch new-pr git@github.com:<you>/flathub.git flathub-andbible
     cd flathub-andbible && git checkout -b org.andbible.AndBible
3. Copy into the branch root: org.andbible.AndBible.yml, gradle-sources.json, node-sources.json, flathub.json, andbible
   (everything in this directory except README-maintainer.txt). Do not add ci-manifest.yml.
4. Commit and push the branch to your fork.
5. Open a pull request against the flathub/flathub new-pr branch titled "Add org.andbible.AndBible".
   Mention that the app source is pinned to tag $TAG at commit $COMMIT and that only x86_64 is built.
6. Domain verification of the org.andbible id comes after the merge: Flathub creates the app repository
   flathub/org.andbible.AndBible and invites the submitter as a collaborator (2FA on GitHub, accept within a week). Once
   the official build is published, log in at https://flathub.org with that GitHub account, open the Developer Portal,
   the app, then "Verification", and choose website verification. The token it shows goes, as the only content of the
   file, to website/content-root/.well-known/org.flathub.VerifiedApps.txt so that it is served at
     https://andbible.org/.well-known/org.flathub.VerifiedApps.txt
   (build.py copies website/content-root/ verbatim to the site root and writes .nojekyll; the deploy workflow uploads
   dotfiles.) The site is deployed from current-stable, so deploy it, then press verify in the portal.
7. Only after the pull request is accepted: link Flathub from website/content/en/docs/desktop.md (the page says "coming" until then).
8. Screenshots named in the metainfo (https://andbible.org/media/desktop/d4b-{reading,workspaces,study}.png) must be live
   before the review, or the appstream check fails.
TXT

rm -rf "$OUT"
mkdir -p "$ROOT"
mv "$STAGE" "$OUT"
chmod 755 "$OUT"
trap - EXIT
echo "Flathub submission prepared at $OUT"
