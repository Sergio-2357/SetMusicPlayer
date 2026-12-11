"""Song covers (UI.md §1, "Covers"): the picture embedded in each song's own file.
A port of Android's `Covers.kt`.

A cover is read only when the page asks for it, once per song. It is kept as a
small JPEG in `covers/<songId>.jpg`; an empty file means "no cover". A cached
file older than the song's file (tags edited) is read again.
"""

from __future__ import annotations

import base64
import io
import logging
import os
from enum import Enum
from pathlib import Path

import mutagen
from mutagen.flac import Picture
from PIL import Image

log = logging.getLogger(__name__)

STORED_PX = 600
"""Largest side of a stored cover: enough for the Now playing screen."""
JPEG_QUALITY = 85
FRONT_COVER = 3
"""The picture type of a front cover (ID3 APIC, FLAC and Ogg pictures)."""


class CoverResult(Enum):
    COVER = "cover"
    NONE = "none"
    UNKNOWN = "unknown"
    """No local file to read yet (e.g. still downloading): ask again later."""


def embedded_picture(path: str) -> bytes | None:
    """The front cover embedded in the file, else its first picture; None if it has none."""
    try:
        audio = mutagen.File(path)
    except Exception:  # noqa: BLE001 — a damaged file just has no cover
        return None
    if audio is None:
        return None
    pictures: list[tuple[int | None, bytes]] = []
    for pic in getattr(audio, "pictures", None) or []:  # FLAC
        pictures.append((pic.type, pic.data))
    tags = audio.tags
    if tags is not None:
        if hasattr(tags, "getall"):  # ID3 (mp3, WAV, AIFF)
            pictures += [(frame.type, frame.data) for frame in tags.getall("APIC")]
        else:
            try:
                covr = tags.get("covr") or []  # MP4
                blocks = tags.get("metadata_block_picture") or []  # Ogg
            except (TypeError, ValueError):
                covr, blocks = [], []
            pictures += [(None, bytes(c)) for c in covr]
            for block in blocks:
                try:
                    pic = Picture(base64.b64decode(block))
                except Exception:  # noqa: BLE001
                    continue
                pictures.append((pic.type, pic.data))
    for kind, data in pictures:
        if kind == FRONT_COVER and data:
            return data
    return next((data for _, data in pictures if data), None)


def shrink(image: bytes) -> bytes | None:
    """Re-encodes a picture as a JPEG at most STORED_PX wide or high; None if unreadable."""
    try:
        with Image.open(io.BytesIO(image)) as img:
            img = img.convert("RGB")
            img.thumbnail((STORED_PX, STORED_PX), Image.Resampling.LANCZOS)
            out = io.BytesIO()
            img.save(out, "JPEG", quality=JPEG_QUALITY)
            return out.getvalue()
    except Exception:  # noqa: BLE001 — a broken picture is no cover
        return None


class Covers:
    def __init__(self, folder: Path) -> None:
        self.folder = folder

    def path(self, song_id: str) -> Path:
        return self.folder / f"{song_id}.jpg"

    def produce(self, song_id: str, audio_file: str | None) -> CoverResult:
        """Makes sure `path(song_id)` is current. Blocking: run it in a thread."""
        cached = self.path(song_id)
        try:
            cached_mtime = cached.stat().st_mtime
        except OSError:
            cached_mtime = None
        if audio_file is None:
            if cached_mtime is None:
                return CoverResult.UNKNOWN
        else:
            try:
                file_mtime = os.stat(audio_file).st_mtime
            except OSError:
                file_mtime = None
            if file_mtime is None and cached_mtime is None:
                return CoverResult.UNKNOWN
            if cached_mtime is None or (file_mtime is not None and cached_mtime < file_mtime):
                picture = embedded_picture(audio_file)
                data = shrink(picture) if picture else None
                self.folder.mkdir(parents=True, exist_ok=True)
                tmp = self.folder / f"{song_id}.tmp"
                tmp.write_bytes(data or b"")
                os.replace(tmp, cached)
                log.debug("cover of %s: %s", song_id, "found" if data else "none")
        return CoverResult.COVER if cached.stat().st_size > 0 else CoverResult.NONE
