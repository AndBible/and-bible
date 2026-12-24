#!/usr/bin/env bash
# Runs ON THE MAC (macOS bash, BSD tools). Packs the dSYMs of an xcarchive for the container side's long-term keeping.
# Usage: scripts/release/mac/pack-dsyms.sh <archive.xcarchive> <out-dir> <build>
# Output: <out-dir>/dsym-<build>.tar.gz (every *.dSYM of <archive>/dSYMs, at the tarball root) and
#   <out-dir>/dsym-<build>.uuids (one `<uuid> <arch> <dSYM name>` line per architecture of each dSYM).
# Exit 1 when the archive has no AndBible.app.dSYM or that one has no DWARF (another dSYM without DWARF only warns): an iOS crash of that build could never be
# symbolicated again once the archive is cleaned up (docs/ios-crash-symbolication.md).
set -uo pipefail
[ $# -eq 3 ] || { echo "usage: $0 <archive.xcarchive> <out-dir> <build>" >&2; exit 2; }
ARCH="$1" OUT="$2" BUILD="$3"
D="$ARCH/dSYMs"
[ -d "$D/AndBible.app.dSYM" ] || { echo "pack-dsyms: no AndBible.app.dSYM in $D (DEBUG_INFORMATION_FORMAT must be dwarf-with-dsym)" >&2; exit 1; }
mkdir -p "$OUT" || exit 1
TAR="$OUT/dsym-$BUILD.tar.gz" UUIDS="$OUT/dsym-$BUILD.uuids"
: > "$UUIDS.tmp"
for d in "$D"/*.dSYM; do
	name=$(basename "$d")
	# `UUID: <uuid> (<arch>) <path>`; no output line means no DWARF in this dSYM.
	out=$(dwarfdump --uuid "$d" 2>/dev/null | sed -n 's/^UUID: \([0-9A-Fa-f-]*\) (\([^)]*\)).*/\1 \2/p')
	if [ -z "$out" ]; then
		[ "$name" != AndBible.app.dSYM ] || { echo "pack-dsyms: $name has no DWARF (dwarfdump --uuid printed nothing)" >&2; rm -f "$UUIDS.tmp"; exit 1; }
		echo "pack-dsyms: warning: $name has no DWARF, skipped in the uuid list" >&2
		continue
	fi
	printf '%s\n' "$out" | sed "s|\$| $name|" >> "$UUIDS.tmp"
done
COPYFILE_DISABLE=1 tar -C "$D" -czf "$TAR.tmp" . || { rm -f "$TAR.tmp" "$UUIDS.tmp"; exit 1; }
mv "$TAR.tmp" "$TAR" && mv "$UUIDS.tmp" "$UUIDS" || exit 1
echo "pack-dsyms: $(wc -l < "$UUIDS" | tr -d ' ') dSYM architectures, $(du -h "$TAR" | cut -f1) -> $TAR"
