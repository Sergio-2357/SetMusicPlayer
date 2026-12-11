"""Small real audio files for tests (valid MPEG frames, optional ID3 tags)."""

from __future__ import annotations

from pathlib import Path

from mutagen.easyid3 import EasyID3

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
