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
work=$(realpath -m -- "${STORE_SHOTS_WORK:-$repo/.local/store-shots}")   # run.sh works in its own directory
export STORE_SHOTS_WORK="$work"
scratch="$repo/.local/store-shots-windows"
out=$(realpath -m -- "${out:-$repo/store-screenshots/windows}")   # run.sh works in its own directory
if [ -n "$group" ]; then
    [ -z "$langs" ] || { echo "--lang and --group exclude each other" >&2; exit 2; }
    langs=$("$here/run.sh" windows-langs --group "$group")
    [ -n "$langs" ] || { echo "group $group is empty" >&2; exit 2; }
fi
[ -n "$langs" ] || { echo "--lang or --group required" >&2; exit 2; }
if [ ${#force[@]} -eq 0 ]; then   # complete languages need neither prepare-lang.sh, modules, the MSIX nor the VM
    langs=$("$here/run.sh" windows-incomplete --lang "$langs" --out "$out")
    [ -n "$langs" ] || { echo "windows-capture: every requested language is already complete in $out (--force recaptures)"; exit 0; }
fi
if [ -z "$msix" ]; then
    msix=$(ls -t "$scratch"/msix/*.msix 2>/dev/null | head -1 || true)
    [ -n "$msix" ] || { echo "no MSIX: pass --msix, or download the CI artifact into $scratch/msix/ (see packaging/windows/store/README.md)" >&2; exit 1; }
fi
msix=$(realpath -- "$msix")
vm=(bash "$repo/scripts/windows-vm.sh")
vm_status=$("${vm[@]}" status 2>/dev/null || true)
if pgrep -x qemu-system-x86 >/dev/null 2>&1 && [[ $vm_status != running* ]]; then
    echo "windows-capture: a QEMU process runs that is not this container's Windows VM (the Android emulator?); stop it first" >&2
    exit 1
fi

IFS=, read -r -a list <<<"$langs"
for l in "${list[@]}"; do
    "$here/prepare-lang.sh" "$l" >/dev/null
    "$here/run.sh" modules --lang "$l" --out "$work/modules" > "$work/$l/modules.list"
done

mkdir -p "$scratch"
stage=$(mktemp -d "$scratch/stage.XXXXXX")   # per run: .local is shared by several containers
cleanup() { [ "$keep" = 1 ] || "${vm[@]}" stop >/dev/null 2>&1 || true; rm -rf -- "$stage"; }
trap cleanup EXIT
dirs=()
start=$(date +%s)
rc=0
"$here/run.sh" windows-capture --lang "$langs" --msix "$msix" --out "$out" --stage "$stage" "${force[@]}" || rc=$?
for l in "${list[@]}"; do if [ -d "$out/$l" ]; then dirs+=("$out/$l"); fi; done
[ ${#dirs[@]} -eq 0 ] || "$here/run.sh" windows-check "${dirs[@]}" || rc=1
echo "windows-capture: ${#list[@]} language(s) in $(( $(date +%s) - start )) s (exit $rc)"
exit "$rc"
