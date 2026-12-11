"""Files dropped on the page or picked with "Add songs" (PLAN §5.6, SYNC §4).

A file whose songId already has a local file is only marked, never stored twice.
Otherwise it is copied into the music folder (`owner: app`) and marked.
"""

from __future__ import annotations

import asyncio
import os
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO

from ..core.candidates import extension, is_pc_audio_file, title_from_file_name
from ..core.commands import MarkSong
from ..core.fingerprint import fingerprint_file
from ..core.model import SongMeta
from ..data.tags import read_tags
from .store import LibraryStore
from .watcher import FolderWatcher

ADDED = "added"
"""Copied into the music folder and marked."""
MARKED = "marked"
"""Already on this PC: only marked."""
ALREADY = "already"
"""Already in the library: nothing to do."""
NOT_AUDIO = "not_audio"


@dataclass(frozen=True)
class ImportResult:
    name: str
    status: str
    song_id: str | None = None


@dataclass(frozen=True)
class _Probe:
    song_id: str
    meta: SongMeta


def _probe(path: Path, name: str) -> _Probe:
    tags = read_tags(path)
    meta = SongMeta(
        title=tags.title or title_from_file_name(name),
        artist=tags.artist,
        duration_ms=tags.duration_ms,
        ext=extension(name),
        original_name=name,
    )
    return _Probe(fingerprint_file(str(path)), meta)


class Importer:
    def __init__(self, watcher: FolderWatcher, store: LibraryStore, temp_dir: Path) -> None:
        self.watcher = watcher
        self.index = watcher.index
        self.store = store
        self.temp_dir = temp_dir

    async def import_stream(self, name: str, source: BinaryIO) -> ImportResult:
        """Imports one uploaded file. The upload is first spooled to a temp file
        (outside the music folder) so it can be fingerprinted before deciding."""
        name = os.path.basename(name.replace("\\", "/"))
        if not is_pc_audio_file(name):
            return ImportResult(name, NOT_AUDIO)
        self.temp_dir.mkdir(parents=True, exist_ok=True)
        fd, tmp_name = tempfile.mkstemp(dir=self.temp_dir, suffix="." + extension(name))
        tmp = Path(tmp_name)
        try:
            with os.fdopen(fd, "wb") as out:
                await asyncio.to_thread(_copy, source, out)
            probe = await asyncio.to_thread(_probe, tmp, name)
            song_id = probe.song_id
            if self.store.view.is_marked(song_id):
                return ImportResult(name, ALREADY, song_id)
            if self.index.files_of(song_id):
                self.store.execute(MarkSong(song_id, probe.meta))
                return ImportResult(name, MARKED, song_id)
            async with self.watcher.lock:
                with open(tmp, "rb") as f:
                    scanned = await asyncio.to_thread(self.watcher.folder.copy_in, f, name)
                self.index.add_app_file(scanned, song_id)
            self.store.execute(MarkSong(song_id, probe.meta))
            return ImportResult(name, ADDED, song_id)
        finally:
            tmp.unlink(missing_ok=True)


def _copy(source: BinaryIO, out: BinaryIO) -> None:
    while chunk := source.read(64 * 1024):
        out.write(chunk)
