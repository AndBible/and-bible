"""Tests for scripts/release/ms_store_listing.py (Microsoft Store listing update through the submission API).

Standard-library unittest (CI installs only PyYAML): python3 -m unittest discover -s scripts/release/tests -p test_ms_store_listing.py
"""
import base64
import contextlib
import copy
import http.client
import io
import json
import os
import signal
import struct
import sys
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path
from unittest import mock
from urllib.parse import parse_qs, urlsplit

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / "scripts" / "release"))
import ms_store_listing as msl  # noqa: E402
import store_locales  # noqa: E402

PLAY_LOCALES = sorted(store_locales.MS_STORE_LOCALES)


def png(width=1920, height=1080) -> bytes:
    """A minimal valid RGB PNG of the given size (one zero-filled IDAT)."""
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff)
    raw = zlib.compress(b"\x00" * (1 + 3 * width) * 1, 9)  # one row is enough for the parser
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", raw) + chunk(b"IEND", b""))


CSV_ROWS = [
    ("Description", "2", "Text", "English description from the CSV, ignored"),
    ("ReleaseNotes", "3", "Text", "CSV notes, ignored"),
    ("Title", "4", "Text", "AndBible: Bible Study"),
    ("ShortTitle", "5", "Text", "AndBible"),
    ("SortTitle", "6", "Text", ""),
    ("VoiceTitle", "7", "Text", "And Bible"),
    ("ShortDescription", "8", "Text", "ignored"),
    ("DevStudio", "9", "Text", "AndBible Open Source Project"),
    ("CopyrightTrademarkInformation", "12", "Text", "© 2026 AndBible contributors."),
    ("AdditionalLicenseTerms", "13", "Text", "GPL v3"),
    ("DesktopScreenshot1", "100", "Relative path (or URL to file in Partner Center)", "01-a.png"),
    ("Feature1", "700", "Text", "Read offline"),
    ("Feature2", "701", "Text", "Compare translations"),
    ("Feature3", "702", "Text", ""),
    ("SearchTerm1", "900", "Text", "Bible"),
    ("SearchTerm2", "901", "Text", "study"),
    ("SearchTerm3", "902", "Text", ""),
]


def yaml_text(description, short, notes):
    def block(text):
        return "\n".join("  " + line if line else "" for line in text.split("\n"))
    return f"description: |-\n{block(description)}\nshort_description: |-\n{block(short)}\nrelease_notes: |-\n{block(notes)}\n"


class Fixture:
    """A fake repository root with the three sources."""

    def __init__(self, root: Path, locales=PLAY_LOCALES, shot_langs=("en",)):
        self.root = root
        store = root / "packaging/windows/store"
        (store / "translations").mkdir(parents=True)
        with open(store / "listing.csv", "w", encoding="utf-8-sig", newline="") as f:
            import csv
            w = csv.writer(f)
            w.writerow(["Field", "ID", "Type (Type)", "default", "en"])
            for field, rid, kind, value in CSV_ROWS:
                w.writerow([field, rid, kind, "", value])
        for play in locales:
            self.translation(play, f"Description {play}\n\nSecond paragraph.", f"Short {play}", f"Notes {play}")
        for lang in shot_langs:
            self.shots(lang, ["01-strongs.png", "02-studypad.png"])

    def translation(self, play, description, short, notes):
        path = self.root / "packaging/windows/store/translations" / f"{play}.yaml"
        path.write_text(yaml_text(description, short, notes), encoding="utf-8")

    def shots(self, lang, names, size=(1920, 1080)):
        folder = self.root / "store-screenshots/windows" / lang
        folder.mkdir(parents=True, exist_ok=True)
        for name in names:
            (folder / name).write_bytes(png(*size))


class LocaleTableTest(unittest.TestCase):
    def test_every_translation_in_the_repo_has_a_store_language(self):
        files = sorted(p.stem for p in (REPO / "packaging/windows/store/translations").glob("*.yaml"))
        self.assertEqual(47, len(files))
        self.assertEqual(files, PLAY_LOCALES)

    def test_store_keys_are_unique_lowercase_and_never_alias_another_language(self):
        keys = [key for key, _ in store_locales.MS_STORE_LOCALES.values()]
        self.assertEqual(len(keys), len(set(keys)))
        seen = {}
        for play, (key, aliases) in store_locales.MS_STORE_LOCALES.items():
            for code in (key, *aliases):
                self.assertEqual(code, code.lower(), play)
                self.assertNotIn(code, seen, f"{code} of {play} also belongs to {seen.get(code)}")
                seen[code] = play

    def test_language_codes_that_differ_from_play(self):
        self.assertEqual("he-il", store_locales.MS_STORE_LOCALES["iw-IL"][0])
        self.assertEqual("nb-no", store_locales.MS_STORE_LOCALES["no-NO"][0])
        self.assertEqual("sr-cyrl-rs", store_locales.MS_STORE_LOCALES["sr"][0])
        # Neutral `sr` is Serbian (Latin) in Microsoft's table; our Serbian text is Cyrillic.
        self.assertNotIn("sr", store_locales.MS_STORE_LOCALES["sr"][1])

    def test_resolve_languages_accepts_play_and_store_codes(self):
        self.assertEqual(["fi-FI", "iw-IL"], msl.resolve_languages("fi-FI, he-il"))
        self.assertEqual(["en-US", "zh-TW"], msl.resolve_languages("EN-us,zh-hant"))
        self.assertEqual(PLAY_LOCALES, msl.resolve_languages(""))
        with self.assertRaises(msl.ListingError):
            msl.resolve_languages("fi,xx-YY")


