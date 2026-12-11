"""`plays.json` (FORMAT §7): listens per song (SEMANTICS §15). This device's own
counters, plus the latest copy of every other device's `plays/<deviceId>.json`
from Drive. Only this device changes its own part; the others are replaced
whole. A port of Android's `PlayCounts.kt` (same file)."""

from __future__ import annotations

import logging
from collections.abc import Callable
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION, plays
from ..core.plays import PlaysFile, PlayStat
from ..data.files import read_json, write_json

log = logging.getLogger(__name__)


def _stats(songs: Any) -> dict[str, PlayStat]:
    """A §5.4 `songs` object, read with the plays file's own rules."""
    return plays.decode_file({"format": FORMAT_VERSION, "device": "-", "songs": songs}).songs


class PlayCounts:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.mine: dict[str, PlayStat] = {}
        self.others: dict[str, dict[str, PlayStat]] = {}
        self.version = 0
        """Goes up with each listen; `uploaded` is the version last written to Drive."""
        self.uploaded = 0
        self._listeners: list[Callable[[], None]] = []
        self._load()

    def on_change(self, fn: Callable[[], None]) -> None:
        self._listeners.append(fn)

    def by_device(self, me: str) -> dict[str, dict[str, PlayStat]]:
        """device → songId → stat, with this device as `me`."""
        return {**self.others, me: self.mine}

    def weights(self, me: str) -> dict[str, float]:
        return plays.weights(self.by_device(me))

    def record(self, song_id: str, at: int) -> None:
        """One listen of `song_id` at `at` (Unix ms)."""
        self.mine = {**self.mine, song_id: plays.record(self.mine.get(song_id), at)}
        self.version += 1
        self._changed()

    def pending_upload(self, me: str) -> tuple[dict[str, Any], int] | None:
        """This device's file for Drive and its version, or None if Drive is up to date."""
        if self.version == self.uploaded:
            return None
        return plays.encode_file(PlaysFile(me, self.mine)), self.version

    def mark_uploaded(self, version: int) -> None:
        self.uploaded = max(self.uploaded, version)
        self._save()

    def replace(self, file: PlaysFile, me: str) -> None:
        """Another device's file, as just read from Drive (this device's own is ignored)."""
        if file.device == me:
            return
        self.others = {**self.others, file.device: file.songs}
        self._changed()

    def forget_drive(self) -> None:
        """Sync turned off: forgets the other devices' counts and that anything was uploaded."""
        self.others = {}
        self.uploaded = 0
        self._changed()

    def _changed(self) -> None:
        self._save()
        for fn in self._listeners:
            fn()

    def _load(self) -> None:
        try:
            o = read_json(self.path)
            if not isinstance(o, dict):
                return
            self.mine = _stats(o.get("mine"))
            others = o.get("others")
            for raw in others if isinstance(others, list) else []:
                try:
                    f = plays.decode_file(raw)
                except ValueError:
                    continue
                self.others[f.device] = f.songs
            self.version = _int(o.get("version"))
            self.uploaded = _int(o.get("uploaded"))
        except ValueError as e:
            # A damaged cache: own counts restart; the others come back with the next sync.
            log.warning("plays.json: %s", e)

    def _save(self) -> None:
        write_json(
            self.path,
            {
                "format": FORMAT_VERSION,
                "version": self.version,
                "uploaded": self.uploaded,
                "mine": plays.encode_file(PlaysFile("-", self.mine))["songs"],
                "others": [plays.encode_file(PlaysFile(d, s)) for d, s in self.others.items()],
            },
        )


def _int(value: Any) -> int:
    return value if isinstance(value, int) and not isinstance(value, bool) else 0
