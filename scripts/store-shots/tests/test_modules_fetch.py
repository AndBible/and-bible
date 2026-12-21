from pathlib import Path

import pytest

from storeshots.modules_fetch import module_url, parse_repositories, modules_for

REPOS = """Installer.1=sword-https,CrossWire,crosswire.org,/ftpmirror/pub/sword/packages/rawzip,/ftpmirror/pub/sword/raw,,,
Installer.3=sword-https,AndBible Extra,andbible.github.io,/andbible-extra/zip,/andbible-extra,,,
Installer.9=sword-https,Lockman (CrossWire),crosswire.org,/ftpmirror/pub/sword/lockmanpackages,/ftpmirror/pub/sword/lockmanraw,,,
"""


def test_parse_and_url():
    repos = parse_repositories(REPOS)
    assert module_url(repos, "CrossWire", "KJV") == "https://crosswire.org/ftpmirror/pub/sword/packages/rawzip/KJV.zip"
    assert module_url(repos, "Lockman (CrossWire)", "NASB") == \
        "https://crosswire.org/ftpmirror/pub/sword/lockmanpackages/NASB.zip"
    with pytest.raises(KeyError, match="Nowhere"):
        module_url(repos, "Nowhere", "X")


def test_modules_for_language(tmp_path):
    y = tmp_path / "modules.yaml"
    y.write_text("en:\n  - {initials: KJV, repo: CrossWire}\nfi:\n  - {initials: FinPR, repo: CrossWire}\n")
    assert modules_for(y, "en") == [("KJV", "CrossWire")]
    assert modules_for(y, "de") == [("KJV", "CrossWire")]   # a known language without an entry: English modules
    with pytest.raises(Exception, match="xx"):
        modules_for(y, "xx")


def test_real_repository_list_has_every_repo_of_modules_yaml():
    root = Path(__file__).resolve().parents[3]
    repos = parse_repositories((root / "app/src/main/res/raw/repositories.txt").read_text())
    my = root / "store-screenshots/demo-content/modules.yaml"
    if not my.exists():
        pytest.skip("store-screenshots submodule not checked out")
    for initials, repo in modules_for(my, "en"):
        module_url(repos, repo, initials)


def _zip_bytes():
    import io, zipfile
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        z.writestr("mods.d/x.conf", "[X]")
    return b.getvalue()


def _setup_root(tmp_path):
    root = tmp_path / "repo"
    (root / "app/src/main/res/raw").mkdir(parents=True)
    (root / "app/src/main/res/raw/repositories.txt").write_text(REPOS)
    (root / "store-screenshots/demo-content").mkdir(parents=True)
    (root / "store-screenshots/demo-content/modules.yaml").write_text("en:\n  - {initials: KJV, repo: CrossWire}\n")
    return root


class _Resp:
    def __init__(self, data): self.data = data
    def read(self): return self.data
    def __enter__(self): return self
    def __exit__(self, *a): return False


def test_fetch_refetches_corrupt_cached_zip(tmp_path, monkeypatch):
    from storeshots import modules_fetch
    root = _setup_root(tmp_path)
    out = tmp_path / "cache"
    out.mkdir()
    (out / "KJV.zip").write_bytes(b"not a zip")
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", lambda url, timeout: _Resp(_zip_bytes()))
    assert modules_fetch.fetch("en", out, root) == [out / "KJV.zip"]
    import zipfile
    assert zipfile.is_zipfile(out / "KJV.zip")
    assert not list(out.glob("*.part"))


def test_fetch_rejects_corrupt_download_and_http_errors(tmp_path, monkeypatch):
    import http.client
    from storeshots import modules_fetch
    from storeshots.errors import ShotError
    root = _setup_root(tmp_path)
    out = tmp_path / "cache"
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", lambda url, timeout: _Resp(b"<html>"))
    with pytest.raises(ShotError, match="KJV"):
        modules_fetch.fetch("en", out, root)
    assert not (out / "KJV.zip").exists() and not list(out.glob("*.part"))

    def boom(url, timeout):
        raise http.client.IncompleteRead(b"")
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", boom)
    with pytest.raises(ShotError, match="KJV"):
        modules_fetch.fetch("en", out, root)