class ManifestLanguagesTest(unittest.TestCase):
    """The MSIX manifest declares the listing languages (desktopApp/build.gradle.kts reads the same JSON)."""

    def test_json_is_the_single_table(self):
        path = Path(store_locales.__file__).with_name("ms_store_locales.json")
        table = json.loads(path.read_text(encoding="utf-8"))
        self.assertEqual({k: (v[0], tuple(v[1])) for k, v in table.items()}, store_locales.MS_STORE_LOCALES)
        self.assertEqual(47, len(table))
        self.assertIn("en-us", [v[0] for v in table.values()])

    def test_template_takes_languages_from_the_build(self):
        root = Path(__file__).resolve().parents[3] / "desktopApp"
        self.assertIn("@RESOURCE_LANGUAGES@", (root / "packaging/windows/AppxManifest.xml.template").read_text())
        self.assertIn("ms_store_locales.json", (root / "build.gradle.kts").read_text())


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def build(self, languages=None):
        return msl.build_listing(self.root, languages)

    def test_builds_every_language_with_texts_and_fixed_fields(self):
        Fixture(self.root)
        payload, files, problems = self.build()
        self.assertEqual([], problems)
        self.assertEqual(47, len(payload["languages"]))
        fi = payload["languages"]["fi-fi"]
        self.assertEqual("fi-FI", fi["play"])
        base = fi["baseListing"]
        self.assertEqual("Description fi-FI\n\nSecond paragraph.", base["description"])
        self.assertEqual("Short fi-FI", base["shortDescription"])
        self.assertEqual("Notes fi-FI", base["releaseNotes"])
        self.assertEqual("AndBible: Bible Study", base["title"])
        self.assertEqual("AndBible", base["shortTitle"])
        self.assertEqual("", base["sortTitle"])
        self.assertEqual("And Bible", base["voiceTitle"])
        self.assertEqual("AndBible Open Source Project", base["devStudio"])
        self.assertEqual("© 2026 AndBible contributors.", base["copyrightAndTrademarkInfo"])
        self.assertEqual("GPL v3", base["licenseTerms"])
        self.assertEqual(["Bible", "study"], base["keywords"])
        # English features in a Finnish listing would show as untranslated text: features are English-only.
        self.assertNotIn("features", base)
        self.assertEqual(["Read offline", "Compare translations"], payload["languages"]["en-us"]["baseListing"]["features"])

    def test_texts_come_from_yaml_not_from_the_csv(self):
        Fixture(self.root)
        payload, _, _ = self.build()
        self.assertEqual("Description en-US\n\nSecond paragraph.", payload["languages"]["en-us"]["baseListing"]["description"])

    def test_language_without_own_folder_falls_back_to_english_screenshots(self):
        fx = Fixture(self.root)
        fx.shots("fi-FI", ["01-strongs.png", "02-studypad.png", "03-bookmarks.png"])
        payload, files, problems = self.build()
        self.assertEqual([], problems)
        fi = payload["languages"]["fi-fi"]
        self.assertEqual("fi-FI", fi["screenshotFolder"])
        self.assertFalse(fi["screenshotFallback"])
        self.assertEqual(["fi-FI-01-strongs.png", "fi-FI-02-studypad.png", "fi-FI-03-bookmarks.png"], fi["screenshots"])
        de = payload["languages"]["de-de"]
        self.assertEqual("en", de["screenshotFolder"])
        self.assertTrue(de["screenshotFallback"])
        self.assertEqual(["en-01-strongs.png", "en-02-studypad.png"], de["screenshots"])
        # The English images go into the zip once, however many languages share them.
        self.assertEqual(sorted(["en-01-strongs.png", "en-02-studypad.png", "fi-FI-01-strongs.png",
                                 "fi-FI-02-studypad.png", "fi-FI-03-bookmarks.png"]), sorted(files))

    def test_folder_lookup_accepts_short_and_lowercase_codes(self):
        fx = Fixture(self.root)
        fx.shots("de", ["01-x.png"])
        fx.shots("pt-br", ["01-x.png"])
        fx.shots("he", ["01-x.png"])
        payload, _, problems = self.build()
        self.assertEqual([], problems)
        self.assertEqual("de", payload["languages"]["de-de"]["screenshotFolder"])
        self.assertEqual("pt-br", payload["languages"]["pt-br"]["screenshotFolder"])
        self.assertEqual("he", payload["languages"]["he-il"]["screenshotFolder"])
        # pt (neutral) would be European Portuguese; a pt-br folder must never feed pt-PT.
        self.assertEqual("en", payload["languages"]["pt-pt"]["screenshotFolder"])

    def test_folder_lookup_accepts_the_android_code_the_capture_script_writes(self):
        cases = {"iw-IL": ("he-il", "iw"), "pt-BR": ("pt-br", "pt-rBR"), "sr": ("sr-cyrl-rs", "b+sr+RS"),
                 "zh-CN": ("zh-cn", "zh-rCN"), "zh-TW": ("zh-tw", "zh-rTW")}
        for play, (key, folder) in cases.items():
            with self.subTest(play=play):
                root = Path(tempfile.mkdtemp(dir=self.root))
                fx = Fixture(root)
                fx.shots(folder, ["01-x.png"])
                payload, _, problems = msl.build_listing(root, [play])
                self.assertEqual([], problems)
                self.assertEqual(folder, payload["languages"][key]["screenshotFolder"])
                self.assertFalse(payload["languages"][key]["screenshotFallback"])

    def test_two_folders_for_one_language_are_an_error(self):
        fx = Fixture(self.root)
        fx.shots("he", ["01-x.png"])
        fx.shots("iw", ["01-x.png"])
        with self.assertRaisesRegex(msl.ListingError, "he, iw"):
            self.build()

    def test_only_numbered_pngs_are_screenshots(self):
        fx = Fixture(self.root)
        folder = self.root / "store-screenshots/windows/en"
        (folder / "notes.txt").write_text("x")
        (folder / "raw.png").write_bytes(png())
        payload, _, _ = self.build()
        self.assertEqual(["en-01-strongs.png", "en-02-studypad.png"], payload["languages"]["en-us"]["screenshots"])

    def test_limits(self):
        fx = Fixture(self.root)
        fx.translation("fi-FI", "x" * 10001, "s" * 1000, "n" * 1500)
        fx.translation("de-DE", "d", "s" * 1001, "n" * 1501)
        _, _, problems = self.build()
        text = "\n".join(problems)
        self.assertIn("fi-FI.yaml: description is 10001 characters, limit 10000", text)
        self.assertIn("de-DE.yaml: short_description is 1001 characters, limit 1000", text)
        self.assertIn("de-DE.yaml: release_notes is 1501 characters, limit 1500", text)
        self.assertNotIn("fi-FI.yaml: short_description", text)
        self.assertNotIn("fi-FI.yaml: release_notes", text)
        self.assertEqual(3, len(problems))

    def test_beta_as_a_word_is_refused_but_not_inside_words(self):
        fx = Fixture(self.root)
        fx.translation("fi-FI", "Kokeile Beta-versiota", "s", "n")
        fx.translation("de-DE", "Alphabetagamma", "s", "n")
        fx.translation("sv-SE", "d", "s", "Fixar i betan")
        _, _, problems = self.build()
        self.assertEqual(1, len(problems), problems)
        self.assertIn("fi-FI.yaml: description contains the word 'beta'", problems[0])

    def test_missing_language_file_and_missing_key_are_errors(self):
        fx = Fixture(self.root)
        (self.root / "packaging/windows/store/translations/ja-JP.yaml").unlink()
        (self.root / "packaging/windows/store/translations/ko-KR.yaml").write_text("description: d\nshort_description: s\n")
        _, _, problems = self.build()
        text = "\n".join(problems)
        self.assertIn("ja-JP.yaml: missing", text)
        self.assertIn("ko-KR.yaml: release_notes is missing or empty", text)

    def test_unknown_translation_file_is_an_error(self):
        fx = Fixture(self.root)
        fx.translation("eo", "d", "s", "n")
        _, _, problems = self.build()
        self.assertTrue(any("eo.yaml: no Microsoft Store language" in p for p in problems), problems)

    def test_languages_limit_the_build(self):
        Fixture(self.root)
        payload, files, problems = self.build(["fi-FI", "de-DE"])
        self.assertEqual([], problems)
        self.assertEqual(["de-de", "fi-fi"], sorted(payload["languages"]))

    def test_screenshot_problems(self):
        fx = Fixture(self.root, shot_langs=())
        _, _, problems = self.build(["en-US"])
        self.assertTrue(any("no screenshots" in p for p in problems), problems)

        fx.shots("en", ["01-small.png"], size=(1280, 720))
        fx.shots("fi-FI", [f"{i:02d}-x.png" for i in range(1, 12)])
        (self.root / "store-screenshots/windows/sv-SE").mkdir()
        (self.root / "store-screenshots/windows/sv-SE/01-bad.png").write_bytes(b"not a png")
        _, _, problems = self.build(["en-US", "fi-FI", "sv-SE"])
        text = "\n".join(problems)
        self.assertIn("01-small.png: 1280x720", text)
        self.assertIn("fi-FI: 11 screenshots, the Store takes at most 10", text)
        self.assertIn("01-bad.png: not a PNG", text)

    def test_write_outputs_makes_a_valid_zip_and_json(self):
        Fixture(self.root)
        payload, files, problems = self.build()
        out = self.root / "out"
        msl.write_outputs(payload, files, out)
        data = json.loads((out / "listing.json").read_text(encoding="utf-8"))
        self.assertEqual(47, len(data["languages"]))
        with zipfile.ZipFile(out / "images.zip") as z:
            self.assertIsNone(z.testzip())
            self.assertEqual(sorted(files), sorted(z.namelist()))
            for name in z.namelist():
                self.assertNotIn("/", name)
                self.assertTrue(z.read(name).startswith(b"\x89PNG"))
        referenced = {n for entry in data["languages"].values() for n in entry["screenshots"]}
        self.assertEqual(set(files), referenced)

    def test_real_repository_sources_build_cleanly(self):
        if not (REPO / "store-screenshots/windows/en").is_dir():
            self.skipTest("store-screenshots submodule not checked out")
        payload, files, problems = msl.build_listing(REPO, None)
        self.assertEqual([], problems)
        self.assertEqual(47, len(payload["languages"]))
        self.assertTrue(files)


