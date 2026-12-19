import dataclasses

import pytest
import yaml
from fontTools.ttLib import TTFont, TTCollection
from PIL import Image, ImageDraw, ImageFont, JpegImagePlugin, features

from storeshots import frame
from storeshots.layout import extension
from storeshots.targets import TARGETS
from storeshots.validate import MAX_BYTES, ShotError, validate_final


def synthetic_raw(path, size):
    img = Image.new("RGB", size, (235, 235, 235))
    d = ImageDraw.Draw(img)
    for i in range(0, size[1], 80):
        d.line([(0, i), (size[0], i)], fill=(180, 180, 200), width=3)
    d.rectangle([0, 0, size[0] - 1, size[1] - 1], outline=(255, 0, 0), width=6)
    img.save(path)
    return path


@pytest.mark.parametrize("target_id", list(TARGETS))
def test_frame_output_size(tmp_path, target_id):
    target = TARGETS[target_id]
    raw = synthetic_raw(tmp_path / "raw.png", target.raw_size)
    out = frame.frame_shot(raw, target, "Highlight with your own labels", "en",
                           tmp_path / f"out.{extension(target)}")
    img = Image.open(out)
    assert img.size == target.size
    assert img.mode == "RGB"
    validate_final(out, target)


def test_store_targets_are_jpeg_website_targets_webp():
    assert {extension(t) for t in TARGETS.values() if t.store in ("play", "appstore")} == {"jpg"}
    assert {extension(t) for t in TARGETS.values() if t.store == "website"} == {"webp"}


@pytest.mark.parametrize("target_id", ["play-phone", "ios-ipad-13"])
def test_store_jpeg_is_high_quality(tmp_path, target_id):
    """Text in the screenshots stays crisp: no chroma subsampling, quality >= 90 quantisation."""
    target = TARGETS[target_id]
    raw = synthetic_raw(tmp_path / "raw.png", target.raw_size)
    out = frame.frame_shot(raw, target, "Notes", "en", tmp_path / "out.jpg")
    with Image.open(out) as img:
        assert img.format == "JPEG" and img.mode == "RGB"
        assert JpegImagePlugin.get_sampling(img) == 0  # 4:4:4
        luma = img.quantization[0]
        assert max(luma) <= 24, f"luma quantisation {max(luma)} means quality < 90"
    assert out.stat().st_size < MAX_BYTES


def test_validate_final_rejects_wrong_format(tmp_path):
    target = TARGETS["play-phone"]
    p = tmp_path / "x.jpg"
    Image.new("RGB", target.size).save(p, format="PNG")  # PNG bytes behind a .jpg name
    with pytest.raises(ShotError, match="JPEG"):
        validate_final(p, target)


def test_validate_final_rejects_too_large_file(tmp_path, monkeypatch):
    from storeshots import validate
    target = TARGETS["play-phone"]
    p = tmp_path / "x.jpg"
    Image.effect_noise(target.size, 80).convert("RGB").save(p, quality=95)
    monkeypatch.setattr(validate, "MAX_BYTES", p.stat().st_size - 1)
    with pytest.raises(ShotError, match="MiB"):
        validate_final(p, target)


@pytest.mark.parametrize("size", [(1000, 2100), (300, 500), (3900, 2000)])
def test_validate_final_enforces_play_dimension_rules(tmp_path, size):
    """Play: every side 320-3840 px, long side at most twice the short one."""
    target = dataclasses.replace(TARGETS["play-phone"], size=size)
    p = tmp_path / "x.jpg"
    Image.new("RGB", size).save(p, quality=90)
    with pytest.raises(ShotError, match="Play"):
        validate_final(p, target)


def _near(a, b, tol):
    return all(abs(x - y) <= tol for x, y in zip(a, b))


