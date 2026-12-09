#!/usr/bin/env bash
# Captures the App Store raws of one language on the remote Mac's simulator (ios-mac skill rules apply: one Mac
# session at a time, scripts/mac-remote.sh takes the shared lock; this script ends with `mac-remote.sh cleanup`).
#   scripts/store-shots/ios-capture.sh --device iphone|ipad --lang <app code, e.g. en, fi, zh-rCN> [--keep] [--shots id,id]
# iphone = iPhone 16 Pro Max (6.9", 1320x2868; the 6.5" set is framed from the same raws), ipad = iPad Pro 13-inch (M4).
# Steps: demo backup + modules (prepare-lang.sh) -> tmp/store-shots/ (synced to the Mac) -> one batch under one lock:
# build+install the app, seed it (ios-seed.sh), run StoreScreenshotsUITests for the light shots, reseed in dark
# appearance and run it for the dark shots -> raws from the attachments -> `storeshots record`.
# --keep: do not run `mac-remote.sh cleanup` (when another Mac step follows at once).
set -euo pipefail
device="" lang="" keep=0 only=""
while [ $# -gt 0 ]; do case "$1" in
    --device) device="$2"; shift 2 ;;
    --lang) lang="$2"; shift 2 ;;
    --keep) keep=1; shift ;;
    --shots) only="$2"; shift 2 ;;
    *) echo "unknown arg $1" >&2; exit 2 ;;
esac; done
case "$device" in
    iphone) target=ios-iphone-69; also=(--also ios-iphone-65); export MAC_SIM_IPHONE="${MAC_SIM_IPHONE:-iPhone 16 Pro Max}" ;;
    ipad) target=ios-ipad-13; also=(); export MAC_SIM_IPAD="${MAC_SIM_IPAD:-iPad Pro 13-inch (M4)}" ;;
    *) echo "--device iphone|ipad" >&2; exit 2 ;;
esac
[ -n "$lang" ] || { echo "--lang required" >&2; exit 2; }
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
work="${STORE_SHOTS_WORK:-$repo/.local/store-shots}"
zip=$("$here/prepare-lang.sh" "$lang" | tail -1)

stage="$repo/tmp/store-shots"
rm -rf "$stage"; mkdir -p "$stage/db" "$stage/modules"
unzip -q -o -j "$zip" 'db/*.sqlite3' -d "$stage/db"
# The backup zip stores every file with the fixed time 2026-01-01 and the databases are page-padded, so two languages'
# files often match in size and time: rsync's quick check would keep the previous language's copy on the Mac.
find "$stage/db" -type f -exec touch {} +
modules=$("$here/run.sh" modules --lang "$lang" --out "$work/modules")
[ -n "$modules" ] || { echo "ios-capture: no modules for $lang" >&2; exit 1; }
while read -r m; do cp "$m" "$stage/modules/"; done <<<"$modules"
"$here/run.sh" plan --lang "$lang" --target "$target" --mode light --out "$stage/plan-light.json"
"$here/run.sh" plan --lang "$lang" --target "$target" --mode dark --out "$stage/plan-dark.json"
if [ -n "$only" ]; then   # re-capture only these shot ids (recorded raws of the others stay)
    for f in "$stage/plan-light.json" "$stage/plan-dark.json"; do
        python3 -I -c 'import json,sys; p=json.load(open(sys.argv[1])); keep=set(sys.argv[2].split(",")); p["shots"]=[s for s in p["shots"] if s["id"] in keep]; json.dump(p, open(sys.argv[1],"w"))' "$f" "$only"
    done
fi
test_id="-only-testing:iosAppUITests/StoreScreenshotsUITests"
steps=("xcode-build $device" "run bash scripts/store-shots/ios-seed.sh light" "xcode-test $device $test_id")
if grep -q '"id"' "$stage/plan-dark.json"; then
    steps+=("run bash scripts/store-shots/ios-seed.sh dark" "xcode-test $device $test_id")
fi
log="$work/$lang/ios-$device.log"
mkdir -p "$work/$lang"
set +e
MAC_KEEP_SIM=0 "$repo/scripts/mac-remote.sh" batch --keep-going "${steps[@]}" 2>&1 | tee "$log"
rc=${PIPESTATUS[0]}
set -e
run_id=$(sed -n 's/^mac-remote: run \([^ ]*\) .*/\1/p' "$log" | head -1)
[ "$keep" = 1 ] || "$repo/scripts/mac-remote.sh" cleanup >/dev/null 2>&1 || true
rm -rf "$stage"
[ -n "$run_id" ] || { echo "ios-capture: no mac-remote run id in $log" >&2; exit 1; }
container="${MAC_CONTAINER:-$(hostname)}"   # the evidence folder name mac-remote.sh uses
evidence="$repo/.local/mac/$container/runs/$run_id"
raws="$work/$lang/ios-$device-attachments"
rm -rf "$raws"; mkdir -p "$raws"
find "$evidence" -name 'store-*.png' ! -name 'store-FAILED-*' | while read -r f; do
    b=$(basename "$f" .png); cp "$f" "$raws/${b#store-}.png"
done
# The accessibility tree the test attached per shot (`tree-store-<id>`) -> <id>.tree.txt, for check-shots.
find "$evidence" -name manifest.json -path '*screenshots-*' | while read -r m; do
    python3 -I - "$m" "$raws" <<'PY'
import json, os, re, shutil, sys
manifest, raws = sys.argv[1], sys.argv[2]
d = os.path.dirname(manifest)
for t in json.load(open(manifest)):
    for a in t.get("attachments", []):
        name = re.sub(r"_\d+_[0-9A-F-]{36}(?=\.\w+$)", "", a.get("suggestedHumanReadableName", ""))
        m = re.fullmatch(r"tree-store-(?!FAILED)(.+)\.txt", name)
        src = os.path.join(d, a.get("exportedFileName", ""))
        if m and os.path.exists(src):
            shutil.copy(src, os.path.join(raws, m.group(1) + ".tree.txt"))
PY
done
if [ "$device" = ipad ]; then
    # XCUIScreen stores a landscape iPad screen in the portrait buffer (content turned 90 degrees clockwise).
    python3 -I - "$raws" <<'PY'
import pathlib, sys
from PIL import Image
for p in pathlib.Path(sys.argv[1]).glob("*.png"):
    with Image.open(p) as im:
        if im.height > im.width:
            im.rotate(90, expand=True).save(p)
PY
fi
find "$evidence" -name 'store-FAILED-*' -print | sed 's/^/ios-capture: FAILED shot evidence: /' >&2
"$here/run.sh" record --lang "$lang" --target "$target" --dir "$raws" "${also[@]}"
exit "$rc"
