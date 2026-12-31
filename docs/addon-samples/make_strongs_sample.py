#!/usr/bin/env python3
"""Rebuilds the data of strongs-bible-sample/ (an invented mini Bible) and strongs-sample/ (its Strong's add-on).

Both come from the shared fixtures of the format (kotlin-sword/src/commonTest/resources/strongs-addon/fixtures.json):
a verse with a Greek number goes to John 1, the others to Genesis 1, in the order of the file. The check values are
computed here from the tokens, as an author's own tool has to do, and compared with the fixtures.

Usage: python3 docs/addon-samples/make_strongs_sample.py
"""
import hashlib, json, os, sqlite3, struct

here = os.path.dirname(os.path.abspath(__file__))
root = os.path.dirname(os.path.dirname(here))
FIXTURES = os.path.join(root, "kotlin-sword/src/commonTest/resources/strongs-addon/fixtures.json")
TEXT_DIR = os.path.join(here, "strongs-bible-sample/modules/texts/rawtext/minibiblesample")
STRONGS = os.path.join(here, "strongs-sample/modules/genbook/rawgenbook/minibiblesamplestrongs/and-bible/strongs.sqlite3")

# Verses per chapter (KJV versification) of the books before John, for the verse index of the New Testament.
MATTHEW = [25, 23, 17, 25, 48, 34, 29, 34, 38, 42, 30, 50, 58, 36, 39, 28, 27, 35, 30, 34, 46, 46, 39, 51, 46, 75, 66, 20]
MARK = [45, 28, 35, 41, 43, 56, 37, 38, 50, 52, 33, 44, 37, 72, 47, 20]
LUKE = [80, 52, 38, 44, 39, 49, 50, 56, 62, 42, 54, 59, 35, 35, 32, 31, 37, 43, 48, 47, 38, 71, 56, 53]


def check(tokens):
    """First 4 bytes of SHA-256 over the tokens joined with U+001F, unsigned big-endian."""
    return int.from_bytes(hashlib.sha256("\x1f".join(tokens).encode("utf-8")).digest()[:4], "big")


def write_testament(name, books_before, verses):
    """RawText: <name> holds the verse texts, <name>.vss an (offset, size) entry for every heading and verse."""
    # Module heading and testament heading, whole books (heading + chapters), then this book's and chapter 1's heading.
    first = 2 + sum(1 + sum(1 + n for n in book) for book in books_before) + 2
    data, index = b"", struct.pack("<IH", 0, 0) * first
    for verse in verses:
        text = verse["osis"].encode("utf-8")
        index += struct.pack("<IH", len(data), len(text))
        data += text + b"\n"
    os.makedirs(TEXT_DIR, exist_ok=True)
    with open(os.path.join(TEXT_DIR, name), "wb") as f:
        f.write(data)
    with open(os.path.join(TEXT_DIR, name + ".vss"), "wb") as f:
        f.write(index)


def main():
    with open(FIXTURES, encoding="utf-8") as f:
        verses = json.load(f)
    for verse in verses:
        assert check(verse["tokens"]) == verse["chk"], verse["name"]
    greek = [v for v in verses if "G" in v["tags"]]
    hebrew = [v for v in verses if "G" not in v["tags"]]
    assert len(hebrew) <= 31 and len(greek) <= 51, "one chapter each"
    write_testament("ot", [], hebrew)
    write_testament("nt", [MATTHEW, MARK, LUKE], greek)

    os.makedirs(os.path.dirname(STRONGS), exist_ok=True)
    if os.path.exists(STRONGS):
        os.remove(STRONGS)
    db = sqlite3.connect(STRONGS)
    db.execute("CREATE TABLE meta  (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    db.execute("CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID")
    db.executemany("INSERT INTO meta VALUES (?, ?)", [
        ("format", "1"), ("target", "MiniBibleSample"), ("targetVersion", "1.0"), ("tokenizer", "1"),
        ("createdBy", "make_strongs_sample.py")])
    for book, chapter in (("Gen", hebrew), ("John", greek)):
        db.executemany("INSERT INTO verse VALUES (?, ?, ?)",
                       [(f"{book}.1.{n}", v["chk"], v["tags"]) for n, v in enumerate(chapter, 1)])
    db.commit()
    db.close()
    print(f"Genesis 1: {len(hebrew)} verses, John 1: {len(greek)} verses")


if __name__ == "__main__":
    main()
