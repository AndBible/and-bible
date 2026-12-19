#!/usr/bin/env bash
# Captures the Microsoft Store screenshots of the Windows desktop app (store-screenshots/windows/<lang>/NN-<shot>.png,
# 1920x1080 RGB) in the container's Windows 11 VM (windows-vm skill), one VM boot for a list of languages.
#   scripts/store-shots/windows-capture.sh --lang en,fi [--msix <file.msix>] [--out <dir>] [--force] [--keep-vm]
#   scripts/store-shots/windows-capture.sh --group 2/3 ...      the 2nd of 3 disjoint groups of the Store languages
# The MSIX is the Store-identity package, the CI artifact andbible-desktop-windows-x64-msix of a Desktop run (default:
# the newest .local/store-shots-windows/msix/*.msix). Per language the demo backup and the modules are prepared on the
# host (prepare-lang.sh); the VM part is storeshots/windows_driver.py. Languages already complete in --out are skipped,
# so a rerun after a failure continues where it stopped. The VM is stopped at the end unless --keep-vm (then stop it
# with `scripts/windows-vm.sh stop`). Never run it beside the Android emulator.
set -euo pipefail
langs="" group="" msix="" out="" force=() keep=0
while [ $# -gt 0 ]; do case "$1" in
    --lang) langs="$2"; shift 2 ;;
    --group) group="$2"; shift 2 ;;
    --msix) msix="$2"; shift 2 ;;
    --out) out="$2"; shift 2 ;;
    --force) force=(--force); shift ;;
    --keep-vm) keep=1; shift ;;
    *) echo "unknown arg $1" >&2; exit 2 ;;
esac; done
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
work="${STORE_SHOTS_WORK:-$repo/.local/store-shots}"
scratch="$repo/.local/store-shots-windows"
out=$(realpath -m -- "${out:-$repo/store-screenshots/windows}")   # run.sh works in its own directory
if [ -n "$group" ]; then
    [ -z "$langs" ] || { echo "--lang and --group exclude each other" >&2; exit 2; }
    langs=$("$here/run.sh" windows-langs --group "$group" 2>/dev/null)
fi
[ -n "$langs" ] || { echo "--lang or --group required" >&2; exit 2; }
if [ -z "$msix" ]; then
    msix=$(ls -t "$scratch"/msix/*.msix 2>/dev/null | head -1 || true)
    [ -n "$msix" ] || { echo "no MSIX: pass --msix, or download the CI artifact into $scratch/msix/ (see packaging/windows/store/README.md)" >&2; exit 1; }
fi
msix=$(realpath -- "$msix")
vm=(bash "$repo/scripts/windows-vm.sh")
if pgrep -x qemu-system-x86 >/dev/null 2>&1 && ! "${vm[@]}" status 2>/dev/null | grep -q '^running'; then
    echo "windows-capture: a QEMU process runs that is not this container's Windows VM (the Android emulator?); stop it first" >&2
    exit 1
fi

IFS=, read -r -a list <<<"$langs"
for l in "${list[@]}"; do
    "$here/prepare-lang.sh" "$l" >/dev/null
    "$here/run.sh" modules --lang "$l" --out "$work/modules" 2>/dev/null > "$work/$l/modules.list"
done

mkdir -p "$scratch/stage"
stop_vm() { [ "$keep" = 1 ] || "${vm[@]}" stop >/dev/null 2>&1 || true; }
trap stop_vm EXIT
dirs=()
start=$(date +%s)
"$here/run.sh" windows-capture --lang "$langs" --msix "$msix" --out "$out" --stage "$scratch/stage" "${force[@]}"
for l in "${list[@]}"; do [ -d "$out/$l" ] && dirs+=("$out/$l"); done
"$here/run.sh" windows-check "${dirs[@]}"
echo "windows-capture: ${#list[@]} language(s) in $(( $(date +%s) - start )) s"
