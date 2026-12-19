#!/bin/sh
# Stages the snap project: prepare-snap.sh <andbible-*-linux-x64.tar.gz> <workdir>
# <workdir> (created; must be empty or absent) then holds snapcraft.yaml, the app-image tarball and linux/ (metainfo,
# .desktop, icon, launcher). Build there with: cd <workdir> && snapcraft pack --destructive-mode
# Refuses a tarball whose app version differs from the metainfo's newest <release>, because the snap's version is
# adopted from the metainfo.
set -eu
if [ $# -ne 2 ]; then
    echo "usage: $0 <andbible-*-linux-x64.tar.gz> <workdir>" >&2
    exit 2
fi
tarball=$1
workdir=$2
here="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
repo="$(CDPATH= cd -- "$here/../.." && pwd)"
linux="$repo/desktopApp/packaging/linux"
metainfo="$linux/org.andbible.AndBible.metainfo.xml"

[ -f "$tarball" ] || { echo "No such tarball: $tarball" >&2; exit 1; }
if [ -e "$workdir" ] && [ -n "$(ls -A "$workdir")" ]; then
    echo "Work directory is not empty: $workdir" >&2
    exit 1
fi

listing="$(tar -tzf "$tarball")"
for entry in andbible/bin/andbible andbible/lib/app/andbible.cfg; do
    printf '%s\n' "$listing" | grep -qx "$entry" || { echo "$tarball has no $entry: not a jpackage app image" >&2; exit 1; }
done
app_version="$(tar -xzOf "$tarball" andbible/lib/app/andbible.cfg | sed -n 's/^java-options=-Dandbible\.version=//p' | head -n 1)"
meta_version="$(sed -n 's/.*<release version="\([^"]*\)".*/\1/p' "$metainfo" | head -n 1)"
if [ -z "$app_version" ] || [ "$app_version" != "$meta_version" ]; then
    echo "Version mismatch: app image '$app_version', metainfo '$meta_version' (run make bump-version / rebuild)" >&2
    exit 1
fi

mkdir -p "$workdir/linux"
cp "$here/snapcraft.yaml" "$workdir/snapcraft.yaml"
cp "$tarball" "$workdir/andbible-linux-x64.tar.gz"
cp "$metainfo" "$linux/org.andbible.AndBible.desktop" "$linux/andbible.png" "$here/andbible-snap-env" "$workdir/linux/"
chmod 0755 "$workdir/linux/andbible-snap-env"
echo "Staged andbible $app_version in $workdir"
