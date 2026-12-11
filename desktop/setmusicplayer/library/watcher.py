"""Scans the music folder and fingerprints new files (ARCHITECTURE §4.1).

Scans run one at a time on the event loop; listing, tag reading and
fingerprinting run in a worker thread, one file at a time.
"""

from __future__ import annotations

import asyncio
import logging
import time
from dataclasses import dataclass
from pathlib import Path

from ..core.fingerprint import fingerprint_file
from ..data.tags import read_tags
from .file_index import FileIndex, ScannedFile
from .music_folder import FoundFile, MusicFolder

log = logging.getLogger(__name__)

SCAN_INTERVAL_S = 30


@dataclass(frozen=True)
class ScanProgress:
    folder_ok: bool = True
    running: bool = False
    done: int = 0
    total: int = 0


def _fingerprint(key: str) -> tuple[str, str, str, int] | None:
    try:
        song_id = fingerprint_file(key)
    except OSError:
        return None  # vanished or unreadable: retried on the next scan
    tags = read_tags(Path(key))
    return song_id, tags.title, tags.artist, tags.duration_ms


class FolderWatcher:
    def __init__(self, folder: MusicFolder, index: FileIndex) -> None:
        self.folder = folder
        self.index = index
        self.progress = ScanProgress()
        self.lock = asyncio.Lock()
        """Held by every scan, and by anyone writing app files into the folder, so a
        scan never sees a file whose index entry isn't written yet."""
        self._listeners: list = []

    def on_progress(self, listener) -> None:  # noqa: ANN001 — a plain callback
        self._listeners.append(listener)

    def _set_progress(self, progress: ScanProgress) -> None:
        self.progress = progress
        for listener in self._listeners:
            listener()

    async def run_forever(self) -> None:
        """Scans now and then every 30 s while the server runs."""
        while True:
            try:
                await self.scan()
            except Exception:  # noqa: BLE001 — a failed scan is retried on the next tick
                log.exception("scan failed")
            await asyncio.sleep(SCAN_INTERVAL_S)

    async def scan(self) -> bool:
        """Scans and waits until every file found was tried for a fingerprint
        (the scan barrier, SYNC §4). False if the folder can't be reached."""
        async with self.lock:
            return await self._scan_once()

    async def _scan_once(self) -> bool:
        folder_ok = await asyncio.to_thread(self.folder.ensure)
        if not folder_ok:
            # Keep the index: the folder may come back (an unplugged drive).
            self._set_progress(ScanProgress(folder_ok=False))
            return False
        found: list[FoundFile] = await asyncio.to_thread(self.folder.list_audio)
        scanned = [self._known_or_blank(f) for f in found]
        pending = self.index.apply_scan(scanned)
        if pending:
            self._set_progress(ScanProgress(running=True, total=len(pending)))
        last_publish = time.monotonic()
        for i, entry in enumerate(pending):
            result = await asyncio.to_thread(_fingerprint, entry.key)
            if result is not None:
                self.index.set_fingerprint(entry.key, *result)
            if time.monotonic() - last_publish > 1:
                self.index.publish()
                last_publish = time.monotonic()
            self._set_progress(ScanProgress(running=True, done=i + 1, total=len(pending)))
        self.index.publish()
        self.index.save()
        self._set_progress(ScanProgress())
        return True

    def _known_or_blank(self, f: FoundFile) -> ScannedFile:
        """Unchanged files keep the tags read before; the others are read with their fingerprint."""
        prev = self.index.get(f.key)
        if prev is not None and self.index.is_unchanged(f.key, f.size, f.mtime):
            return ScannedFile(
                f.key,
                f.name,
                f.size,
                f.mtime,
                prev.added_at,
                prev.title,
                prev.artist,
                prev.duration_ms,
            )
        return ScannedFile(f.key, f.name, f.size, f.mtime, f.added_at, "", "", 0)
