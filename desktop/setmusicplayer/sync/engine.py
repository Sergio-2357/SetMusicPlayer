"""One device's side of the sync protocol (spec/SYNC.md): bootstrap, push, pull,
audio, compaction. A step-by-step port of Android's `SyncEngine.kt`.

Only one sync runs at a time; errors (no network, Drive refusing) propagate as
`OSError` and the caller retries later. Nothing is lost by stopping halfway:
every step is idempotent and the outbox is only cleared after a successful upload.
"""

from __future__ import annotations

import asyncio
import json
import re
import time
from collections.abc import Callable
from dataclasses import dataclass, replace
from enum import Enum
from typing import Any, Protocol

from ..core import FORMAT_VERSION
from ..core.codec import (
    UnsupportedFormatError,
    check_format,
    decode_batch,
    decode_snapshot,
    encode_batch,
    encode_snapshot,
)
from ..core.model import LibraryState, Op
from ..core.plays import PlaysFile, decode_file
from ..library.play_counts import PlayCounts
from ..library.store import LibraryStore
from .drive import Drive, RemoteFile
from .state import FOLDERS, SyncState, SyncStateFile

ROOT = "SetMusicPlayer"
FORMAT_FILE = "format.json"
PLAYS = "plays"
SNAPSHOT_EVERY = 200
KEEP_OPS_MS = 30 * 24 * 3600 * 1000
HOUR_MS = 3600 * 1000

_OPS_NAME = re.compile(r"^(.+)-(\d{8,})\.json$")


class AudioTransfer(Protocol):
    """The audio step of a sync (SYNC §4), kept apart so the metadata sync can be tested alone."""

    async def run(self, songs_folder: str, drive_songs: dict[str, str]) -> dict[str, str]:
        """Uploads, downloads and deletes audio; returns the updated songId → Drive file id map."""
        ...


class SyncOutcome(Enum):
    DONE = "done"
    NEEDS_APP_UPDATE = "needs_app_update"


@dataclass(frozen=True)
class _Batch:
    device: str
    seq: int
    ops: list[Op]


@dataclass(frozen=True)
class _Snapshot:
    device: str
    covers: dict[str, int]
    state: LibraryState


def ops_file_name(device: str, seq: int) -> str:
    return f"{device}-{seq:08d}.json"


def ops_name(name: str) -> tuple[str, int] | None:
    """`<device>-<seq>.json` → (device, seq), or None for any other name."""
    m = _OPS_NAME.match(name)
    return (m.group(1), int(m.group(2))) if m else None


def oldest_per_song(files: list[RemoteFile]) -> dict[str, str]:
    """songId → id of its oldest Drive file (SYNC §4: duplicates keep the oldest)."""
    best: dict[str, RemoteFile] = {}
    for f in files:
        if f.song_id is None:
            continue
        known = best.get(f.song_id)
        if known is None or f.created_time < known.created_time:
            best[f.song_id] = f
    return {song_id: f.id for song_id, f in best.items()}