def published_submission():
    return {
        "id": "100",
        "status": "PendingCommit",
        "fileUploadUrl": "https://blob.example/ingestion/abc?sv=2014-02-14&sr=b&sig=SIG&se=x&sp=rwl",
        "applicationPackages": [{"fileName": "app.msix", "fileStatus": "Uploaded", "id": "p1", "version": "6.0.1294.0"}],
        "pricing": {"priceId": "Free"},
        "notesForCertification": "keep me",
        "listings": {
            "en": {
                "baseListing": {
                    "description": "old", "features": ["old feature"], "keywords": ["old"],
                    "title": "AndBible: Bible Study", "privacyPolicy": "",
                    "images": [
                        {"fileName": "old1.png", "fileStatus": "Uploaded", "id": "i1", "imageType": "Screenshot"},
                        {"fileName": "logo.png", "fileStatus": "Uploaded", "id": "i2", "imageType": "StoreLogoSquare"},
                    ],
                },
                "platformOverrides": {"Windows81": {"description": "keep override"}},
            },
            "ka-ge": {"baseListing": {"description": "a language we do not manage"}, "platformOverrides": {}},
        },
    }


def small_payload():
    def entry(play, text, shots):
        return {"play": play, "aliases": list(store_locales.MS_STORE_LOCALES[play][1]),
                "baseListing": {"description": text, "shortDescription": "s", "releaseNotes": "n", "title": "T",
                                "keywords": ["Bible"]},
                "screenshots": shots, "screenshotFolder": "en", "screenshotFallback": play != "en-US"}
    p = {"productId": "9MZ52K1LQRBZ", "languages": {
        "en-us": entry("en-US", "new english", ["en-01.png", "en-02.png"]),
        "fi-fi": entry("fi-FI", "uusi", ["en-01.png", "en-02.png"]),
    }}
    p["languages"]["en-us"]["baseListing"]["features"] = ["new feature"]
    return p


