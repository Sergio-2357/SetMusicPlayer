"""Small real audio files for tests (valid MPEG frames, optional ID3 tags)."""

from __future__ import annotations

import io
from pathlib import Path

from mutagen.easyid3 import EasyID3
from mutagen.id3 import APIC, ID3, ID3NoHeaderError
from PIL import Image

# MPEG-1 Layer III, 128 kbit/s, 44.1 kHz, no padding: 417-byte frames.
_HEADER = bytes([0xFF, 0xFB, 0x90, 0x64])
_FRAME = 417


def make_mp3(path: Path, seed: int, title: str = "", artist: str = "", frames: int = 40) -> Path:
    """An mp3 whose audio depends only on `seed` (so its songId does too)."""
    body = bytes((seed * 31 + i) % 251 for i in range(_FRAME - 4))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes((_HEADER + body) * frames)
    if title or artist:
        tags = EasyID3()
        if title:
            tags["title"] = title
        if artist:
            tags["artist"] = artist
        tags.save(path)
    return path


def png(size: tuple[int, int], color: str = "red") -> bytes:
    out = io.BytesIO()
    Image.new("RGB", size, color).save(out, "PNG")
    return out.getvalue()


def add_cover(path: Path, size: tuple[int, int], kind: int = 3, color: str = "red") -> Path:
    """Embeds a picture of `size` (ID3 APIC, `kind` 3 = front cover)."""
    try:
        tags = ID3(path)
    except ID3NoHeaderError:
        tags = ID3()
    tags.add(APIC(encoding=3, mime="image/png", type=kind, desc=str(kind), data=png(size, color)))
    tags.save(path)
    return path


def make_m4a(path: Path, hz: int = 440, seconds: float = 2.0, title: str = "") -> Path:
    """A real AAC m4a (encoded once with the ffmpeg of imageio-ffmpeg)."""
    import subprocess

    import imageio_ffmpeg

    path.parent.mkdir(parents=True, exist_ok=True)
    meta = ["-metadata", f"title={title}"] if title else []
    subprocess.run(
        [
            imageio_ffmpeg.get_ffmpeg_exe(),
            "-nostdin",
            "-loglevel",
            "error",
            "-y",
            "-f",
            "lavfi",
            "-i",
            f"sine=frequency={hz}:duration={seconds}",
            "-c:a",
            "aac",
            "-b:a",
            "96k",
            *meta,
            str(path),
        ],
        check=True,
    )
    return path
