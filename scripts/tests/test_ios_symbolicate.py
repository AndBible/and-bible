import importlib.util
import os
import stat
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("ios_symbolicate", SCRIPTS / "ios_symbolicate.py")
sym = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sym)


def macho(text_vmaddr, uuid=bytes(range(16)), extra_segment_first=True):
    """A header-only 64-bit arm64 Mach-O: optional __PAGEZERO segment, __TEXT segment, LC_UUID."""
    def seg(name, vmaddr):
        return struct.pack("<II16sQQQQiiII", 0x19, 72, name, vmaddr, 0x1000, 0, 0, 0, 0, 0, 0)
    cmds = b""
    if extra_segment_first:
        cmds += seg(b"__PAGEZERO", 0)
    cmds += seg(b"__TEXT", text_vmaddr)
    cmds += struct.pack("<II16s", 0x1B, 24, uuid)
    n = 3 if extra_segment_first else 2
    return struct.pack("<IiiIIIII", 0xFEEDFACF, 0x0100000C, 0, 10, n, len(cmds), 0, 0) + cmds


class MachoTest(unittest.TestCase):
    def test_reads_text_vmaddr_and_uuid_skipping_pagezero(self):
        text, uuid = sym.read_macho(macho(0x100000000))
        self.assertEqual(text, 0x100000000)
        self.assertEqual(uuid, "00010203-0405-0607-0809-0A0B0C0D0E0F")

    def test_fat64_binary_picks_arm64_slice(self):
        thin = macho(0x8000)
        fat = struct.pack(">II", 0xCAFEBABF, 2)
        fat += struct.pack(">iiQQII", 7, 3, 80, 8, 12, 0)
        fat += struct.pack(">iiQQII", 0x0100000C, 0, 160, len(thin), 14, 0)
        fat = fat.ljust(160, b"\0") + thin
        self.assertEqual(sym.read_macho(fat)[0], 0x8000)

    def test_fat_binary_picks_arm64_slice(self):
        thin = macho(0x4000)
        fat = struct.pack(">II", 0xCAFEBABE, 2)
        fat += struct.pack(">iiIII", 7, 3, 64, 8, 12)  # x86 slice (garbage)
        fat += struct.pack(">iiIII", 0x0100000C, 0, 128, len(thin), 14)
        fat = fat.ljust(128, b"\0") + thin
        self.assertEqual(sym.read_macho(fat)[0], 0x4000)

    def test_rejects_non_macho_and_missing_text(self):
        with self.assertRaises(ValueError):
            sym.read_macho(b"\x7fELF" + bytes(64))
        with self.assertRaises(ValueError):
            sym.read_macho(struct.pack("<IiiIIIII", 0xFEEDFACF, 0x0100000C, 0, 10, 0, 0, 0, 0))


class FrameRegexTest(unittest.TestCase):
    def offsets(self, line):
        return [o for o, _s, _e in sym.frame_matches(line)]

    def test_in_app_and_macos_forms(self):
        self.assertEqual(self.offsets("    at 2   AndBible + 26314735"), [26314735])
        self.assertEqual(self.offsets("AndBible 0x100fffd5f /x/AndBible.app/AndBible + 2211167"), [2211167])
        self.assertEqual(self.offsets("... SwiftUI runApp, AndBible + 44787 (main), dyld start"), [44787])

    def test_apple_load_address_form(self):
        self.assertEqual(self.offsets("3   AndBible                           0x0000000100abc123 0x0000000100000000 + 2211167"), [2211167])

    def test_dladdr_mh_execute_header_form(self):
        self.assertEqual(self.offsets("4   AndBible                           0x0000000100000abc __mh_execute_header + 2748"), [2748])
        self.assertEqual(self.offsets("4   UIKitCore 0x1 __mh_execute_header + 2748"), [])

    def test_other_images_are_left_alone(self):
        self.assertEqual(self.offsets("    at 9   UIKitCore -[UIGestureRecognizerTarget _send] + 123"), [])
        self.assertEqual(self.offsets("    at 1   MyAndBible + 5"), [])
        self.assertEqual(self.offsets("Version: 6.0.1294"), [])


FAKE = """#!/bin/sh
# fake llvm-symbolizer (frames are return addresses: the tool asks for offset - 1): one stanza per input address, a blank line after each
while read a; do
  case "$a" in
  0x10000000f) printf 'inlined()\\nfile.kt:3:1\\nouter()\\nfile.kt:9:5\\n\\n' ;;
  0x10000001f) printf 'kfun:foo\\n/src/foo.kt:7:2\\n\\n' ;;
  *) printf '??\\n??:0:0\\n\\n' ;;
  esac
done
"""