class MergeTest(unittest.TestCase):
    def test_only_listings_change(self):
        sub = published_submission()
        merged = msl.merge_listings(sub, small_payload())
        for key in sub:
            if key != "listings":
                self.assertEqual(sub[key], merged[key], key)
        self.assertEqual(published_submission(), sub, "the input is not modified")

    def test_existing_listing_under_another_code_of_the_language_is_reused(self):
        merged = msl.merge_listings(published_submission(), small_payload())
        self.assertNotIn("en-us", merged["listings"])
        en = merged["listings"]["en"]["baseListing"]
        self.assertEqual("new english", en["description"])
        self.assertEqual(["new feature"], en["features"])
        self.assertEqual("", en["privacyPolicy"], "fields we do not manage stay")
        self.assertEqual({"Windows81": {"description": "keep override"}}, merged["listings"]["en"]["platformOverrides"])

    def test_old_screenshots_are_deleted_other_images_kept_new_ones_uploaded(self):
        merged = msl.merge_listings(published_submission(), small_payload())
        images = merged["listings"]["en"]["baseListing"]["images"]
        self.assertEqual([
            {"fileName": "old1.png", "fileStatus": "PendingDelete", "id": "i1", "imageType": "Screenshot"},
            {"fileName": "logo.png", "fileStatus": "Uploaded", "id": "i2", "imageType": "StoreLogoSquare"},
            {"fileName": "en-01.png", "fileStatus": "PendingUpload", "imageType": "Screenshot", "description": ""},
            {"fileName": "en-02.png", "fileStatus": "PendingUpload", "imageType": "Screenshot", "description": ""},
        ], images)

    def test_new_language_gets_a_complete_listing(self):
        merged = msl.merge_listings(published_submission(), small_payload())
        fi = merged["listings"]["fi-fi"]
        self.assertEqual({}, fi["platformOverrides"])
        base = fi["baseListing"]
        self.assertEqual("uusi", base["description"])
        self.assertEqual([], base["features"])
        self.assertEqual(["PendingUpload", "PendingUpload"], [i["fileStatus"] for i in base["images"]])

    def test_new_language_is_seeded_with_the_unmanaged_fields_of_the_english_listing(self):
        sub = published_submission()
        sub["listings"]["en"]["baseListing"].update({
            "privacyPolicy": "https://example.org/privacy", "websiteUrl": "https://example.org",
            "supportContact": "support@example.org", "minimumHardware": ["Touch"], "title": "OLD TITLE"})
        merged = msl.merge_listings(sub, small_payload())
        base = merged["listings"]["fi-fi"]["baseListing"]
        self.assertEqual("https://example.org/privacy", base["privacyPolicy"])
        self.assertEqual("https://example.org", base["websiteUrl"])
        self.assertEqual("support@example.org", base["supportContact"])
        self.assertEqual(["Touch"], base["minimumHardware"])
        self.assertEqual("T", base["title"], "managed fields come from the payload, not from English")
        self.assertEqual([], base["features"])
        self.assertEqual(["Screenshot"] * 2, [i["imageType"] for i in base["images"]], "no English images or logos")
        base["minimumHardware"].append("x")
        self.assertEqual(["Touch"], sub["listings"]["en"]["baseListing"]["minimumHardware"])

    def test_unmanaged_languages_stay_untouched(self):
        merged = msl.merge_listings(published_submission(), small_payload())
        self.assertEqual(published_submission()["listings"]["ka-ge"], merged["listings"]["ka-ge"])

    def test_two_listings_of_one_language_each_get_the_texts_and_screenshots(self):
        sub = published_submission()
        sub["listings"]["en-us"] = copy.deepcopy(sub["listings"]["en"])
        merged = msl.merge_listings(sub, small_payload())
        for key in ("en", "en-us"):
            base = merged["listings"][key]["baseListing"]
            self.assertEqual("new english", base["description"], key)
            self.assertEqual(["en-01.png", "en-02.png"],
                             [i["fileName"] for i in base["images"] if i["fileStatus"] == "PendingUpload"], key)
            self.assertEqual(["old1.png"], [i["fileName"] for i in base["images"] if i["fileStatus"] == "PendingDelete"], key)
        log = []
        msl._verify(merged, small_payload(), log.append)  # the merge result passes the read-back check
        self.assertEqual(2, sum(1 for line in log if line.startswith("en-us ")), log)

    def test_verify_fails_when_one_of_two_listings_of_a_language_differs(self):
        sub = published_submission()
        sub["listings"]["en-us"] = copy.deepcopy(sub["listings"]["en"])
        merged = msl.merge_listings(sub, small_payload())
        merged["listings"]["en-us"]["baseListing"]["description"] = "stale"
        with self.assertRaises(msl.ApiError):
            msl._verify(merged, small_payload(), lambda line: None)

    def test_payload_not_mutated_by_merge(self):
        payload = small_payload()
        msl.merge_listings(published_submission(), payload)
        self.assertEqual(small_payload(), payload)