@pytest.mark.parametrize("target_id", ["play-phone", "play-ten"])
def test_background_and_caption_follow_the_video_style(tmp_path, target_id):
    """Ground, glow and caption ink come from style.yaml (the tutorial videos' base.css tokens)."""
    style = yaml.safe_load((frame.style_dir() / "style.yaml").read_text())
    ground = (247, 241, 227)
    ink = tuple(int(style["caption_ink"][i:i + 2], 16) for i in (1, 3, 5))
    target = TARGETS[target_id]
    raw = synthetic_raw(tmp_path / "raw.png", target.raw_size)
    out = frame.frame_shot(raw, target, "Follow cross references", "en", tmp_path / "out.jpg")
    with Image.open(out) as img:
        w, h = img.size
        assert _near(img.getpixel((3, 3)), ground, 8)          # the calm paper ground at the edge
        glow = img.getpixel((round(w * 0.97), round(h * 0.06)))
        assert glow[2] < ground[2] - 4                          # amber glow warms the upper right
        band = img.crop((0, 0, w, round(min(w, h) * 0.14))).getcolors(w * h)  # above the device
        darkest = min(band, key=lambda c: sum(c[1]))[1]
        assert _near(darkest, ink, 24)                          # caption ink, not black or orange


def test_appstore_no_alpha(tmp_path):
    from storeshots.validate import validate_final
    target = TARGETS["ios-iphone-69"]
    raw = synthetic_raw(tmp_path / "raw.png", target.raw_size)
    out = frame.frame_shot(raw, target, "Notes", "en", tmp_path / "out.jpg")
    assert Image.open(out).mode == "RGB"
    validate_final(out, target)
    rgba = tmp_path / "rgba.png"
    Image.new("RGBA", target.size, (1, 2, 3, 255)).save(rgba)
    with pytest.raises(ShotError):
        validate_final(rgba, target)


def test_validate_final_rejects_wrong_size(tmp_path):
    from storeshots.validate import validate_final
    p = tmp_path / "x.png"
    Image.new("RGB", (100, 100)).save(p)
    with pytest.raises(ShotError, match="1320x2868"):
        validate_final(p, TARGETS["ios-iphone-69"])


def test_raw_wrong_size_rejected(tmp_path):
    from storeshots.validate import validate_raw
    target = TARGETS["play-phone"]
    raw = synthetic_raw(tmp_path / "strongs-parallel.png", (1080, 2300))
    with pytest.raises(ShotError) as e:
        validate_raw(raw, target)
    msg = str(e.value)
    assert "strongs-parallel" in msg and "1080x2300" in msg and "1440x3120" in msg
    with pytest.raises(ShotError):
        frame.frame_shot(raw, target, "x", "en", tmp_path / "o.jpg")
    assert not (tmp_path / "o.jpg").exists()


def test_long_caption_wraps_two_lines():
    text = "Hervorheben mit Ihren eigenen Etiketten und Notizen mit echter Formatierung für jeden Vers"
    assert len(text) >= 90
    box = 1080 - 2 * 48
    size, lines = frame.layout_caption(text, "de", box, 70, 40)
    assert 1 <= len(lines) <= 2
    assert size >= 40
    font = frame.load_font("de", size)
    for line in lines:
        assert font.getlength(line) <= box
    assert " ".join(lines) == text


def test_short_caption_single_line_at_max_size():
    size, lines = frame.layout_caption("Dark mode", "en", 1000, 70, 40)
    assert (size, lines) == (70, ["Dark mode"])


def test_caption_that_cannot_fit_raises():
    text = "Supercalifragilisticexpialidocious " * 12
    with pytest.raises(ShotError, match="caption"):
        frame.layout_caption(text.strip(), "en", 600, 70, 40)
    # one unbreakable word wider than the box also fails rather than clipping
    with pytest.raises(ShotError):
        frame.layout_caption("Donaudampfschifffahrtsgesellschaftskapitän", "de", 300, 70, 60)


