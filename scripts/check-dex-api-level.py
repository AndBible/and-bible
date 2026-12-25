#!/usr/bin/env python3
"""Find calls to java.*/android.* methods newer than minSdk in built DEX code, libraries included (#3856).

Usage: scripts/check-dex-api-level.py <apk, .dex file or directory>... [--mapping FILE] [--min-sdk N] [--allow FILE] [--api-versions FILE] [--all]

Android lint (scripts/check-api-level.sh) reads only our own sources. This script reads what is really shipped, after D8
or R8 replaced the calls it can backport, and compares every referenced method and field with the SDK's
api-versions.xml. commonmark 0.24.0 called `Objects.requireNonNullElseGet` (API 30), so no Markdown document opened on
Android 10 and older.

An android.* call is not reported when it looks guarded: the calling method itself reads `Build.VERSION.SDK_INT`, or the
calling class has an API level in its name (androidx `Api26Impl`). --all prints those too. java.* calls are always
reported, also (as "API ?") a method, or any member of a class, that no Android SDK lists. D8 and R8 move many new calls into
helper methods (`$$ExternalSyntheticApiModelOutline0`, in R8 output often moved into an unrelated class); the callers of the helper are reported, not the helper. Guards in
another method cannot be seen; those calls go to the allow list (default: scripts/dex-api-level-allow.txt), one per line:

    <caller class glob>[,<glob>...] <class.member glob>   # reason

R8 merges methods, so all classes whose code the calling method contains must match a caller glob.

An entry that matches nothing is reported as a note. Meant for the output of R8, which has dropped the library code that
the app cannot reach (a debug APK gives more than a thousand findings in such code). Not seen: reflection, class references without a member (casts), and overridden methods
that only newer Androids call.

Exit 0: no findings. Exit 1: findings. Exit 2: usage error or nothing to scan.
"""
import argparse
from concurrent.futures import ProcessPoolExecutor
from fnmatch import fnmatchcase
import os
from pathlib import Path
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NO_INDEX = 0xFFFFFFFF
PLATFORM = ("java/", "javax/", "android/", "dalvik/", "org/json/", "org/w3c/", "org/xml/", "org/xmlpull/")
JAVA = ("java/", "javax/")
# "API level" of what the SDK does not list: a java.* method of a newer JDK, e.g. ConcurrentHashMap.keySet(), or any member of
# a java.* class that no Android has, e.g. ProcessHandle
UNKNOWN = 99
UNLISTED = ("java/lang/StringBuilder", "java/lang/StringBuffer")  # methods of the hidden AbstractStringBuilder are missing
OUTLINE = "ApiModelOutline"
LANGUAGE = ("java.", "kotlin.", "kotlinx.")  # their inlined code does not decide whether an allow-list entry applies
GUARDED_CLASS = re.compile(r"(Api|Impl|Sdk|V)\d\d")

# Instruction length in 16-bit code units per opcode (Dalvik bytecode format table).
LENGTH = [1] * 256
for _ops, _n in (
    ([0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1A, 0x1C, 0x1F, 0x20, 0x22, 0x23, 0x29, 0xFE, 0xFF], 2),
    ([0x03, 0x06, 0x09, 0x14, 0x17, 0x1B, 0x24, 0x25, 0x26, 0x2A, 0x2B, 0x2C, 0xFC, 0xFD], 3),
    ([0x18], 5), ([0xFA, 0xFB], 4),
    (range(0x2D, 0x3E), 2), (range(0x44, 0x6E), 2), (range(0x6E, 0x73), 3), (range(0x74, 0x79), 3),
    (range(0x90, 0xB0), 2), (range(0xD0, 0xE3), 2),
):
    for _op in _ops:
        LENGTH[_op] = _n


def uleb(d, o):
    r = s = 0
    while True:
        b = d[o]
        o += 1
        r |= (b & 0x7F) << s
        s += 7
        if b < 0x80:
            return r, o


