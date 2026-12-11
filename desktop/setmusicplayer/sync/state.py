"""`sync/sync.json` (FORMAT §7.1): what this device knows about Drive.
A port of Android's `SyncStateFile.kt` (same fields, same file)."""

from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from ..data.files import read_json, write_json

FOLDERS = ("ops", "snapshots", "songs", "devices")


@dataclass(frozen=True)
class SyncState:
    folders: dict[str, str] = field(default_factory=dict)
    """root, ops, snapshots, songs, devices (and plays, added on first use) → Drive folder id.
    Empty until bootstrap."""
    changes_page_token: str | None = None
    applied: dict[str, int] = field(default_factory=dict)
    """Highest seq of each device whose ops are merged here."""
    last_seq: int = 0
    """Last seq this device reserved for an upload (may be ahead of applied after a failure)."""
    own_snapshot_seq: int = 0
    drive_songs: dict[str, str] = field(default_factory=dict)
    """songId → Drive file id of its audio."""
    device_written_at: int = 0
    """When devices/<me>.json was last written (ms)."""
    plays_listed: bool = False
    """Every device's plays/ file was read once (later changes come through the feed)."""

    @property
    def bootstrapped(self) -> bool:
        return self.changes_page_token is not None and all(
            k in self.folders for k in (*FOLDERS, "root")
        )


def _ints(obj: Any) -> dict[str, int]:
    return {k: int(v) for k, v in obj.items()} if isinstance(obj, dict) else {}


def _strs(obj: Any) -> dict[str, str]:
    return {k: str(v) for k, v in obj.items()} if isinstance(obj, dict) else {}


class SyncStateFile:
    def __init__(self, path: Path) -> None:
        self.path = path

    def load(self) -> SyncState:
        o = read_json(self.path)
        if not isinstance(o, dict):
            return SyncState()
        token = o.get("changesPageToken")
        return SyncState(
            folders=_strs(o.get("driveFolders")),
            changes_page_token=token if isinstance(token, str) else None,
            applied=_ints(o.get("applied")),
            last_seq=int(o.get("lastSeq") or 0),
            own_snapshot_seq=int(o.get("ownSnapshotSeq") or 0),
            drive_songs=_strs(o.get("driveSongs")),
            device_written_at=int(o.get("deviceWrittenAt") or 0),
            plays_listed=o.get("playsListed") is True,
        )

    def save(self, s: SyncState) -> None:
        write_json(
            self.path,
            {
                "format": FORMAT_VERSION,
                "driveFolders": s.folders,
                "changesPageToken": s.changes_page_token,
                "applied": s.applied,
                "lastSeq": s.last_seq,
                "ownSnapshotSeq": s.own_snapshot_seq,
                "driveSongs": s.drive_songs,
                "deviceWrittenAt": s.device_written_at,
                "playsListed": s.plays_listed,
            },
        )

    def clear(self) -> None:
        """Forgets Drive entirely (sign-out)."""
        self.path.unlink(missing_ok=True)