def _dumps(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def _now_ms() -> int:
    return int(time.time() * 1000)


class SyncEngine:
    def __init__(
        self,
        drive: Drive,
        library: LibraryStore,
        state_file: SyncStateFile,
        device_name: str,
        platform: str,
        audio: AudioTransfer | None = None,
        plays: PlayCounts | None = None,
        now: Callable[[], int] = _now_ms,
        snapshot_every: int = SNAPSHOT_EVERY,
    ) -> None:
        self._drive = drive
        self._library = library
        self._state_file = state_file
        self._device_name = device_name
        self._platform = platform
        self._audio = audio
        self._plays = plays
        self._now = now
        self._snapshot_every = snapshot_every
        self._lock = asyncio.Lock()

    @property
    def _me(self) -> str:
        return self._library.device_id

    async def sync(self) -> SyncOutcome:
        async with self._lock:
            s = self._state_file.load()
            try:
                if not s.bootstrapped:
                    s = await self._bootstrap(s)
                s = await self._push(s)
                s = await self._pull(s)
                # Both sides may have had a "Gym": number them now; pushed next round.
                self._library.resolve_conflicts()
                s = await self._sync_plays(s)
                if self._audio is not None:
                    songs = await self._audio.run(s.folders["songs"], s.drive_songs)
                    s = self._save(replace(s, drive_songs=songs))
                s = await self._compact(s)
                if self._now() - s.device_written_at > HOUR_MS:
                    s = await self._write_device(s)
                return SyncOutcome.DONE
            except UnsupportedFormatError:
                return SyncOutcome.NEEDS_APP_UPDATE

    # --- §2 bootstrap ----------------------------------------------------------------------------

    async def _bootstrap(self, start: SyncState) -> SyncState:
        d = self._drive
        root = await d.find(None, ROOT) or await d.create_folder(None, ROOT)
        folders = {"root": root.id}
        for name in FOLDERS:
            folders[name] = (await d.find(root.id, name) or await d.create_folder(root.id, name)).id
        fmt = await d.find(root.id, FORMAT_FILE)
        if fmt is None:
            await d.create_json(root.id, FORMAT_FILE, _dumps({"format": FORMAT_VERSION}))
        else:
            check_format(json.loads(await d.read_json(fmt.id)))
        # Take the token first: anything created while we list shows up in the next pull.
        token = await d.start_page_token()
        s = self._save(replace(start, folders=folders))

        applied = dict(s.applied)
        for file in await d.list(folders["snapshots"]):
            snapshot = await self._read_snapshot(file)
            if snapshot is None:
                continue
            self._library.merge_snapshot(snapshot.state)
            for dev, n in snapshot.covers.items():
                if n > applied.get(dev, 0):
                    applied[dev] = n
        batches: list[tuple[RemoteFile, tuple[str, int]]] = []
        for f in await d.list(folders["ops"]):
            ds = ops_name(f.name)
            if ds is not None and ds[1] > applied.get(ds[0], 0):
                batches.append((f, ds))
        batches.sort(key=lambda b: b[1])
        for file, (dev, seq) in batches:
            batch = await self._read_batch(file)
            if batch is None:
                continue
            self._library.merge_remote(batch.ops)
            if seq > applied.get(dev, 0):
                applied[dev] = seq
        songs = oldest_per_song(await d.list(folders["songs"]))
        s = self._save(
            replace(
                s,
                applied=applied,
                last_seq=max(s.last_seq, applied.get(self._me, 0)),
                drive_songs=songs,
                changes_page_token=token,
            )
        )
        return await self._write_device(s)

    # --- §3.1 push -------------------------------------------------------------------------------

    async def _push(self, start: SyncState) -> SyncState:
        ops = self._library.pending_ops()
        if not ops:
            return start
        # Reserve the seq before uploading: if the upload succeeds but the answer is
        # lost, the retry uses a new seq (a harmless duplicate, never a clash).
        seq = start.last_seq + 1
        s = self._save(replace(start, last_seq=seq))
        text = _dumps(encode_batch(self._me, seq, ops))
        await self._drive.create_json(s.folders["ops"], ops_file_name(self._me, seq), text)
        self._library.mark_pushed(len(ops))
        return self._save(replace(s, applied={**s.applied, self._me: seq}))

    # --- §3.2 pull -------------------------------------------------------------------------------

    async def _pull(self, start: SyncState) -> SyncState:
        s = start
        token = s.changes_page_token
        assert token is not None
        ops_folder = s.folders["ops"]
        snapshots_folder = s.folders["snapshots"]
        songs_folder = s.folders["songs"]
        plays_folder = s.folders.get(PLAYS)
        while True:
            page = await self._drive.changes(token)
            applied = dict(s.applied)
            songs = dict(s.drive_songs)
            # Ops of one device are written one after another, so the feed lists
            # them in seq order; merging is idempotent and order-free anyway.
            for change in page.changes:
                file = change.file
                if change.removed or file is None or file.trashed:
                    songs = {k: v for k, v in songs.items() if v != change.file_id}
                    continue
                if ops_folder in file.parents:
                    ds = ops_name(file.name)
                    if ds is None or ds[0] == self._me:
                        continue
                    batch = await self._read_batch(file)
                    if batch is None:
                        continue
                    self._library.merge_remote(batch.ops)
                    if ds[1] > applied.get(ds[0], 0):
                        applied[ds[0]] = ds[1]
                elif snapshots_folder in file.parents:
                    snapshot = await self._read_snapshot(file)
                    if snapshot is None or snapshot.device == self._me:
                        continue
                    self._library.merge_snapshot(snapshot.state)
                    for dev, n in snapshot.covers.items():
                        if dev != self._me and n > applied.get(dev, 0):
                            applied[dev] = n
                elif plays_folder is not None and plays_folder in file.parents:
                    if file.name != f"{self._me}.json":
                        await self._read_plays(file)
                elif songs_folder in file.parents:
                    if file.song_id is None:
                        continue
                    known = songs.setdefault(file.song_id, file.id)
                    # Two devices uploaded the same song: the feed lists the newer one
                    # later, so it goes (SYNC §4). Another device may delete it first.
                    if known != file.id:
                        try:
                            await self._drive.delete(file.id)
                        except OSError:
                            pass
            token = page.next_page_token or page.new_start_page_token or token
            s = self._save(replace(s, applied=applied, drive_songs=songs, changes_page_token=token))
            if page.next_page_token is None:
                return s

    # --- §3 step 3: play counts (SEMANTICS §15) --------------------------------------------------

    async def _sync_plays(self, start: SyncState) -> SyncState:
        """Reads every other device's `plays/<id>.json` once (devices that synced before
        play counts existed haven't seen them in the changes feed), then uploads this
        device's own file if a listen happened since the last upload."""
        counts = self._plays
        if counts is None:
            return start
        s = start
        folder = s.folders.get(PLAYS)
        if folder is None:
            root = s.folders["root"]
            folder = (
                await self._drive.find(root, PLAYS) or await self._drive.create_folder(root, PLAYS)
            ).id
            s = self._save(replace(s, folders={**s.folders, PLAYS: folder}))
        if not s.plays_listed:
            for file in await self._drive.list(folder):
                if file.name != f"{self._me}.json":
                    await self._read_plays(file)
            s = self._save(replace(s, plays_listed=True))
        pending = counts.pending_upload(self._me)
        if pending is not None:
            body, version = pending
            await self._write_own(folder, f"{self._me}.json", _dumps(body))
            counts.mark_uploaded(version)
        return s

    async def _read_plays(self, file: RemoteFile) -> None:
        """Another device's counts replace what this PC had for it. A damaged file, or
        one from a newer format, is skipped (that device keeps its previous counts)."""
        if self._plays is None:
            return
        try:
            got: PlaysFile = decode_file(json.loads(await self._drive.read_json(file.id)))
        except (ValueError, KeyError, TypeError):
            return
        self._plays.replace(got, self._me)

    # --- §5 compaction ---------------------------------------------------------------------------

    async def _compact(self, start: SyncState) -> SyncState:
        mine = start.applied.get(self._me, 0)
        if mine - start.own_snapshot_seq < self._snapshot_every:
            return start
        folder = start.folders["snapshots"]
        text = _dumps(encode_snapshot(self._me, start.applied, self._library.snapshot()))
        await self._write_own(folder, f"{self._me}.json", text)
        s = self._save(replace(start, own_snapshot_seq=mine))
        cutoff = self._now() - KEEP_OPS_MS
        for file in await self._drive.list(start.folders["ops"]):
            ds = ops_name(file.name)
            if ds is None:
                continue
            if ds[0] == self._me and ds[1] <= mine and file.created_time < cutoff:
                await self._drive.delete(file.id)
        return s

    # --- helpers ---------------------------------------------------------------------------------

    async def _write_device(self, start: SyncState) -> SyncState:
        text = _dumps(
            {
                "format": FORMAT_VERSION,
                "name": self._device_name,
                "platform": self._platform,
                "lastSync": self._library.clock_now(),
            }
        )
        await self._write_own(start.folders["devices"], f"{self._me}.json", text)
        return self._save(replace(start, device_written_at=self._now()))

    async def _write_own(self, folder: str, name: str, text: str) -> None:
        existing = await self._drive.find(folder, name)
        if existing is None:
            await self._drive.create_json(folder, name, text)
        else:
            await self._drive.update_json(existing.id, text)

    async def _read_batch(self, file: RemoteFile) -> _Batch | None:
        """A batch, or None if it is damaged (skipped; it can never become readable).
        Newer formats raise `UnsupportedFormatError`."""
        return await self._read(file, lambda v: _Batch(*decode_batch(v)))

    async def _read_snapshot(self, file: RemoteFile) -> _Snapshot | None:
        return await self._read(file, lambda v: _Snapshot(*decode_snapshot(v)))

    async def _read(self, file: RemoteFile, decode: Callable[[Any], Any]) -> Any:
        text = await self._drive.read_json(file.id)
        try:
            return decode(json.loads(text))
        except UnsupportedFormatError:
            raise
        except (ValueError, KeyError, TypeError):
            return None

    def _save(self, s: SyncState) -> SyncState:
        self._state_file.save(s)
        return s
