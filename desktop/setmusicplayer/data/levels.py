"""`levels.json` (FORMAT §7): each measured song's peak and loudness
(SEMANTICS §14). A cache: losing it only means songs are measured again.
The page measures (it can decode the audio); this file only keeps the results."""

from __future__ import annotations

import math
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from .files import read_json, write_json


@dataclass(frozen=True)
class Levels:
    peak: float
    """The largest sample magnitude, full scale = 1."""
    loudness: float | None
    """Integrated loudness in LUFS; None for silence."""

    def to_json(self) -> dict[str, Any]:
        out: dict[str, Any] = {"peak": self.peak}
        if self.loudness is not None:
            out["loudness"] = self.loudness
        return out

    @staticmethod
    def from_json(obj: Any) -> Levels | None:
        """None if `obj` isn't a valid entry."""
        if not isinstance(obj, dict):
            return None
        peak = obj.get("peak")
        loudness = obj.get("loudness")
        if not _number(peak) or peak < 0:
            return None
        if loudness is not None and not _number(loudness):
            return None
        return Levels(float(peak), float(loudness) if loudness is not None else None)


def _number(value: Any) -> bool:
    return isinstance(value, int | float) and not isinstance(value, bool) and math.isfinite(value)


class LevelsFile:
    def __init__(self, path: Path) -> None:
        self.path = path
        self._songs: dict[str, Levels] | None = None

    def all(self) -> dict[str, Levels]:
        if self._songs is None:
            self._songs = self._load()
        return self._songs

    def get(self, song_id: str) -> Levels | None:
        return self.all().get(song_id)

    def put(self, song_id: str, levels: Levels) -> None:
        songs = self.all()
        songs[song_id] = levels
        write_json(
            self.path,
            {"format": FORMAT_VERSION, "songs": {k: v.to_json() for k, v in songs.items()}},
        )

    def _load(self) -> dict[str, Levels]:
        try:
            obj = read_json(self.path)
        except ValueError:
            obj = None  # damaged: measure again
        songs = obj.get("songs") if isinstance(obj, dict) else None
        if not isinstance(songs, dict):
            return {}
        out: dict[str, Levels] = {}
        for song_id, value in songs.items():
            levels = Levels.from_json(value)
            if levels is not None:
                out[str(song_id)] = levels
        return out
