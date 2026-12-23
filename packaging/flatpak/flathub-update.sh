#!/usr/bin/env bash
# Prepares a checkout of flathub/org.andbible.AndBible for a release: copies the manifest, the source lists and the
# packaging files from this directory, and pins the application source of the manifest to <tag> and <commit>.
# Used by the `flathub-update` job of .github/workflows/desktop.yml; nothing here talks to the network or to git remotes.
#
# Usage: flathub-update.sh <flathub-checkout> <tag> <commit>
#   <tag>     beta-<n> or production-<n>
#   <commit>  the full 40-character SHA the tag points at
# Env (tests): PACKAGING_DIR (source of the files, default: this script's directory).
# Env: FLATHUB_ALLOW_NO_GITLINKS=1 keeps the kotlin-sword/kdom pins when the commit is unknown inside a git work tree.
# Exit: 0 done; 1 the manifest has no single application git source or a gitlink is missing in a git work tree
#       (nothing is copied); 2 bad arguments.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="${PACKAGING_DIR:-$HERE}"
MANIFEST=org.andbible.AndBible.yml
FILES=(gradle-sources.json node-sources.json flathub.json andbible)

if [[ $# -ne 3 ]]; then echo "Usage: $0 <flathub-checkout> <tag> <commit>" >&2; exit 2; fi
DEST="$1"; TAG="$2"; COMMIT="$3"
[[ -d "$DEST" ]] || { echo "ERROR: not a directory: $DEST" >&2; exit 2; }
[[ "$TAG" =~ ^(beta|production)-[0-9]+$ ]] || { echo "ERROR: tag must be beta-<n> or production-<n>, got '$TAG'" >&2; exit 2; }
[[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]] || { echo "ERROR: commit must be a full 40-character SHA, got '$COMMIT'" >&2; exit 2; }
for f in "$MANIFEST" "${FILES[@]}"; do
    [[ -f "$SRC/$f" ]] || { echo "ERROR: missing $SRC/$f" >&2; exit 2; }
done

# The submodule sources must match the gitlinks of the released commit, not the commits last written into the manifest.
# Fails closed: inside a git work tree (the CI job) a missing commit or gitlink is an error. Only a copy of this directory
# outside any repository (tests, a manual run) keeps the manifest's pins, with a note; FLATHUB_ALLOW_NO_GITLINKS=1
# allows that explicitly inside a repository too.
IN_REPO=false
git -C "$SRC" rev-parse --is-inside-work-tree > /dev/null 2>&1 && IN_REPO=true
GITLINKS=""
for name in kotlin-sword kdom; do
    if link=$(git -C "$SRC" rev-parse --verify -q "$COMMIT:$name" 2>/dev/null) && [[ "$link" =~ ^[0-9a-f]{40}$ ]]; then
        GITLINKS+="$name=$link "
    elif [[ "$IN_REPO" == true && "${FLATHUB_ALLOW_NO_GITLINKS:-}" != 1 ]]; then
        echo "ERROR: no gitlink for $name at $COMMIT in this repository; refusing to keep a possibly stale pin." >&2
        exit 1
    else
        echo "Note: not in a git repository holding $COMMIT; the $name pin of the manifest is kept." >&2
    fi
done

# Rewrite into a temporary file first: a refusal must leave the checkout untouched.
TMP="$(mktemp)"
trap 'rm -f "$TMP"' EXIT
python3 -I - "$SRC/$MANIFEST" "$TMP" "$TAG" "$COMMIT" "$GITLINKS" <<'PY'
import re, sys
src, out, tag, commit, gitlinks = sys.argv[1:6]
text = open(src).read()
pattern = r'(url: https://github\.com/AndBible/and-bible\.git\n)(\s+)(?:tag: \S+\n\s+)?commit: [0-9a-f]+\n'
matches = re.findall(pattern, text)
if len(matches) != 1:
    sys.exit(f"ERROR: the manifest must have exactly one application git source (and-bible.git), found {len(matches)}")
text = re.sub(pattern, lambda m: f"{m.group(1)}{m.group(2)}tag: {tag}\n{m.group(2)}commit: {commit}\n", text)
repos = {'kotlin-sword': r'https://github\.com/AndBible/kotlin-sword\.git', 'kdom': r'https://github\.com/Sykero-Software/kdom\.git'}
for item in gitlinks.split():
    name, link = item.split('=')
    text, n = re.subn(rf'(url: {repos[name]}\n\s+commit: )[0-9a-f]+', lambda m: m.group(1) + link, text)
    if n != 1:
        sys.exit(f"ERROR: expected exactly one {name} source, found {n}")
open(out, 'w').write(text)
PY

cp "$TMP" "$DEST/$MANIFEST"
for f in "${FILES[@]}"; do cp -a "$SRC/$f" "$DEST/$f"; done
echo "Flathub checkout prepared for $TAG at $COMMIT"
