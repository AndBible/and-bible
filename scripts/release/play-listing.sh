#!/usr/bin/env bash
# Upload the Google Play store listing (title, short and full description, video, icon and feature graphic of every
# locale folder in fastlane/metadata/android/) without touching tracks, builds, changelogs or screenshots. With managed
# publishing on, the change waits in Play Console for Publish. One YubiKey touch (the release bundle).
# Usage: play-listing.sh [--dry-run]   (make release-listing [DRY_RUN=1])
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="${REPO_ROOT:-$(cd "$HERE/../.." && pwd)}"
# shellcheck source=lib-secrets.sh
. "$HERE/lib-secrets.sh"
DRY=0
case "${1:-}" in --dry-run) DRY=1 ;; "") ;; *) echo "usage: play-listing.sh [--dry-run]" >&2; exit 2 ;; esac
META="$REPO/fastlane/metadata/android"
VC=$(sed -n 's/^versionCode=//p' "$REPO/version.properties")
OUT="$REPO/.local/release/$VC/listing/play"
python3 "$HERE/check-store-texts.py" --mode production --platform android --root "$REPO" \
    || { echo "release-listing: fix the Play texts first (nothing was sent)" >&2; exit 1; }
if [ "$DRY" = 1 ]; then exec "$HERE/play-promote.sh" listing --metadata-dir "$META" --dry-run --out "$OUT"; fi
trap 'secrets_close' EXIT
trap 'exit 130' INT; trap 'exit 143' TERM; trap 'exit 129' HUP
secrets_open_bundle || exit 1
"$HERE/play-promote.sh" listing --metadata-dir "$META" --out "$OUT"
