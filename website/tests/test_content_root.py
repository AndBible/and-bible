"""website/content-root/ is copied verbatim to the site root (first user: /.well-known/)."""

from sitegen import paths
from sitegen.build import build


def built(tmp_path, root):
    out = tmp_path / "out"
    build(paths.CONTENT, out, root=root)
    return out


def test_content_root_files_keep_their_relative_path_including_dot_directories(tmp_path):
    root = tmp_path / "root"
    (root / ".well-known").mkdir(parents=True)
    (root / ".well-known" / "token.txt").write_text("abc\n")
    (root / "robots-extra.txt").write_text("x\n")
    out = built(tmp_path, root)
    assert (out / ".well-known" / "token.txt").read_text() == "abc\n"
    assert (out / "robots-extra.txt").read_text() == "x\n"


def test_nojekyll_is_always_written_and_empty(tmp_path):
    out = built(tmp_path, tmp_path / "missing")
    assert (out / ".nojekyll").is_file() and (out / ".nojekyll").read_bytes() == b""


def test_build_without_content_root_still_works(tmp_path):
    out = built(tmp_path, tmp_path / "does-not-exist")
    assert (out / "index.html").is_file() and (out / "CNAME").is_file()


def test_content_root_cannot_overwrite_generated_files(tmp_path):
    root = tmp_path / "root"
    root.mkdir()
    (root / "CNAME").write_text("evil.example\n")
    out = tmp_path / "out"
    try:
        build(paths.CONTENT, out, root=root)
    except FileExistsError:
        return
    raise AssertionError("content-root silently replaced a generated file")