class Dex:
    """The id tables, class definitions and code of one DEX file."""

    def __init__(self, data):
        self.d = data
        table = lambda off: struct.unpack_from("<II", data, off)  # noqa: E731
        _, str_off = table(0x38)
        type_n, type_off = table(0x40)
        proto_n, proto_off = table(0x48)
        field_n, field_off = table(0x50)
        method_n, method_off = table(0x58)
        self.class_n, self.class_off = table(0x60)

        def string(i):
            _, o = uleb(data, struct.unpack_from("<I", data, str_off + 4 * i)[0])
            return data[o:data.index(b"\0", o)].decode("utf-8", "replace")

        self.types = [string(struct.unpack_from("<I", data, type_off + 4 * i)[0]) for i in range(type_n)]
        protos = []
        for i in range(proto_n):
            _, ret, params = struct.unpack_from("<III", data, proto_off + 12 * i)
            protos.append(f"({''.join(self.type_list(params))}){self.types[ret]}")
        names = {}

        def name(i):
            if i not in names:
                names[i] = string(i)
            return names[i]

        self.fields = []
        for i in range(field_n):
            cls, _type, n = struct.unpack_from("<HHI", data, field_off + 8 * i)
            t = self.types[cls]
            self.fields.append((t[1:-1] if t[0] == "L" else t, name(n)))
        self.methods = []
        for i in range(method_n):
            cls, proto, n = struct.unpack_from("<HHI", data, method_off + 8 * i)
            t = self.types[cls]
            self.methods.append((t[1:-1] if t[0] == "L" else t, name(n) + protos[proto]))

    def type_list(self, off):
        if not off:
            return []
        n = struct.unpack_from("<I", self.d, off)[0]
        return [self.types[i] for i in struct.unpack_from(f"<{n}H", self.d, off + 4)]

    def classes(self):
        """Yield (name, [superclass and interfaces], [(member, code offset)]); a field has code offset None."""
        d = self.d
        for i in range(self.class_n):
            cls, _flags, sup, ifaces, _s, _a, off, _v = struct.unpack_from("<8I", d, self.class_off + 32 * i)
            parents = ([self.types[sup][1:-1]] if sup != NO_INDEX else []) + [t[1:-1] for t in self.type_list(ifaces)]
            members = []
            if off:
                counts = []
                for _ in range(4):
                    n, off = uleb(d, off)
                    counts.append(n)
                for n in counts[:2]:
                    idx = 0
                    for _ in range(n):
                        diff, off = uleb(d, off)
                        _, off = uleb(d, off)
                        idx += diff
                        members.append((self.fields[idx][1], None))
                for n in counts[2:]:
                    idx = 0
                    for _ in range(n):
                        diff, off = uleb(d, off)
                        _, off = uleb(d, off)
                        code, off = uleb(d, off)
                        idx += diff
                        members.append((self.methods[idx][1], code))
            yield self.types[cls][1:-1], parents, members

    def references(self, code):
        """Yield ("m" or "f", index) for every invoke and field access in the method at this code offset."""
        d = self.d
        o = code + 16
        end = o + 2 * struct.unpack_from("<I", d, code + 12)[0]
        while o < end:
            op = d[o]
            if op == 0 and d[o + 1]:  # payload of a switch or an array initialiser
                size = struct.unpack_from("<H", d, o + 2)[0]
                if d[o + 1] == 1:
                    o += 2 * (size * 2 + 4)
                elif d[o + 1] == 2:
                    o += 2 * (size * 4 + 2)
                else:
                    o += 2 * ((struct.unpack_from("<I", d, o + 4)[0] * size + 1) // 2 + 4)
                continue
            if 0x6E <= op <= 0x78 and op != 0x73 or op in (0xFA, 0xFB):
                yield "m", d[o + 2] | d[o + 3] << 8
            elif 0x52 <= op <= 0x6D:
                yield "f", d[o + 2] | d[o + 3] << 8
            o += 2 * LENGTH[op]


class Api:
    """api-versions.xml: when each platform class and member appeared."""

    def __init__(self, path):
        level = lambda e, default: int(float(e.get("since", default)))  # noqa: E731
        self.classes = {}
        for c in ET.parse(path).getroot().iter("class"):
            since = level(c, 1)
            parents, members = [], {}
            for e in c:
                if e.tag in ("extends", "implements"):
                    parents.append((e.get("name"), level(e, since)))
                else:
                    members[e.get("name")] = level(e, since)
            self.classes[c.get("name")] = (since, parents, members)

    def since(self, cls, member):
        """The first API level where cls has the member, inherited ones included; None when the SDK does not list it."""
        if cls not in self.classes:
            return None
        since, parents, members = self.classes[cls]
        found = [members[member]] if member in members else []
        if not member.startswith("<init>"):
            for parent, parent_since in parents:
                level = self.since(parent, member)
                if level is not None:
                    found.append(max(level, parent_since))
        return max(since, min(found)) if found else None


def read_defs(data):
    return {name: (parents, {m for m, _ in members}) for name, parents, members in Dex(data).classes()}


def platform_owners(cls, member, defs):
    """The platform classes in which a reference to cls.member may resolve (none when the app defines it)."""
    if cls not in defs:
        return [cls] if cls.startswith(PLATFORM) else []
    parents, members = defs[cls]
    if member in members:
        return []
    return [owner for p in parents for owner in platform_owners(p, member, defs)]


def defined_in_app(cls, member, defs):
    if cls not in defs:
        return False
    parents, members = defs[cls]
    return member in members or any(defined_in_app(p, member, defs) for p in parents)


_api = _defs = _min_sdk = None
_outlines = _outline_methods = frozenset()


def _init(api, defs, min_sdk, outline_methods, outlines):
    global _api, _defs, _min_sdk, _outline_methods, _outlines
    _api, _defs, _min_sdk, _outline_methods, _outlines = api, defs, min_sdk, outline_methods, outlines


def is_outline(cls, member):
    return (cls, None) in _outline_methods or (cls, member.split("(")[0]) in _outline_methods


def new_members(dex):
    """{("m" or "f", index): [(called class, called member, API level)]} for the platform members newer than minSdk."""
    new = {}
    for kind, table in (("m", dex.methods), ("f", dex.fields)):
        for i, (cls, member) in enumerate(table):
            if defined_in_app(cls, member, _defs):
                continue
            levels = [(lvl, o) for o in platform_owners(cls, member, _defs) if (lvl := _api.since(o, member))]
            unlisted = not levels and cls.startswith(JAVA) and cls not in _defs and cls not in UNLISTED
            if unlisted and (kind == "m" or cls not in _api.classes):  # a whole class, or a method, that no SDK lists
                new[kind, i] = [(cls, member, UNKNOWN)]
            elif levels and min(levels)[0] > _min_sdk:
                new[kind, i] = [(min(levels)[1], member, min(levels)[0])]
    return new


def sdk_int_references(dex):
    return {("f", i) for i, f in enumerate(dex.fields) if f == ("android/os/Build$VERSION", "SDK_INT")}


def scan_outlines(data):
    """{(class, method): [(called class, called member, API level)]} for the outline helpers of one DEX file.

    Without the helpers that check the version themselves (D8's ExecutorService.close).
    """
    dex = Dex(data)
    new, sdk_int, found = new_members(dex), sdk_int_references(dex), {}
    for name, _parents, members in dex.classes():
        for member, code in members:
            if code and is_outline(name, member):
                refs = set(dex.references(code))
                hits = [t for ref in refs for t in new.get(ref, ())]
                if hits and not refs & sdk_int:
                    found[name, member] = hits
    return found


def scan(data):
    """Return [(caller class, caller method, called class, called member, API level, guarded)]."""
    dex = Dex(data)
    new = new_members(dex)
    new.update((("m", i), _outlines[ref]) for i, ref in enumerate(dex.methods) if ref in _outlines)
    if not new:
        return []
    sdk_int = sdk_int_references(dex)
    found = []
    for name, _parents, members in dex.classes():
        for member, code in members:
            if not code or is_outline(name, member):
                continue
            refs = set(dex.references(code))
            hits = refs & new.keys()
            if hits:
                guarded = bool(refs & sdk_int) or bool(GUARDED_CLASS.search(name))
                found += [(name, member, *target, guarded) for h in hits for target in new[h]]
    return found


CLASS_LINE = re.compile(r"^(\S+) -> (\S+):$")
METHOD_LINE = re.compile(r"^\s+(\d+:\d+:)?\S+ ([^\s(]+)\(.*?\)(?::\d+(?::\d+)?)? -> (\S+)$")


def read_mapping(path):
    """R8's mapping.txt as {obfuscated class: (class, {obfuscated method: [method]}, {obfuscated method: {holders}})}.

    Lines with the same line range and new name are one inlined stack, outermost (the real method) last. A method that
    R8 moved in keeps its first class in its name. Holders are the classes that inlined or moved code came from.
    """
    mapping, methods, holders, previous = {}, {}, {}, None
    with open(path, encoding="utf-8") as f:
        for line in f:
            if m := CLASS_LINE.match(line):
                methods, holders, previous = {}, {}, None
                mapping[m[2]] = (m[1], methods, holders)
            elif m := METHOD_LINE.match(line):
                span, name, new = m.groups()
                holder = name.rpartition(".")[0]
                names = methods.setdefault(new, [])
                if span and (span, new) == previous:
                    names.pop()
                names.append(name)
                previous = (span, new)
                if holder:
                    holders.setdefault(new, set()).add(holder)
    return mapping


def merged_code(holders):
    """The classes whose code R8 put in a method, one package per line.

    All of them: an allow-list entry must cover each, LANGUAGE ones excepted.
    """
    packages = {}
    for package, _, cls in (h.rpartition(".") for h in sorted(holders)):
        packages.setdefault(package, []).append(cls)
    lines = "".join(f"\n        {p}: {', '.join(classes)}" for p, classes in sorted(packages.items()))
    return f", which contains code of{lines}" if lines else ""


def dex_files(paths):
    for p in map(Path, paths):
        if p.is_dir():
            yield from (f.read_bytes() for f in sorted(p.rglob("*.dex")))
        elif p.suffix == ".dex":
            yield p.read_bytes()
        else:
            with zipfile.ZipFile(p) as z:
                yield from (z.read(n) for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n))