class FakeStore:
    """An in-memory submission API and blob store behind the `transport` seam."""

    def __init__(self, pending=None, published="99", fail_put=False, commit_status="PreProcessing",
                 commit_failure=None, create_failure=None, crlf=False, flaky_blocks=0, truncate=False,
                 drop_image=False, incomplete_reads=0):
        self.app = {"id": "9MZ52K1LQRBZ",
                    "lastPublishedApplicationSubmission": {"id": published} if published else None}
        if pending:
            self.app["pendingApplicationSubmission"] = {"id": pending}
        self.fail_put = fail_put
        self.commit_failure = commit_failure  # an HTTP status, or an exception to raise, after the commit took effect
        self.create_failure = create_failure  # an HTTP status after the submission was made
        self.crlf = crlf                      # the Store answers with CRLF line ends
        self.flaky_blocks = flaky_blocks      # this many block uploads fail with a connection reset first
        self.truncate = truncate              # the Store keeps only the first 5 characters of every description
        self.drop_image = drop_image          # the Store keeps one screenshot less per listing
        self.incomplete_reads = incomplete_reads  # this many block uploads raise IncompleteRead first
        self.commit_status = commit_status
        self.submissions = {}
        self.blocks = {}
        self.blob = None
        self.calls = []
        self.status_reads = 0

    def __call__(self, method, url, headers, body):
        parts = urlsplit(url)
        self.calls.append((method, parts.path, dict(parse_qs(parts.query))))
        if parts.netloc == "login.microsoftonline.com":
            form = parse_qs(body.decode())
            assert form["resource"] == ["https://manage.devcenter.microsoft.com"], form
            assert form["client_secret"] == ["SECRET"], form
            return 200, json.dumps({"access_token": "TOKEN", "expires_in": "3600"}).encode()
        if parts.netloc == "blob.example":
            query = parse_qs(parts.query)
            assert query["sig"] == ["SIG"], query
            if query.get("comp") == ["block"]:
                if self.incomplete_reads:
                    self.incomplete_reads -= 1
                    raise http.client.IncompleteRead(b"x")
                if self.flaky_blocks:
                    self.flaky_blocks -= 1
                    raise ConnectionResetError("reset")
                self.blocks[query["blockid"][0]] = body
                return 201, b""
            if query.get("comp") == ["blocklist"]:
                ids = [line.split("<Latest>")[1].split("</Latest>")[0]
                       for line in body.decode().split("\n") if "<Latest>" in line]
                self.blob = b"".join(self.blocks[i] for i in ids)
                return 201, b""
            return 400, b"unexpected blob call"
        assert headers.get("Authorization") == "Bearer TOKEN", headers
        path = parts.path.removeprefix("/v1.0/my/applications/9MZ52K1LQRBZ")
        if method == "GET" and path == "":
            return 200, json.dumps(self.app).encode()
        if method == "POST" and path == "/submissions":
            sub = published_submission()
            sub["id"] = "200"
            self.submissions["200"] = sub
            self.app["pendingApplicationSubmission"] = {"id": "200"}
            if self.create_failure:
                return self.create_failure, b"gateway"
            return 200, json.dumps(sub).encode()
        sid = path.split("/")[2] if path.startswith("/submissions/") else None
        if method == "PUT" and sid:
            if self.fail_put:
                return 400, b'{"code":"InvalidParameterValue","message":"bad listing"}'
            self.submissions[sid] = json.loads(body)
            if self.crlf:
                for listing in self.submissions[sid]["listings"].values():
                    base = listing["baseListing"]
                    base["description"] = base.get("description", "").replace("\n", "\r\n") + " "
            if self.truncate or self.drop_image:
                for listing in self.submissions[sid]["listings"].values():
                    base = listing["baseListing"]
                    if self.truncate and "description" in base:
                        base["description"] = base["description"][:5]
                    if self.drop_image:
                        shots = [i for i in base.get("images", []) if i["imageType"] == "Screenshot"
                                 and i["fileStatus"] != "PendingDelete"]
                        if shots:
                            base["images"].remove(shots[-1])
            return 200, body
        if method == "GET" and sid and path.endswith("/status"):
            self.status_reads += 1
            status = "CommitStarted" if self.status_reads == 1 else self.submissions[sid]["status"]
            return 200, json.dumps({"status": status, "statusDetails": {"errors": [
                {"code": "InvalidImage", "details": "en-01.png is broken"}] if status == "CommitFailed" else [],
                "warnings": [], "certificationReports": []}}).encode()
        if method == "GET" and sid:
            return 200, json.dumps(self.submissions[sid]).encode()
        if method == "POST" and sid and path.endswith("/commit"):
            self.submissions[sid]["status"] = self.commit_status
            if isinstance(self.commit_failure, BaseException):
                raise self.commit_failure
            if self.commit_failure:
                return self.commit_failure, b"busy"
            return 200, b'{"status":"CommitStarted"}'
        if method == "DELETE" and sid:
            del self.submissions[sid]
            self.app.pop("pendingApplicationSubmission", None)
            return 204, b""
        return 404, b"no route"


class ApplyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.out = Path(self.tmp.name)
        (self.out / "listing.json").write_text(json.dumps(small_payload()), encoding="utf-8")
        with zipfile.ZipFile(self.out / "images.zip", "w") as z:
            z.writestr("en-01.png", png())
            z.writestr("en-02.png", png())
        self.log = io.StringIO()

    def tearDown(self):
        self.tmp.cleanup()

    def apply(self, store, mode="draft", submission_id="", block_size=4 * 1024 * 1024):
        api = msl.StoreApi("tenant", "client", "SECRET", "9MZ52K1LQRBZ", transport=store, sleep=lambda s: None)
        return msl.apply_listing(api, self.out, mode, submission_id=submission_id, log=self.log,
                                 sleep=lambda s: None, block_size=block_size)

    def test_draft_updates_listings_uploads_zip_and_does_not_commit(self):
        store = FakeStore()
        result = self.apply(store)
        self.assertEqual("200", result["submissionId"])
        sub = store.submissions["200"]
        self.assertEqual("new english", sub["listings"]["en"]["baseListing"]["description"])
        self.assertEqual("uusi", sub["listings"]["fi-fi"]["baseListing"]["description"])
        self.assertEqual("keep me", sub["notesForCertification"])
        self.assertEqual((self.out / "images.zip").read_bytes(), store.blob)
        self.assertFalse(any(path.endswith("/commit") for _, path, _ in store.calls))
        self.assertEqual("PendingCommit", sub["status"])
        log = self.log.getvalue()
        self.assertIn("fi-fi", log)
        self.assertIn("mode=commit-draft", log)
        self.assertIn("submission_id=200", log)
        self.assertNotIn("SECRET", log)
        self.assertNotIn("TOKEN", log)
        self.assertNotIn("SIG", "\n".join(l for l in log.splitlines() if not l.startswith("::add-mask::")))

    def test_upload_is_split_into_blocks(self):
        store = FakeStore()
        self.apply(store, block_size=100)
        self.assertGreater(len(store.blocks), 2)
        ids = list(store.blocks)
        self.assertEqual(1, len({len(base64.b64decode(i)) for i in ids}), "block ids have equal length")
        self.assertEqual((self.out / "images.zip").read_bytes(), store.blob)

    def test_pending_submission_is_refused_and_nothing_is_created(self):
        store = FakeStore(pending="150")
        with self.assertRaises(msl.Refused) as ctx:
            self.apply(store)
        self.assertIn("150", str(ctx.exception))
        self.assertIn("pending", str(ctx.exception))
        self.assertFalse(any(m in ("POST", "PUT", "DELETE") for m, path, _ in store.calls if "/applications/" in path))

    def test_never_published_product_is_refused(self):
        store = FakeStore(published=None)
        with self.assertRaises(msl.Refused):
            self.apply(store)

    def test_failure_after_create_deletes_only_the_new_submission(self):
        store = FakeStore(fail_put=True)
        with self.assertRaises(msl.ApiError) as ctx:
            self.apply(store)
        self.assertIn("bad listing", str(ctx.exception))
        self.assertEqual([("DELETE", "/v1.0/my/applications/9MZ52K1LQRBZ/submissions/200")],
                         [(m, p) for m, p, _ in store.calls if m == "DELETE"])

    def test_submit_commits_and_waits_for_preprocessing(self):
        store = FakeStore()
        result = self.apply(store, mode="submit")
        self.assertEqual("PreProcessing", result["status"])
        self.assertEqual(1, sum(1 for m, p, _ in store.calls if p.endswith("/commit")))

    def test_commit_failure_reports_the_store_errors_and_keeps_the_submission(self):
        store = FakeStore(commit_status="CommitFailed")
        with self.assertRaises(msl.ApiError) as ctx:
            self.apply(store, mode="submit")
        self.assertIn("en-01.png is broken", str(ctx.exception))
        self.assertIn("200", store.submissions)
        self.assertFalse(any(m == "DELETE" for m, _, _ in store.calls))

    def test_a_failed_commit_call_never_deletes_and_is_not_retried(self):
        for failure in (500, TimeoutError("read timed out")):
            with self.subTest(failure=failure):
                store = FakeStore(commit_failure=failure)
                with self.assertRaises(msl.ApiError):
                    self.apply(store, mode="submit")
                self.assertFalse(any(m == "DELETE" for m, _, _ in store.calls), "may already be in certification")
                self.assertEqual(1, sum(1 for _, p, _ in store.calls if p.endswith("/commit")))
                self.assertIn("200", store.submissions)

    def test_a_lost_create_answer_is_not_retried_and_names_the_pending_submission(self):
        store = FakeStore(create_failure=502)
        with self.assertRaises(msl.ApiError) as ctx:
            self.apply(store)
        self.assertIn("pending submission 200", str(ctx.exception))
        self.assertEqual(1, sum(1 for m, p, _ in store.calls if m == "POST" and p.endswith("/submissions")))
        self.assertFalse(any(m == "DELETE" for m, _, _ in store.calls))

    def test_network_errors_on_idempotent_uploads_are_retried(self):
        store = FakeStore(flaky_blocks=2)
        self.apply(store)
        self.assertEqual((self.out / "images.zip").read_bytes(), store.blob)

    def test_network_error_message_never_carries_the_upload_url(self):
        store = FakeStore(flaky_blocks=99)
        with self.assertRaises(msl.ApiError) as ctx:
            self.apply(store)
        self.assertIn("network error (ConnectionResetError)", str(ctx.exception))
        self.assertNotIn("SIG", str(ctx.exception))
        self.assertNotIn("blob.example", str(ctx.exception))

    def test_store_line_ends_and_trailing_space_do_not_count_as_a_difference(self):
        payload = small_payload()
        payload["languages"]["fi-fi"]["baseListing"]["description"] = "rivi 1\n\nrivi 2"
        (self.out / "listing.json").write_text(json.dumps(payload), encoding="utf-8")
        self.apply(FakeStore(crlf=True))
        self.assertNotIn("DIFFERS", self.log.getvalue())

    def test_commit_draft_commits_only_the_named_pending_submission(self):
        store = FakeStore()
        self.apply(store)  # makes draft 200
        with self.assertRaises(msl.Refused):
            self.apply(store, mode="commit-draft", submission_id="201")
        with self.assertRaises(msl.Refused):
            self.apply(store, mode="commit-draft", submission_id="")
        result = self.apply(store, mode="commit-draft", submission_id="200")
        self.assertEqual("PreProcessing", result["status"])
        self.assertEqual(1, sum(1 for _, p, _ in store.calls if p.endswith("/commit")))

    def test_commit_draft_without_pending_submission_is_refused(self):
        with self.assertRaises(msl.Refused):
            self.apply(FakeStore(), mode="commit-draft", submission_id="200")

    def test_readback_with_a_truncated_description_differs_and_deletes_the_submission(self):
        store = FakeStore(truncate=True)
        with self.assertRaises(msl.ApiError):
            self.apply(store)
        self.assertIn("DIFFERS", self.log.getvalue())
        self.assertNotIn("200", store.submissions)

    def test_readback_with_a_missing_screenshot_differs_and_deletes_the_submission(self):
        store = FakeStore(drop_image=True)
        with self.assertRaises(msl.ApiError):
            self.apply(store)
        self.assertIn("DIFFERS", self.log.getvalue())
        self.assertNotIn("200", store.submissions)

    def test_created_submission_carries_the_tool_friendly_name(self):
        store = FakeStore()
        self.apply(store)
        self.assertTrue(store.submissions["200"]["friendlyName"].startswith(msl.FRIENDLY_PREFIX))

    def test_commit_draft_refuses_a_pending_submission_whose_listings_differ(self):
        store = FakeStore()
        self.apply(store)
        # Someone edited the draft in Partner Center, or it is not ours at all: same id, other texts.
        store.submissions["200"]["listings"]["fi-fi"]["baseListing"]["description"] = "someone's own text"
        with self.assertRaises(msl.Refused) as ctx:
            self.apply(store, mode="commit-draft", submission_id="200")
        self.assertIn("does not match", str(ctx.exception))
        self.assertFalse(any(p.endswith("/commit") for _, p, _ in store.calls))
        self.assertIn("200", store.submissions)

    def test_commit_draft_refuses_a_submission_with_a_language_missing(self):
        store = FakeStore()
        self.apply(store)
        store.submissions["200"]["listings"].pop("fi-fi")
        with self.assertRaises(msl.Refused):
            self.apply(store, mode="commit-draft", submission_id="200")
        self.assertFalse(any(p.endswith("/commit") for _, p, _ in store.calls))

    def test_commit_draft_does_not_depend_on_friendly_name(self):
        store = FakeStore()
        self.apply(store)
        store.submissions["200"]["friendlyName"] = "the Store generated this"
        self.apply(store, mode="commit-draft", submission_id="200")
        self.assertEqual(1, sum(1 for _, p, _ in store.calls if p.endswith("/commit")))

    def _pending_with_cased_keys(self):
        """A pending submission as Partner Center leaves it after 'Add language': other key casing, empty listings."""
        store = FakeStore(pending="300")
        sub = published_submission()
        sub["id"] = "300"
        sub["fileUploadUrl"] = "https://blob.example/up?sig=SIG"
        sub["listings"]["fi-FI"] = {"baseListing": {"description": "", "images": []}, "platformOverrides": {}}
        store.submissions["300"] = sub
        return store

    def test_fill_draft_refuses_an_id_that_is_not_the_pending_submission(self):
        store = self._pending_with_cased_keys()
        for sid in ("301", ""):
            with self.assertRaises(msl.Refused):
                self.apply(store, mode="fill-draft", submission_id=sid)
        with self.assertRaises(msl.Refused):
            self.apply(FakeStore(), mode="fill-draft", submission_id="300")
        self.assertFalse(any(m in ("PUT", "POST", "DELETE") and "/applications/" in p for m, p, _ in store.calls))

    def test_fill_draft_writes_into_existing_keys_uploads_and_never_commits_or_deletes(self):
        store = self._pending_with_cased_keys()
        result = self.apply(store, mode="fill-draft", submission_id="300")
        self.assertEqual("300", result["submissionId"])
        listings = store.submissions["300"]["listings"]
        self.assertEqual("uusi", listings["fi-FI"]["baseListing"]["description"])
        self.assertNotIn("fi-fi", listings)
        self.assertEqual("new english", listings["en"]["baseListing"]["description"])
        self.assertEqual((self.out / "images.zip").read_bytes(), store.blob)
        self.assertFalse(any(p.endswith("/commit") or m == "DELETE" or p.endswith("/submissions")
                             for m, p, _ in store.calls))
        self.assertIn("Reload Partner Center", self.log.getvalue())

    def test_fill_draft_without_upload_url_fails_clearly_and_leaves_the_submission(self):
        store = self._pending_with_cased_keys()
        del store.submissions["300"]["fileUploadUrl"]
        with self.assertRaises(msl.ApiError) as ctx:
            self.apply(store, mode="fill-draft", submission_id="300")
        self.assertIn("fileUploadUrl", str(ctx.exception))
        self.assertIn("300", store.submissions)
        self.assertFalse(any(m == "DELETE" for m, _, _ in store.calls))

    def test_fill_draft_failure_never_deletes(self):
        store = self._pending_with_cased_keys()
        store.fail_put = True
        with self.assertRaises(msl.ApiError):
            self.apply(store, mode="fill-draft", submission_id="300")
        self.assertIn("300", store.submissions)
        self.assertFalse(any(m == "DELETE" for m, _, _ in store.calls))
        self.assertIn("left as it is", self.log.getvalue())

    def test_upload_url_is_masked_before_any_other_output(self):
        self.apply(FakeStore())
        first = self.log.getvalue().splitlines()[0]
        self.assertTrue(first.startswith("::add-mask::https://blob.example/"), first)

    def test_incomplete_read_is_retried_on_idempotent_requests_only(self):
        self.apply(FakeStore(incomplete_reads=2))  # block uploads are PUTs: retried
        calls = []

        def transport(method, url, headers, body):
            if "login" in url:
                return 200, b'{"access_token":"T"}'
            calls.append(method)
            raise http.client.IncompleteRead(b"")
        api = msl.StoreApi("t", "c", "SECRET", transport=transport, sleep=lambda s: None)
        with self.assertRaises(msl.ApiError):
            api.create_submission()
        self.assertEqual(["POST"], calls, "the create reached the transport once and was not retried")
        calls.clear()
        with self.assertRaises(msl.ApiError):
            api.get_app()
        self.assertEqual(["GET"] * 3, calls)

    def test_incomplete_read_on_create_is_sent_once(self):
        calls = []

        def transport(method, url, headers, body):
            if "login" in url:
                return 200, b'{"access_token":"T"}'
            calls.append(method)
            raise http.client.IncompleteRead(b"")
        api = msl.StoreApi("t", "c", "SECRET", transport=transport, sleep=lambda s: None)
        with self.assertRaises(msl.ApiError):
            api.create_submission()
        self.assertEqual(["POST"], calls)

    def test_summary_flags_a_language_the_store_dropped(self):
        store = FakeStore()
        original_call = store.__call__

        def dropping(method, url, headers, body):
            status, data = original_call(method, url, headers, body)
            if method == "PUT" and "/submissions/" in url and "blob" not in url:
                sub = json.loads(data)
                sub["listings"].pop("fi-fi")
                store.submissions["200"] = sub
            return status, data
        api = msl.StoreApi("tenant", "client", "SECRET", "9MZ52K1LQRBZ", transport=dropping, sleep=lambda s: None)
        with self.assertRaises(msl.ApiError) as ctx:
            msl.apply_listing(api, self.out, "draft", log=self.log, sleep=lambda s: None)
        self.assertIn("fi-fi", str(ctx.exception))
        self.assertIn("MISSING", self.log.getvalue())


