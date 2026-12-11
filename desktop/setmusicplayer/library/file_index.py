"""`files/index.json` (FORMAT §7.2): local files ↔ songIds, and the fingerprint cache.

Used only on the event loop, so it needs no locks. The local key is the file's
absolute path.
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, replace
from enum import Enum
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from ..data.files import read_json, write_json


class FileOwner(Enum):
    USER = "user"
    """The user's own file: the app never deletes it."""
    APP = "app"
    """A copy the app made (dropped on the page or downloaded from Drive):
    removed when its song is unmarked."""


@dataclass(frozen=True)
class ScannedFile:
    """One audio file as the folder scan reports it."""

    key: str
    name: str
    size: int
    mtime: int
    added_at: int
    title: str
    artist: str
    duration_ms: int


@dataclass(frozen=True)
class FileEntry:
    key: str
    name: str
    size: int
    mtime: int
    added_at: int
    title: str
    artist: str
    duration_ms: int
    song_id: str | None
    """None until fingerprinted."""
    owner: FileOwner


def _entry(scanned: ScannedFile, song_id: str | None, owner: FileOwner) -> FileEntry:
    s = scanned
    return FileEntry(
        s.key, s.name, s.size, s.mtime, s.added_at, s.title, s.artist, s.duration_ms, song_id, owner
    )


class FileIndex:
    def __init__(self, path: Path) -> None:
        self.path = path
        self._map: dict[str, FileEntry] = {}
        self._listeners: list[Callable[[], None]] = []

    # --- reading ---------------------------------------------------------------------------------

    @property
    def entries(self) -> list[FileEntry]:
        return list(self._map.values())

    def get(self, key: str) -> FileEntry | None:
        return self._map.get(key)

    def files_of(self, song_id: str) -> list[FileEntry]:
        """The song's local files, the user's own first."""
        files = [e for e in self._map.values() if e.song_id == song_id]
        files.sort(key=lambda e: 0 if e.owner is FileOwner.USER else 1)
        return files

    def on_change(self, listener: Callable[[], None]) -> None:
        self._listeners.append(listener)

    def publish(self) -> None:
        for listener in self._listeners:
            listener()

    # --- writing ---------------------------------------------------------------------------------

    def load(self) -> None:
        self._map.clear()
        try:
            obj = read_json(self.path) or {}
            for key, o in obj.get("files", {}).items():
                self._map[key] = FileEntry(
                    key=key,
                    name=o["name"],
                    size=int(o["size"]),
                    mtime=int(o["mtime"]),
                    added_at=int(o["addedAt"]),
                    title=o["title"],
                    artist=o["artist"],
                    duration_ms=int(o["durationMs"]),
                    song_id=o.get("songId"),
                    owner=FileOwner.APP if o.get("owner") == "app" else FileOwner.USER,
                )
        except (ValueError, KeyError, TypeError, AttributeError):
            self._map.clear()  # a damaged cache only costs re-fingerprinting
        self.publish()

    def is_unchanged(self, key: str, size: int, mtime: int) -> bool:
        prev = self._map.get(key)
        return prev is not None and prev.size == size and prev.mtime == mtime

    def apply_scan(self, scanned: list[ScannedFile]) -> list[FileEntry]:
        """Updates the index from a full scan. Unchanged files (same size and mtime)
        keep their fingerprint; new or changed ones need one. Returns the entries
        still waiting for a fingerprint."""
        seen: set[str] = set()
        for s in scanned:
            seen.add(s.key)
            prev = self._map.get(s.key)
            unchanged = prev is not None and prev.size == s.size and prev.mtime == s.mtime
            song_id = prev.song_id if (unchanged and prev is not None) else None
            owner = prev.owner if prev is not None else FileOwner.USER
            self._map[s.key] = _entry(s, song_id, owner)
        for key in [k for k in self._map if k not in seen]:
            del self._map[key]
        self.publish()
        return [e for e in self._map.values() if e.song_id is None]

    def set_fingerprint(
        self, key: str, song_id: str, title: str, artist: str, duration_ms: int
    ) -> None:
        """Stores a file's songId and its tags (both read once, when it is new or changed)."""
        entry = self._map.get(key)
        if entry is not None:
            self._map[key] = replace(
                entry, song_id=song_id, title=title, artist=artist, duration_ms=duration_ms
            )

    def add_app_file(self, scanned: ScannedFile, song_id: str) -> None:
        """Records a copy the app wrote itself (dropped or downloaded)."""
        self.add_file(scanned, song_id, FileOwner.APP)

    def add_file(self, scanned: ScannedFile, song_id: str, owner: FileOwner) -> None:
        """Records a file written into the music folder, already fingerprinted."""
        self._map[scanned.key] = _entry(scanned, song_id, owner)
        self.publish()
        self.save()

    def remove(self, key: str) -> None:
        if self._map.pop(key, None) is not None:
            self.publish()
            self.save()

    def save(self) -> None:
        files: dict[str, Any] = {
            e.key: {
                "name": e.name,
                "size": e.size,
                "mtime": e.mtime,
                "addedAt": e.added_at,
                "title": e.title,
                "artist": e.artist,
                "durationMs": e.duration_ms,
                "songId": e.song_id,
                "owner": e.owner.value,
            }
            for e in self._map.values()
        }
        write_json(self.path, {"format": FORMAT_VERSION, "files": files})
