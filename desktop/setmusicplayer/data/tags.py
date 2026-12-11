"""Song metadata from audio tags (FORMAT §4 `meta`), read with mutagen."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import mutagen


@dataclass(frozen=True)
class Tags:
    title: str
    artist: str
    duration_ms: int


# The "easy" key first, then the raw keys of formats mutagen has no easy view
# for (ID3 inside WAV/AIFF).
_TITLE_KEYS = ("title", "TIT2")
_ARTIST_KEYS = ("artist", "TPE1")


def _first(tags: object, keys: tuple[str, ...]) -> str:
    for key in keys:
        try:
            value = tags[key]  # type: ignore[index]
        except (KeyError, TypeError, ValueError):
            continue
        if hasattr(value, "text"):
            value = value.text
        if isinstance(value, list):
            value = value[0] if value else ""
        text = str(value).strip()
        if text:
            return text
    return ""


def read_tags(path: Path) -> Tags:
    """Title, artist and duration; empty strings and 0 when unknown or unreadable."""
    try:
        audio = mutagen.File(path, easy=True)
    except Exception:  # noqa: BLE001 — any damaged file just has no tags
        audio = None
    if audio is None:
        return Tags("", "", 0)
    length = getattr(audio.info, "length", 0) or 0
    tags = audio.tags
    return Tags(_first(tags, _TITLE_KEYS), _first(tags, _ARTIST_KEYS), int(round(length * 1000)))


def sample_rate(path: Path) -> int | None:
    """The file's sample rate in Hz, or None when unknown or unreadable."""
    try:
        audio = mutagen.File(path)
    except Exception:  # noqa: BLE001
        return None
    rate = getattr(getattr(audio, "info", None), "sample_rate", None) if audio is not None else None
    return rate if isinstance(rate, int) and rate > 0 else None