class CliTest(unittest.TestCase):
    def test_apply_installs_a_sigint_handler_too(self):
        env = {"WINDOWS_STORE_TENANT_ID": "t", "WINDOWS_STORE_CLIENT_ID": "c", "WINDOWS_STORE_CLIENT_SECRET": "s"}
        seen = []
        previous = {sig: signal.getsignal(sig) for sig in (signal.SIGINT, signal.SIGTERM)}
        try:
            with mock.patch.dict(os.environ, env), \
                    mock.patch.object(msl, "apply_listing", lambda *a, **k: seen.append(signal.getsignal(signal.SIGINT))):
                msl.main(["apply", "--mode", "draft", "--out", "/nonexistent"])
        finally:
            for sig, handler in previous.items():
                signal.signal(sig, handler)
        self.assertEqual([msl._terminate], seen)

    def test_apply_installs_a_sigterm_handler_that_unwinds_through_the_cleanup(self):
        env = {"WINDOWS_STORE_TENANT_ID": "t", "WINDOWS_STORE_CLIENT_ID": "c", "WINDOWS_STORE_CLIENT_SECRET": "s"}

        def killed(*args, **kwargs):
            # Check the handler first: with the default one the signal would kill the test process itself.
            self.assertIs(msl._terminate, signal.getsignal(signal.SIGTERM))
            os.kill(os.getpid(), signal.SIGTERM)
            self.fail("SIGTERM did not interrupt the run")
        previous = signal.getsignal(signal.SIGTERM)
        try:
            with mock.patch.dict(os.environ, env), mock.patch.object(msl, "apply_listing", killed):
                with self.assertRaises(KeyboardInterrupt):
                    msl.main(["apply", "--mode", "draft", "--out", "/nonexistent"])
        finally:
            signal.signal(signal.SIGTERM, previous)

    def test_sigterm_during_a_run_deletes_the_submission_it_created(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            (out / "listing.json").write_text(json.dumps(small_payload()), encoding="utf-8")
            with zipfile.ZipFile(out / "images.zip", "w") as z:
                z.writestr("en-01.png", png())
            store = FakeStore()
            original = store.__call__

            def interrupted(method, url, headers, body):
                if method == "PUT" and "blob.example" in url:
                    raise KeyboardInterrupt("signal 15")
                return original(method, url, headers, body)
            api = msl.StoreApi("t", "c", "SECRET", "9MZ52K1LQRBZ", transport=interrupted, sleep=lambda s: None)
            with self.assertRaises(KeyboardInterrupt):
                msl.apply_listing(api, out, "draft", log=io.StringIO(), sleep=lambda s: None)
            self.assertNotIn("200", store.submissions)

    def test_a_second_signal_during_the_cleanup_does_not_abort_the_delete(self):
        store = FakeStore(fail_put=True)
        original = store.__call__
        handlers = {sig: signal.getsignal(sig) for sig in (signal.SIGINT, signal.SIGTERM)}

        def noisy(method, url, headers, body):
            if method == "DELETE":  # the runner's next signal arrives while the cleanup runs
                os.kill(os.getpid(), signal.SIGTERM)
                os.kill(os.getpid(), signal.SIGINT)
            return original(method, url, headers, body)
        try:
            signal.signal(signal.SIGTERM, msl._terminate)
            signal.signal(signal.SIGINT, msl._terminate)
            api = msl.StoreApi("t", "c", "SECRET", "9MZ52K1LQRBZ", transport=noisy, sleep=lambda s: None)
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp)
                (out / "listing.json").write_text(json.dumps(small_payload()), encoding="utf-8")
                with zipfile.ZipFile(out / "images.zip", "w") as z:
                    z.writestr("en-01.png", png())
                with self.assertRaises(msl.ApiError):
                    msl.apply_listing(api, out, "draft", log=io.StringIO(), sleep=lambda s: None)
            self.assertNotIn("200", store.submissions)
            self.assertIs(msl._terminate, signal.getsignal(signal.SIGTERM), "handlers restored after the cleanup")
        finally:
            for sig, handler in handlers.items():
                signal.signal(sig, handler)

    def test_a_signal_right_after_the_create_still_deletes_the_submission(self):
        store = FakeStore()
        lines = []

        def log(line):
            lines.append(line)
            if line.startswith("Created submission"):
                raise KeyboardInterrupt("signal 15")
        api = msl.StoreApi("t", "c", "SECRET", "9MZ52K1LQRBZ", transport=store, sleep=lambda s: None)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            (out / "listing.json").write_text(json.dumps(small_payload()), encoding="utf-8")
            (out / "images.zip").write_bytes(b"")
            with self.assertRaises(KeyboardInterrupt):
                msl.apply_listing(api, out, "draft", log=log, sleep=lambda s: None)
        self.assertNotIn("200", store.submissions)

    def test_cleanup_delete_is_quick_with_one_retry(self):
        calls = []
        timeouts = []

        def transport(method, url, headers, body):
            if "login" in url:
                return 200, b'{"access_token":"T"}'
            calls.append(method)
            timeouts.append(msl.REQUEST_TIMEOUT)
            raise OSError("down")
        api = msl.StoreApi("t", "c", "SECRET", transport=transport, sleep=lambda s: None)
        with self.assertRaises(msl.ApiError):
            api.delete_submission("200", quick=True)
        self.assertEqual(["DELETE", "DELETE"], calls)
        self.assertEqual([msl.CLEANUP_TIMEOUT] * 2, timeouts)
        self.assertEqual(300, msl.REQUEST_TIMEOUT)

    def test_normal_cleanup_delete_is_retried_after_a_500(self):
        answers = [500, 502, 200]
        calls = []

        def transport(method, url, headers, body):
            if "login" in url:
                return 200, b'{"access_token":"T"}'
            calls.append(method)
            return answers.pop(0), b""
        api = msl.StoreApi("t", "c", "SECRET", transport=transport, sleep=lambda s: None)
        api.delete_submission("200")
        self.assertEqual(["DELETE"] * 3, calls)

    def test_log_file_never_holds_the_mask_line(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "apply.log"
            log = msl._make_logger(str(path))
            with contextlib.redirect_stdout(io.StringIO()) as stdout:
                log("::add-mask::https://blob.example/x?sig=SIG")
                log("Created submission 200")
            self.assertIn("::add-mask::", stdout.getvalue())
            self.assertEqual("Created submission 200\n", path.read_text())

    def test_dry_run_on_the_real_repository(self):
        if not (REPO / "store-screenshots/windows/en").is_dir():
            self.skipTest("store-screenshots submodule not checked out")
        with tempfile.TemporaryDirectory() as tmp:
            code = msl.main(["build", "--root", str(REPO), "--out", tmp])
            self.assertEqual(0, code)
            self.assertTrue((Path(tmp) / "images.zip").is_file())


class StandaloneTest(unittest.TestCase):
    """The workflow's update-listing job checks out only scripts/release and runs with the standard library."""

    def test_android_folder_matches_capture_locales(self):
        sys.path.insert(0, str(REPO / "scripts" / "store-shots"))
        try:
            from storeshots.locales import ANDROID_LOCALES
        finally:
            sys.path.pop(0)
        self.assertEqual({l.play: l.app for l in ANDROID_LOCALES if l.play}, store_locales.ANDROID_FOLDER)

    def test_runs_with_only_scripts_release(self):
        import subprocess
        with tempfile.TemporaryDirectory() as tmp:
            dst = Path(tmp) / "release"
            import shutil
            shutil.copytree(REPO / "scripts" / "release", dst, ignore=shutil.ignore_patterns("tests", "__pycache__"))
            r = subprocess.run([sys.executable, "-I", str(dst / "ms_store_listing.py"), "--help"],
                               capture_output=True, text=True, cwd=tmp)
        self.assertEqual(0, r.returncode, r.stderr)


if __name__ == "__main__":
    unittest.main()