class EndToEndWithFakeSymbolizerTest(unittest.TestCase):
    def test_report_annotated_and_unknown_frames_untouched(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "AndBible").write_bytes(macho(0x100000000))
            fake = d / "fake-symbolizer"
            fake.write_text(FAKE)
            fake.chmod(fake.stat().st_mode | stat.S_IXUSR)
            report = d / "report.txt"
            report.write_text(
                "Build: 2026.1218.075621\n"
                "    at 0   AndBible + 16\n"
                "    at 1   AndBible + 32\n"
                "    at 2   AndBible + 48\n"
                "    at 3   UIKitCore foo + 1\n"
            )
            out = subprocess.run(
                ["python3", "-I", str(SCRIPTS / "ios_symbolicate.py"), "--dwarf", str(d / "AndBible"),
                 "--symbolizer", str(fake), str(report)],
                capture_output=True, text=True, check=True,
            ).stdout.split("\n")
            self.assertEqual(out[0], "Build: 2026.1218.075621")
            self.assertEqual(out[1], "    at 0   AndBible + 16   [inlined() (file.kt:3:1) <- outer() (file.kt:9:5)]")
            self.assertEqual(out[2], "    at 1   AndBible + 32   [kfun:foo (/src/foo.kt:7:2)]")
            self.assertEqual(out[3], "    at 2   AndBible + 48")
            self.assertEqual(out[4], "    at 3   UIKitCore foo + 1")

    def test_new_forms_annotated_and_unmatched_lines_warn(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "AndBible").write_bytes(macho(0x100000000))
            fake = d / "fake-symbolizer"
            fake.write_text(FAKE + "# args: $@\n")
            fake.chmod(fake.stat().st_mode | stat.S_IXUSR)
            report = d / "report.txt"
            report.write_text(
                "3   AndBible   0x100000010 0x100000000 + 16\n"
                "4   AndBible   0x100000020 __mh_execute_header + 32\n"
                "App: AndBible build with no frame\n"
            )
            r = subprocess.run(["python3", "-I", str(SCRIPTS / "ios_symbolicate.py"), "--dwarf", str(d / "AndBible"),
                                "--symbolizer", str(fake), str(report)], capture_output=True, text=True, check=True)
            out = r.stdout.split("\n")
            self.assertTrue(out[0].endswith("[inlined() (file.kt:3:1) <- outer() (file.kt:9:5)]"), out[0])
            self.assertTrue(out[1].endswith("[kfun:foo (/src/foo.kt:7:2)]"), out[1])
            self.assertEqual(out[2], "App: AndBible build with no frame")
            self.assertIn("unrecognised AndBible line", r.stderr)
            self.assertIn("App: AndBible build with no frame", r.stderr)
            self.assertEqual(r.stderr.count("unrecognised"), 1)

    def test_symbolizer_gets_default_arch_arm64(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "AndBible").write_bytes(macho(0x100000000))
            fake = d / "fake-symbolizer"
            fake.write_text("#!/bin/sh\necho \"$@\" > " + str(d / "argv") + "\nwhile read a; do printf '??\\n??:0:0\\n\\n'; done\n")
            fake.chmod(fake.stat().st_mode | stat.S_IXUSR)
            report = d / "report.txt"
            report.write_text("AndBible + 16\n")
            subprocess.run(["python3", "-I", str(SCRIPTS / "ios_symbolicate.py"), "--dwarf", str(d / "AndBible"),
                            "--symbolizer", str(fake), str(report)], capture_output=True, text=True, check=True)
            self.assertIn("--default-arch=arm64", (d / "argv").read_text())

    def test_garbage_dwarf_exits_1(self):
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "x").write_bytes(b"not a macho at all, really" * 4)
            r = subprocess.run(["python3", "-I", str(SCRIPTS / "ios_symbolicate.py"), "--dwarf", str(Path(d) / "x"),
                                "--symbolizer", "/bin/true", "/dev/null"], capture_output=True, text=True)
            self.assertEqual(r.returncode, 1)
            self.assertIn("Mach-O", r.stderr)


def find_symbolizer():
    """The same search as scripts/retrace-ios-crash.sh, so the test follows what the tool would use."""
    r = subprocess.run(["bash", "-c", 'set -e; source <(sed -n "/^find_symbolizer()/,/^}/p" "$0"); find_symbolizer', str(SCRIPTS / "retrace-ios-crash.sh")],
                       capture_output=True, text=True)
    return r.stdout.strip() if r.returncode == 0 and r.stdout.strip() else None


FIXTURE = Path(__file__).resolve().parent / "fixtures" / "ios-dsym"


class RealDsymTest(unittest.TestCase):
    """A real arm64 Mach-O dSYM (scripts/tests/fixtures/ios-dsym/fixture.c, built with clang -g and dsymutil on the Mac)
    through the real llvm-symbolizer, via the user-facing script. Skipped where no llvm-symbolizer exists."""

    def test_frames_resolve_to_function_and_source_line(self):
        symbolizer = find_symbolizer()
        if not symbolizer:
            self.skipTest("no llvm-symbolizer")
        # __TEXT is at 0x100000000; inner_add 0x460, outer_twice 0x498, main 0x4b4 (nm of the fixture binary)
        report = "Build: 2026.1221.900002\n" + "".join(
            "    at %d   AndBible + %d\n" % (i, off)
            for i, off in enumerate([0x460 + 0x14, 0x498 + 0x10, 0x4B4 + 4])
        ) + "    at 3   UIKitCore -[UIView removeFromSuperview] + 119\n"
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / "r.txt").write_text(report)
            r = subprocess.run([str(SCRIPTS / "retrace-ios-crash.sh"), "--dsym", str(FIXTURE / "fixture-dwarf"), str(Path(d) / "r.txt")],
                               capture_output=True, text=True, env={**os.environ, "LLVM_SYMBOLIZER": symbolizer})
        self.assertEqual(r.returncode, 0, r.stderr)
        lines = r.stdout.split("\n")
        self.assertTrue(lines[1].endswith("[inner_add (fixture.c:3:15)]"), lines[1])
        self.assertTrue(lines[2].endswith("[outer_twice (fixture.c:8:12)]"), lines[2])
        self.assertTrue(lines[3].endswith("[main (fixture.c:10:0)]"), lines[3])
        self.assertEqual(lines[4], "    at 3   UIKitCore -[UIView removeFromSuperview] + 119")
        self.assertIn("A469E9EF-A5E9-3CA3-8460-9AAE33C505DF", r.stderr)


if __name__ == "__main__":
    unittest.main()
