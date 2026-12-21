#!/usr/bin/env python3
"""Symbolicate the `AndBible + <offset>` frames of an AndBible in-app iOS crash report (docs/ios-crash-symbolication.md).

The in-app report prints native frames of the app image as offsets from the image base (`at 2   AndBible + 26314735`),
or in the macOS form `AndBible 0x100fffd5f /.../AndBible.app/AndBible + 2211167`. This tool adds the function and
file:line of each such frame from the build's dSYM, using llvm-symbolizer (no Mac needed).

Usage: ios_symbolicate.py --dwarf <AndBible DWARF file> --symbolizer <llvm-symbolizer> [report|-]
The report goes to stdout with ` [function (file:line)]` appended to every symbolicated frame. Exit 1 when the DWARF
file is not a Mach-O with a __TEXT segment, or the symbolizer fails.
Normally run through scripts/retrace-ios-crash.sh, which finds the dSYM.
"""
import argparse
import re
import struct
import subprocess
import sys

MH_MAGIC_64 = 0xFEEDFACF
FAT_MAGIC = 0xCAFEBABE
CPU_TYPE_ARM64 = 0x0100000C
LC_SEGMENT_64 = 0x19
LC_UUID = 0x1B

# The frames are return addresses (the instruction after the call): look up one byte earlier, as atos and Apple's
# symbolicator do, so a call that is the last instruction of its line or function is not attributed to the next one.
LOOKUP_BIAS = 1

# `AndBible + 123`, optionally in the macOS form `AndBible 0x1000abc /path/AndBible + 123`.
FRAME_RE = re.compile(r"\bAndBible(?: 0x[0-9a-fA-F]+ \S*AndBible)? \+ (\d+)")


def read_macho(data):
    """Return (text_vmaddr, uuid) of the (arm64 slice of the) Mach-O `data`."""
    if len(data) >= 8 and struct.unpack(">I", data[:4])[0] == FAT_MAGIC:
        (n,) = struct.unpack(">I", data[4:8])
        for i in range(n):
            cputype, _sub, off, size, _align = struct.unpack(">iiIII", data[8 + 20 * i : 28 + 20 * i])
            if cputype & 0xFFFFFFFF == CPU_TYPE_ARM64:
                return read_macho(data[off : off + size])
        raise ValueError("fat Mach-O without an arm64 slice")
    if len(data) < 32 or struct.unpack("<I", data[:4])[0] != MH_MAGIC_64:
        raise ValueError("not a 64-bit little-endian Mach-O")
    ncmds = struct.unpack("<I", data[16:20])[0]
    pos, text, uuid = 32, None, None
    for _ in range(ncmds):
        cmd, size = struct.unpack("<II", data[pos : pos + 8])
        if cmd == LC_SEGMENT_64:
            name = data[pos + 8 : pos + 24].rstrip(b"\0").decode("ascii", "replace")
            if name == "__TEXT" and text is None:
                (text,) = struct.unpack("<Q", data[pos + 24 : pos + 32])
        elif cmd == LC_UUID:
            h = data[pos + 8 : pos + 24].hex()
            uuid = "-".join((h[:8], h[8:12], h[12:16], h[16:20], h[20:])).upper()
        if size < 8:
            raise ValueError("corrupt load command")
        pos += size
    if text is None:
        raise ValueError("no __TEXT segment")
    return text, uuid


def symbolize(symbolizer, dwarf, addresses):
    """llvm-symbolizer answer per address: list of (function, 'file:line') frames, innermost (inlined) first."""
    if not addresses:
        return {}
    out = subprocess.run(
        [symbolizer, "--inlining", "--demangle", "--basenames", "--obj=" + dwarf],
        input="".join("0x%x\n" % a for a in addresses),
        capture_output=True, text=True, check=True,
    ).stdout
    stanzas = out.split("\n\n")
    result = {}
    for addr, stanza in zip(addresses, stanzas):
        lines = stanza.strip("\n").split("\n")
        frames = [(lines[i], lines[i + 1]) for i in range(0, len(lines) - 1, 2)]
        result[addr] = frames
    return result


def describe(frames):
    parts = []
    for func, loc in frames:
        if func in ("??", ""):
            continue
        parts.append(func if loc.startswith("??") else "%s (%s)" % (func, loc))
    return " <- ".join(parts)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--dwarf", required=True)
    ap.add_argument("--symbolizer", required=True)
    ap.add_argument("report", nargs="?", default="-")
    a = ap.parse_args(argv)
    with open(a.dwarf, "rb") as f:
        text, uuid = read_macho(f.read())
    lines = (sys.stdin if a.report == "-" else open(a.report, encoding="utf-8", errors="replace")).read().split("\n")
    offsets = sorted({int(m.group(1)) for l in lines for m in FRAME_RE.finditer(l)})
    answers = symbolize(a.symbolizer, a.dwarf, [text + o - LOOKUP_BIAS for o in offsets])
    sys.stderr.write("ios_symbolicate: dSYM UUID %s, __TEXT 0x%x, %d distinct frames\n" % (uuid, text, len(offsets)))
    for l in lines:
        ms = list(FRAME_RE.finditer(l))
        notes = [describe(answers.get(text + int(m.group(1)) - LOOKUP_BIAS, [])) for m in ms]
        notes = [n for n in notes if n]
        print(l + ("   [" + "; ".join(notes) + "]" if notes else ""))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, subprocess.CalledProcessError) as e:
        sys.stderr.write("ios_symbolicate: %s\n" % e)
        sys.exit(1)
