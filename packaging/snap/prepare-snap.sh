#!/bin/sh
# Stages the snap project: prepare-snap.sh <andbible-*-linux-x64.tar.gz> <workdir>
# <workdir> (created; must be absent or an empty folder) then holds:
#   snapcraft.yaml
#   app/opt/andbible/...                     the extracted jpackage app image
#   metadata/usr/share/metainfo/org.andbible.AndBible.metainfo.xml
#   metadata/usr/share/applications/org.andbible.AndBible.desktop   (Exec/Icon rewritten for the snap)
#   metadata/usr/share/icons/hicolor/512x512/apps/org.andbible.AndBible.png
# Build there with: cd <workdir> && snapcraft pack --destructive-mode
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
if [ -e "$workdir" ]; then
    [ -d "$workdir" ] || { echo "Work directory is not a folder: $workdir" >&2; exit 1; }
    [ -z "$(ls -A "$workdir")" ] || { echo "Work directory is not empty: $workdir" >&2; exit 1; }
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

share="$workdir/metadata/usr/share"
mkdir -p "$workdir/app/opt" "$share/metainfo" "$share/applications" "$share/icons/hicolor/512x512/apps"
# -p keeps the archive's modes (0755/0644): a restrictive umask must not make the snap unreadable for its user.
tar -xpzf "$tarball" -C "$workdir/app/opt"
cp "$here/snapcraft.yaml" "$workdir/snapcraft.yaml"
cp "$metainfo" "$share/metainfo/"
cp "$linux/andbible.png" "$share/icons/hicolor/512x512/apps/org.andbible.AndBible.png"
# The shared .desktop file points at the .deb's /opt paths. snapcraft maps Exec to the app; the icon is the snap's own.
sed -e 's|^Exec=.*|Exec=andbible %F|' -e 's|^Icon=.*|Icon=${SNAP}/meta/gui/icon.png|' \
    "$linux/org.andbible.AndBible.desktop" > "$share/applications/org.andbible.AndBible.desktop"
chmod 0644 "$workdir/snapcraft.yaml" "$share/metainfo/"* "$share/applications/"* "$share/icons/hicolor/512x512/apps/"*
find "$workdir" -type d -exec chmod 0755 {} +
echo "Staged andbible $app_version in $workdir"