def test_fetch_temp_name_is_unique_even_with_the_same_pid(tmp_path, monkeypatch):
    # containers have their own pid namespaces: two fetches with one pid must still not share a temp file
    from storeshots import modules_fetch
    root = _setup_root(tmp_path)
    out = tmp_path / "cache"
    def fake(url, timeout):
        return _Resp(_zip_bytes())
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", fake)
    monkeypatch.setattr(modules_fetch.os, "getpid", lambda: 42)

    orig = modules_fetch.Path.write_bytes
    names = []

    def spy(self, data):
        names.append(self.name)
        return orig(self, data)
    monkeypatch.setattr(modules_fetch.Path, "write_bytes", spy)
    modules_fetch.fetch("en", out, root)
    (out / "KJV.zip").unlink()
    modules_fetch.fetch("en", out, root)
    assert len(names) == 2 and names[0] != names[1]
    assert all(n.startswith("KJV.zip.part.") for n in names)
    assert [p.name for p in out.glob("*")] == ["KJV.zip"]


def test_fetch_tolerates_concurrent_completion(tmp_path, monkeypatch):
    from storeshots import modules_fetch
    root = _setup_root(tmp_path)
    out = tmp_path / "cache"
    other = _zip_bytes() + b""  # same content from "another process"

    def fake(url, timeout):
        (out / "KJV.zip").write_bytes(other)   # the other process finishes during our download
        return _Resp(_zip_bytes())
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", fake)
    import zipfile
    assert modules_fetch.fetch("en", out, root) == [out / "KJV.zip"]
    assert zipfile.is_zipfile(out / "KJV.zip")
    assert [p.name for p in out.glob("*")] == ["KJV.zip"]   # own temp dropped


def test_fetch_raises_when_final_file_is_not_a_zip_after_replace(tmp_path, monkeypatch):
    from storeshots import modules_fetch
    from storeshots.errors import ShotError
    root = _setup_root(tmp_path)
    out = tmp_path / "cache"
    monkeypatch.setattr(modules_fetch.urllib.request, "urlopen", lambda url, timeout: _Resp(_zip_bytes()))
    real = modules_fetch.os.replace

    def bad_replace(src, dst):
        real(src, dst)
        open(dst, "wb").write(b"truncated by someone else")
    monkeypatch.setattr(modules_fetch.os, "replace", bad_replace)
    with pytest.raises(ShotError, match="KJV"):
        modules_fetch.fetch("en", out, root)
    assert list(out.glob("*")) == []


def test_modules_for_adds_the_english_bible_of_english_books_windows(tmp_path):
    """A partial Bible's english_books windows keep NASB, so NASB is installed too (et/in/ms/sk: empty Jeremiah and
    Psalms panes on Windows without it)."""
    y = tmp_path / "modules.yaml"
    y.write_text("en:\n  - {initials: NASB, repo: Lockman}\n  - {initials: BSB, repo: CrossWire}\n"
                 "  - {initials: KJV, repo: CrossWire}\n"
                 "et:\n  english_books: [Jer]\n  slots: {NASB: Est, BSB: Est}\n"
                 "  modules:\n  - {initials: Est, repo: CrossWire}\n  - {initials: KJV, repo: CrossWire}\n"
                 "fi:\n  slots: {NASB: FinPR, BSB: FinPR}\n  modules:\n  - {initials: FinPR, repo: CrossWire}\n")
    window = "workspaces:\n- name: W\n  windows:\n  - {document: %s, key: %s}\n"
    (tmp_path / "et").mkdir()
    (tmp_path / "et/content.yaml").write_text(window % ("NASB", "Jer.9.23"))
    (tmp_path / "fi").mkdir()
    (tmp_path / "fi/content.yaml").write_text(window % ("NASB", "Jer.9.23"))
    assert modules_for(y, "et") == [("Est", "CrossWire"), ("KJV", "CrossWire"), ("NASB", "Lockman")]
    assert modules_for(y, "fi") == [("FinPR", "CrossWire")]


def test_real_partial_bible_languages_install_nasb():
    root = Path(__file__).resolve().parents[3]
    my = root / "store-screenshots/demo-content/modules.yaml"
    if not my.exists():
        pytest.skip("store-screenshots submodule not checked out")
    for lang in ("et", "in", "ms", "sk"):
        assert ("NASB", "Lockman (CrossWire)") in modules_for(my, lang), lang


def test_modules_for_english_books_errors(tmp_path):
    y = tmp_path / "modules.yaml"
    y.write_text("en:\n  - {initials: KJV, repo: CrossWire}\n"
                 "et:\n  english_books: [Jer]\n  slots: {NASB: Est}\n  modules:\n  - {initials: Est, repo: CrossWire}\n")
    with pytest.raises(Exception, match="content.yaml"):
        modules_for(y, "et")
    (tmp_path / "et").mkdir()
    (tmp_path / "et/content.yaml").write_text("workspaces:\n- name: W\n  windows:\n  - {document: NASB, key: Jer.9.23}\n")
    with pytest.raises(Exception, match="NASB"):
        modules_for(y, "et")