def read_allow_list(path):
    entries = []
    for n, line in enumerate(path.read_text().splitlines(), 1):
        rule, _, reason = line.partition("#")
        if not rule.strip():
            continue
        if len(rule.split()) != 2 or not reason.strip():
            sys.exit(f"{path}:{n}: expected `<caller glob> <class.member glob>  # reason`")
        entries.append(tuple(rule.split()))
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("paths", nargs="+")
    parser.add_argument("--min-sdk", type=int, default=23)
    parser.add_argument("--mapping", type=Path, help="mapping.txt of an R8 build: report the original names")
    parser.add_argument("--allow", type=Path, default=ROOT / "scripts/dex-api-level-allow.txt")
    parser.add_argument("--api-versions", type=Path)
    parser.add_argument("--all", action="store_true", help="print guarded and allowed calls too")
    args = parser.parse_args()

    versions = args.api_versions
    if not versions:
        sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or "/opt/android-sdk"
        level = lambda p: int(re.search(r"android-(\d+)", str(p)).group(1))  # noqa: E731
        candidates = sorted(Path(sdk, "platforms").glob("android-[0-9]*/data/api-versions.xml"), key=level)
        if not candidates:
            print(f"check-dex-api-level: no api-versions.xml under {sdk}/platforms", file=sys.stderr)
            return 2
        versions = candidates[-1]
    dexes = list(dex_files(args.paths))
    if not dexes:
        print(f"check-dex-api-level: no DEX files in {' '.join(args.paths)}", file=sys.stderr)
        return 2
    mapping = read_mapping(args.mapping) if args.mapping else {}
    allow = read_allow_list(args.allow) if args.allow.exists() else []
    api = Api(versions)

    workers = min(4, os.cpu_count() or 1, len(dexes))
    with ProcessPoolExecutor(workers) as pool:
        defs = {}
        for part in pool.map(read_defs, dexes):
            defs.update(part)
    # (class, None) when the whole class is an outline helper, (class, method) for a helper that R8 moved elsewhere.
    outline_methods = {(c, None) for c in defs if OUTLINE in mapping.get(c.replace("/", "."), (c,))[0]}
    outline_methods |= {(c.replace(".", "/"), new) for c, (_, methods, _) in mapping.items()
                        for new, names in methods.items() if any(OUTLINE in n for n in names)}
    outlines = {}
    with ProcessPoolExecutor(workers, initializer=_init,
                             initargs=(api, defs, args.min_sdk, outline_methods, outlines)) as pool:
        for part in pool.map(scan_outlines, dexes):
            outlines.update(part)
    with ProcessPoolExecutor(workers, initializer=_init,
                             initargs=(api, defs, args.min_sdk, outline_methods, outlines)) as pool:
        found = {f for part in pool.map(scan, dexes) for f in part}

    used, calls, skipped = set(), {}, 0
    for caller, method, cls, member, level, guarded in sorted(found):
        caller, method, sources = caller.replace("/", "."), method.split("(")[0], ()
        if caller in mapping:
            caller, methods, holders = mapping[caller]
            inlined = {h for h in holders.get(method, ()) if "." in h}
            guarded = guarded or any(map(GUARDED_CLASS.search, [caller, *inlined]))
            names = list(dict.fromkeys(methods.get(method, [method])))
            origins = {n.rpartition(".")[0] for n in names} - {""}
            # A method that R8 moved in from another class; that class is a bare name when it is in the same package.
            if len(origins) == 1 and all("." in n for n in names) and "." in min(origins):
                caller = origins.pop()
            method = "|".join(dict.fromkeys(n.rpartition(".")[2] for n in names))
            sources = {s for s in inlined if not s.startswith(LANGUAGE)}
            method += merged_code(inlined - {caller})
        target = f"{cls}.{member.split('(')[0]}".replace("/", ".")
        # R8 merges unrelated methods, so a version check or an Api26Impl in the same method says little about who makes the
        # call. Good enough for android.*, which libraries for Android guard; java.* calls need an allow-list entry.
        guarded = guarded and not cls.startswith(JAVA)
        match = [a for a in allow if fnmatchcase(target, a[1])
                 and all(any(fnmatchcase(c, glob) for glob in a[0].split(",")) for c in {caller, *sources})]
        if not guarded:
            used.update(match)
        if guarded or match:
            skipped += 1
            if not args.all:
                continue
        note = " [guarded]" if guarded else " [allowed]" if match else ""
        calls.setdefault((level, target + note), []).append(f"{caller}.{method}")
    for (level, target), callers in sorted(calls.items(), key=lambda c: c[0][1]):
        print(f"API {'?' if level == UNKNOWN else level}  {target}")
        for c in sorted(set(callers)):
            print(f"    called by {c}")
    for a in allow:
        if a not in used:
            print(f"note: allow-list entry matches nothing: {' '.join(a)}")
    bad = len(found) - skipped
    print(f"check-dex-api-level: {'FAILED' if bad else 'OK'}, {bad} calls newer than API {args.min_sdk} "
          f"({skipped} guarded or allowed) in {len(dexes)} DEX files, {len(defs)} classes")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
