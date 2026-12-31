#!/usr/bin/env python3
"""scripts/check-dex-api-level.py on small DEX files built with javac + d8 (#3856).

Needs a JDK, the Android SDK build-tools d8 and a platform with data/api-versions.xml.
Run: python3 -m unittest discover -s scripts/tests -p test_check_dex_api_level.py
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/check-dex-api-level.py"
SDK = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or "/opt/android-sdk")
D8 = next(iter(sorted(SDK.glob("build-tools/*/d8"), reverse=True)), None)
JARS = [p for p in sorted(SDK.glob("platforms/android-*/android.jar")) if (p.parent / "data/api-versions.xml").exists()]


# One package per case, compiled together (one javac and one d8 run) and checked separately.
SOURCES = {
    # The call of commonmark 0.24.0's Parser$Builder.
    "guarded/J.java": """package guarded; public class J {
        static void f(Object o) {
            if (android.os.Build.VERSION.SDK_INT >= 30) java.util.Objects.requireNonNullElseGet(o, () -> "x"); } }""",
    "commonmark/Parser.java": """package commonmark; public class Parser {
        static Object f(Object o) { return java.util.Objects.requireNonNullElseGet(o, () -> "x"); } }""",
    "replaced/A.java": """package replaced; public class A {
        static Object f(Object o) { return java.util.Objects.requireNonNullElse(o, java.util.List.of(o)); }
        static int g(long a) { return Long.hashCode(a) + Math.floorMod(5, 3); } }""",
    "inherited/Old.java": """package inherited; public class Old {
        static int f(java.util.ArrayList<String> l) { return l.size(); } }""",
    "inherited/New.java": """package inherited; public class New {
        static class Mine extends java.util.HashMap<String, String> { }
        static class Own extends java.util.HashMap<String, String> {
            public String getOrDefault(Object k, String d) { return d; } }
        static String bad(Mine m) { return m.getOrDefault("a", "b"); }
        static String good(Own m) { return m.getOrDefault("a", "b"); } }""",
    "field/F.java": """package field; public class F {
        static Object f() { return android.icu.text.DateFormat.Field.YEAR; } }""",
    "guarded/G.java": """package guarded; public class G {
        static void f(android.app.Activity a) {
            if (android.os.Build.VERSION.SDK_INT >= 24) a.isInMultiWindowMode(); } }""",
    # The shape of D8's and R8's outline helpers; "a" stands for a helper that R8 moved into an unrelated class.
    "outline/Lib$$ExternalSyntheticApiModelOutline0.java": """package outline; class Lib$$ExternalSyntheticApiModelOutline0 {
        static Object m(Object o) { return java.util.Objects.requireNonNullElseGet(o, () -> "x"); } }""",
    "outline/Lib.java": """package outline; public class Lib {
        static Object f(Object o) { return Lib$$ExternalSyntheticApiModelOutline0.m(o); } }""",
    "moved/a.java": """package moved; public class a {
        static Object b(Object o) { return java.util.Objects.requireNonNullElseGet(o, () -> "x"); }
        static Object c(Object o) { return o; } }""",
    "moved/d.java": """package moved; public class d { static Object e(Object o) { return a.b(o); } }""",
    # java.* classes that no Android has, so api-versions.xml does not list them.
    "unlisted/U.java": """package unlisted; public class U {
        static long pid() { return ProcessHandle.current().pid(); }
        static Object bean() { return java.lang.management.ManagementFactory.getRuntimeMXBean(); }
        static Object http() { return java.net.http.HttpClient.newHttpClient(); }
        static Object color() { return java.awt.Color.RED; }
        static int length(StringBuilder b) { return b.length(); } }""",
    # Switch and array payloads and wide constants before the call must not derail the instruction walk.
    "walk/W.java": """package walk; public class W {
        static long f(int i, Object o) {
            int[] a = {1, 2, 3, 4, 5, 6, 7}; long l = 0x123456789ABCDEFL; double d = 1.5;
            switch (i) { case 1: l++; break; case 2: l--; break; case 3: l *= 3; break; default: }
            switch (i) { case 1: l++; break; case 1000: l--; break; case 90000: l *= 3; break; default: }
            java.util.Objects.requireNonNullElseGet(o, () -> "x");
            return l + a[i] + (long) d; }
        static Object g(Object o) { return java.util.Objects.requireNonNullElseGet(o, () -> "x"); } }""",
}


@unittest.skipUnless(D8 and JARS and shutil.which("javac"), "needs javac, d8 and an Android platform")
class DexApiLevelCheckTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tmp = Path(tempfile.mkdtemp())
        cls.addClassCleanup(shutil.rmtree, tmp)
        for rel, text in SOURCES.items():
            (tmp / "src" / rel).parent.mkdir(parents=True, exist_ok=True)
            (tmp / "src" / rel).write_text(text)
        (tmp / "classes").mkdir()
        (tmp / "dex").mkdir()
        subprocess.run(["javac", "--release", "11", "-cp", str(JARS[-1]), "-d", str(tmp / "classes"),
                        *map(str, (tmp / "src").rglob("*.java"))], check=True)
        subprocess.run([str(D8), "--min-api", "23", "--file-per-class", "--lib", str(JARS[-1]), "--output",
                        str(tmp / "dex"), *map(str, (tmp / "classes").rglob("*.class"))], check=True)

    def check(self, package, allow="", *args):
        """Run the check on the DEX code of one package; return (exit code, stdout)."""
        allow_list = self.tmp / "allow.txt"
        allow_list.write_text(allow)
        r = subprocess.run([sys.executable, "-I", str(SCRIPT), str(self.tmp / "dex" / package),
                            "--allow", str(allow_list), *args], capture_output=True, text=True)
        self.assertEqual("", r.stderr)
        return r.returncode, r.stdout

    def test_call_that_d8_does_not_replace_fails_and_names_the_caller(self):
        code, out = self.check("commonmark")
        self.assertEqual(1, code)
        self.assertIn("API 30  java.util.Objects.requireNonNullElseGet\n    called by commonmark.Parser.f\n", out)

    def test_min_sdk_is_the_limit(self):
        self.assertEqual(0, self.check("commonmark", "", "--min-sdk", "30")[0])
        self.assertEqual(1, self.check("commonmark", "", "--min-sdk", "29")[0])

    def test_calls_that_d8_replaces_pass(self):
        code, out = self.check("replaced")
        self.assertEqual(0, code, out)

    def test_inherited_and_overridden_members_resolve(self):
        code, out = self.check("inherited")
        self.assertEqual(1, code)
        self.assertIn("inherited.New.bad", out)
        self.assertNotIn("inherited.New.good", out)
        self.assertNotIn("inherited.Old", out)

    def test_new_field_is_found(self):
        code, out = self.check("field")
        self.assertEqual(1, code)
        self.assertIn("android.icu.text.DateFormat$Field.YEAR", out)

    def test_guard_in_the_same_method_is_accepted_but_shown_with_all(self):
        code, out = self.check("guarded")
        self.assertNotIn("isInMultiWindowMode", out)
        self.assertEqual(1, code, "a java.* call needs an allow-list entry even with a version check")
        self.assertIn("called by guarded.J.f\n", out)
        self.assertIn("isInMultiWindowMode [guarded]", self.check("guarded", "", "--all")[1])

    def test_allow_list(self):
        code, out = self.check("commonmark",
                               "commonmark.* java.util.Objects.*  # test\nlib.B java.x.*  # stale\n")
        self.assertEqual(0, code, out)
        self.assertIn("matches nothing: lib.B java.x.*", out)

    def test_outline_helper_is_reported_as_its_caller(self):
        code, out = self.check("outline")
        self.assertEqual(1, code)
        self.assertIn("requireNonNullElseGet\n    called by outline.Lib.f\n", out)
        self.assertNotIn("called by outline.Lib$$", out)

    def test_mapping_finds_moved_outline_helpers_and_original_names(self):
        mapping = self.tmp / "mapping.txt"
        mapping.write_text(
            "okio.Unrelated -> moved.a:\n"
            "    1:5:java.lang.Object lib.Parser$$ExternalSyntheticApiModelOutline0.m(java.lang.Object):0:0 -> b\n"
            "    1:1:java.lang.Object keep(java.lang.Object):3:3 -> c\n"
            "lib.Parser -> moved.d:\n"
            "    1:1:java.lang.Object lib.Helper.inlined(java.lang.Object):7:7 -> e\n"
            "    1:1:java.lang.Object build(java.lang.Object):9 -> e\n")
        code, out = self.check("moved", "", "--mapping", str(mapping))
        self.assertEqual(1, code)
        self.assertIn("requireNonNullElseGet\n    called by lib.Parser.build, which contains code of\n        lib: Helper\n", out)
        self.assertNotIn("okio.Unrelated", out)
        # An allow-list entry must cover the merged code too, not only the class it ended up in.
        for globs, expected in (("lib.Parser", 1), ("lib.Parser,lib.Help*", 0)):
            self.assertEqual(expected, self.check("moved", f"{globs} java.*  # test\n", "--mapping", str(mapping))[0])

    def test_every_class_that_an_allow_list_entry_must_cover_is_printed(self):
        holders = [f"androidx.work.Dao{i}" for i in range(7)] + ["org.commonmark.parser.Parser$Builder", "org.other.Z"]
        mapping = self.tmp / "mapping.txt"
        mapping.write_text("lib.Merged -> moved.a:\n" + "".join(
            f"    1:1:java.lang.Object {h}.inlined{i}(java.lang.Object):7:7 -> b\n"
            f"    1:1:java.lang.Object build(java.lang.Object):9 -> b\n" for i, h in enumerate(holders)))
        expected = ("    called by lib.Merged.build, which contains code of\n"
                    f"        androidx.work: {', '.join(f'Dao{i}' for i in range(7))}\n"
                    "        org.commonmark.parser: Parser$Builder\n"
                    "        org.other: Z\n")
        for args in ((), ("--all",)):
            code, out = self.check("moved", "", "--mapping", str(mapping), *args)
            self.assertEqual(1, code)
            self.assertIn(expected, out)

    def test_java_classes_that_the_sdk_does_not_list_are_unknown_api(self):
        code, out = self.check("unlisted")
        self.assertEqual(1, code, out)
        for target in ("java.lang.ProcessHandle.current", "java.lang.management.ManagementFactory.getRuntimeMXBean",
                       "java.net.http.HttpClient.newHttpClient", "java.awt.Color.RED"):
            self.assertIn(f"API ?  {target}\n", out)
        self.assertNotIn("StringBuilder", out)
        self.assertEqual(0, self.check("unlisted", "unlisted.U java.*  # test\n")[0])

    def test_every_instruction_is_walked(self):
        code, out = self.check("walk")
        self.assertEqual(1, code)
        self.assertIn("called by walk.W.f\n    called by walk.W.g\n", out)

    def test_nothing_to_scan_is_an_error(self):
        with tempfile.TemporaryDirectory() as empty:
            r = subprocess.run([sys.executable, "-I", str(SCRIPT), empty], capture_output=True, text=True)
        self.assertEqual(2, r.returncode)


if __name__ == "__main__":
    unittest.main()