CAPTIONS = {
    "ar": "ادرس الكتاب المقدس بلغتك",
    "iw": "לימוד מקרא בשפה שלך",
    "zh-rCN": "用你自己的标签高亮经文",
    "zh-rTW": "用你自己的標籤標示經文",
    "ja": "自分のラベルでハイライト",
    "ko": "나만의 라벨로 강조하기",
    "th": "ศึกษาพระคัมภีร์ในภาษาของคุณ",
    "hi": "अपने लेबल से चिह्नित करें",
    "bn": "নিজের লেবেল দিয়ে চিহ্নিত করুন",
    "ta": "உங்கள் லேபிள்களுடன் குறிக்கவும்",
    "te": "మీ స్వంత లేబుల్స్‌తో గుర్తించండి",
    "ur": "اپنے لیبلز کے ساتھ نمایاں کریں",
    "ru": "Выделяйте своими метками",
    "el": "Επισημάνετε με δικές σας ετικέτες",
    "vi": "Đánh dấu bằng nhãn của riêng bạn",
}


def _cmap(spec):
    if spec.path.suffix == ".ttc":
        return TTCollection(str(spec.path)).fonts[spec.index].getBestCmap()
    return TTFont(str(spec.path)).getBestCmap()


@pytest.mark.parametrize("lang", list(CAPTIONS))
def test_rtl_and_cjk_captions_render(lang):
    text = CAPTIONS[lang]
    spec = frame.font_for(lang)
    cmap = _cmap(spec)
    missing = [c for c in text if not c.isspace() and ord(c) not in cmap]
    assert not missing, f"{lang}: {spec.path.name} lacks {missing}"
    size, lines = frame.layout_caption(text, lang, 1000, 70, 40)
    img = Image.new("L", (1000, 120), 0)
    frame.draw_caption_lines(ImageDraw.Draw(img), lines, lang, size, 1000, 10, fill=255)
    assert img.getbbox() is not None


@pytest.mark.skipif(not features.check("raqm"), reason="Pillow lacks libraqm: Arabic/Indic shaping needs it (run.sh checks)")
def test_arabic_is_shaped():
    text = CAPTIONS["ar"]
    spec = frame.font_for("ar")
    shaped = ImageFont.truetype(str(spec.path), 60, layout_engine=ImageFont.Layout.RAQM)
    basic = ImageFont.truetype(str(spec.path), 60, layout_engine=ImageFont.Layout.BASIC)
    assert shaped.getlength(text, direction="rtl", language="ar") != basic.getlength(text)
    assert frame.load_font("ar", 60).getlength(text) == pytest.approx(shaped.getlength(text, direction="rtl", language="ar"))


def _marker_raw(path, size):
    img = Image.new("RGB", size, (235, 235, 235))
    ImageDraw.Draw(img).rectangle([0, size[1] - 60, size[0], size[1]], fill=(255, 0, 255))  # last app rows
    img.save(path)
    return path


@pytest.mark.parametrize("target_id", [t for t, v in TARGETS.items() if v.store != "website" or t == "web-phone"])
def test_screen_area_fully_inside_image(tmp_path, target_id):
    """The bezel may run off the bottom edge, the screen content (bottom buttons, home indicator) may not."""
    target = TARGETS[target_id]
    out = frame.frame_shot(_marker_raw(tmp_path / "raw.png", target.raw_size), target, "Notes", "en",
                           tmp_path / f"out.{extension(target)}")
    W, H = target.size
    with Image.open(out) as img:
        rgb = img.convert("RGB")
    rows = [y for y in range(H) if any(
        (lambda p: p[0] > 200 and p[1] < 90 and p[2] > 200)(rgb.getpixel((x, y))) for x in range(W // 4, 3 * W // 4, 7))]
    assert rows, "marker (the app's last rows) not visible"
    assert max(rows) <= H - round(H * frame.SCREEN_BOTTOM_MARGIN) + 1


@pytest.mark.parametrize("frame_name", ["phone", "tablet", "iphone", "ipad_land", "ipad"])
def test_device_scale_lets_bezel_bleed_but_not_screen(frame_name):
    cfg = frame._frames_config(frame.style_dir())[frame_name]
    W, H, band = 1080, 1920, 200
    scale = frame.device_scale(cfg, W, H, band)
    _, sy, _, sh = cfg["screen"]
    assert band + (sy + sh) * scale <= H - round(H * frame.SCREEN_BOTTOM_MARGIN) + 1
    assert cfg["size"][0] * scale <= W * cfg["max_width"] + 1
