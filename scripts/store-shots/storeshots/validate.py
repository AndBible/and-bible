from __future__ import annotations

from pathlib import Path

from PIL import Image

from .errors import ShotError
from .targets import Target

__all__ = ["ShotError", "validate_raw", "validate_final", "MAX_BYTES"]

# Play: at most 8 MB per screenshot. The App Store names no byte limit; the same cap keeps the
# phase 2 sweep (48 + 12 languages) small.
MAX_BYTES = 8 * 1024 * 1024
PLAY_MIN_SIDE, PLAY_MAX_SIDE = 320, 3840
_FORMATS = {".jpg": "JPEG", ".jpeg": "JPEG", ".png": "PNG", ".webp": "WEBP"}


def _fmt(size) -> str:
    return f"{size[0]}x{size[1]}"


def validate_raw(raw: Path, target: Target) -> None:
    """A raw capture must have exactly the target's raw size: never upscaled silently."""
    raw = Path(raw)
    with Image.open(raw) as img:
        if img.size != target.raw_size:
            raise ShotError(raw.stem, f"raw capture is {_fmt(img.size)}, expected "
                                      f"{_fmt(target.raw_size)} for {target.id}")


def validate_final(img: Path, target: Target) -> None:
    """A framed image has exactly the target size, plain RGB (no alpha, no palette), the file format its
    name says, at most MAX_BYTES, and for Play the store's dimension rules."""
    img = Path(img)
    with Image.open(img) as im:
        if im.size != target.size:
            raise ShotError(img.stem, f"image is {_fmt(im.size)}, expected {_fmt(target.size)} for {target.id}")
        if im.mode != "RGB":
            raise ShotError(img.stem, f"image mode is {im.mode}, expected RGB (no alpha) for {target.id}")
        want = _FORMATS.get(img.suffix.lower())
        if want and im.format != want:
            raise ShotError(img.stem, f"file is {im.format} but named {img.suffix}: expected {want} for {target.id}")
    if target.store == "play":
        short, long = sorted(target.size)
        if short < PLAY_MIN_SIDE or long > PLAY_MAX_SIDE or long > 2 * short:
            raise ShotError(img.stem, f"{_fmt(target.size)} breaks the Play rules for {target.id}: sides "
                                      f"{PLAY_MIN_SIDE}-{PLAY_MAX_SIDE} px, long side at most twice the short one")
    if target.store != "website":
        size = img.stat().st_size
        if size > MAX_BYTES:
            raise ShotError(img.stem, f"{size / 2**20:.1f} MiB is over the {MAX_BYTES / 2**20:.1f} MiB limit for {target.id}")
