import io
import urllib.error

import pytest
from PIL import Image

from sitegen import thumbnails


def _jpeg_bytes(size=(640, 480)):
    buf = io.BytesIO()
    Image.new("RGB", size, (1, 2, 3)).save(buf, "JPEG")
    return buf.getvalue()


def test_referenced_ids_deduplicates_across_posts(tmp_path):
    content = tmp_path / "content"
    (content / "blog").mkdir(parents=True)
    (content / "blog" / "a.md").write_text("x\n\nhttps://youtu.be/dQw4w9WgXcQ\n")
    (content / "blog" / "b.md").write_text("https://www.youtube.com/watch?v=dQw4w9WgXcQ\n\nhttps://youtu.be/abcdefghijk\n")
    assert thumbnails.referenced_ids(content, tmp_path / "none.yaml") == {"dQw4w9WgXcQ", "abcdefghijk"}
    one = {"dQw4w9WgXcQ"}
    only = tmp_path / "c2"
    only.mkdir()
    (only / "a.md").write_text("https://youtu.be/dQw4w9WgXcQ\n")
    (only / "b.md").write_text("https://youtu.be/dQw4w9WgXcQ\n")
    assert thumbnails.referenced_ids(only, tmp_path / "none.yaml") == one


def test_referenced_ids_includes_videos_yaml(tmp_path):
    content = tmp_path / "content"
    content.mkdir()
    (content / "a.md").write_text("https://youtu.be/dQw4w9WgXcQ\n")
    yml = tmp_path / "videos.yaml"
    yml.write_text("- id: abcdefghijk\n  title: T\n- id: dQw4w9WgXcQ\n  title: U\n")
    assert thumbnails.referenced_ids(content, yml) == {"dQw4w9WgXcQ", "abcdefghijk"}


def test_fetch_downloads_and_skips_existing(tmp_path):
    calls = []

    def opener(url):
        calls.append(url)
        return _jpeg_bytes()

    (tmp_path / "videos").mkdir()
    (tmp_path / "videos" / "have_it_000.webp").write_bytes(b"x")
    got = thumbnails.fetch(["dQw4w9WgXcQ", "have_it_000"], tmp_path, opener=opener)
    assert got == ["dQw4w9WgXcQ"]
    assert calls == ["https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"]
    with Image.open(tmp_path / "videos" / "dQw4w9WgXcQ.webp") as img:
        assert img.size[0] == 480


def test_fetch_falls_back_to_mqdefault_on_404(tmp_path):
    calls = []

    def opener(url):
        calls.append(url)
        if "maxresdefault" in url or "hqdefault" in url:
            raise urllib.error.HTTPError(url, 404, "nf", {}, None)
        return _jpeg_bytes()

    assert thumbnails.fetch(["dQw4w9WgXcQ"], tmp_path, opener=opener) == ["dQw4w9WgXcQ"]
    assert calls[-1].endswith("/mqdefault.jpg")


def test_fetch_error_names_the_id(tmp_path):
    def opener(url):
        raise urllib.error.URLError("down")

    with pytest.raises(RuntimeError, match="dQw4w9WgXcQ"):
        thumbnails.fetch(["dQw4w9WgXcQ"], tmp_path, opener=opener)
    assert not (tmp_path / "videos" / "dQw4w9WgXcQ.webp").exists()
