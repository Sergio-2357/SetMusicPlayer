"""The audio step of a sync (SYNC §4). A port of Android's `AudioSync.kt`.

Uploads marked songs Drive lacks, downloads marked songs this PC lacks (only
after a complete scan, so a copy already in the music folder is reused instead
of downloaded again), and cleans up after unmarks. One transfer at a time,
streamed; a failed transfer is retried next sync.
"""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable

from ..core.model import SongMeta
from ..core.view import LibraryView
from ..library.file_index import FileEntry, FileIndex, FileOwner
from ..library.music_folder import MusicFolder, safe_file_name
from ..library.watcher import FolderWatcher
from .drive import Drive

_MIME = {
    "mp3": "audio/mpeg",
    "m4a": "audio/mp4",
    "aac": "audio/mp4",
    "ogg": "audio/ogg",
    "oga": "audio/ogg",
    "opus": "audio/opus",
    "flac": "audio/flac",
    "wav": "audio/wav",
}


def mime_type(ext: str) -> str:
    return _MIME.get(ext.lower(), "application/octet-stream")


def file_name(meta: SongMeta) -> str:
    """ "Artist - Title.ext", safe for any file system (as on Android)."""
    base = " - ".join(x for x in (meta.artist, meta.title) if x.strip())
    if not base.strip():
        dot = meta.original_name.rfind(".")
        base = meta.original_name[:dot] if dot >= 0 else meta.original_name
    return safe_file_name(base, meta.ext)


class AudioSync:
    def __init__(
        self,
        drive: Drive,
        view: Callable[[], LibraryView | None],
        watcher: FolderWatcher,
        scan_barrier: Callable[[], Awaitable[bool]],
    ) -> None:
        """`scan_barrier` scans and waits for fingerprints; False if the folder can't be
        read. App files are written and indexed under the watcher's lock."""
        self._drive = drive
        self._view = view
        self._watcher = watcher
        self._index: FileIndex = watcher.index
        self._lock = watcher.lock
        self._scan_barrier = scan_barrier

    @property
    def _folder(self) -> MusicFolder:
        return self._watcher.folder  # follows a change of music folder

    async def run(self, songs_folder: str, drive_songs: dict[str, str]) -> dict[str, str]:
        can_see_files = await self._scan_barrier()
        library = self._view()
        if library is None:
            return drive_songs
        on_drive = dict(drive_songs)
        failure: OSError | None = None

        async def attempt(step: Callable[[], Awaitable[None]]) -> None:
            nonlocal failure
            try:
                await step()
            except OSError as e:
                failure = failure or e

        files: dict[str, list[FileEntry]] = {}
        for entry in self._index.entries:
            if entry.song_id is not None:
                files.setdefault(entry.song_id, []).append(entry)

        for song_id, entries in files.items():
            song = library.songs.get(song_id)
            app = [e for e in entries if e.owner is FileOwner.APP]
            if song is not None and song.marked and len(app) < len(entries):
                # Prefer the user's copy: the downloaded one is redundant.
                for e in app:
                    await attempt(lambda e=e: self._delete_local(e))
            elif song is not None and not song.marked:
                # Unmarked: the app's copies go; the user's files stay (they become New again).
                for e in app:
                    await attempt(lambda e=e: self._delete_local(e))

        for song_id, song in library.songs.items():
            meta = song.meta
            if meta is None:
                continue
            drive_id = on_drive.get(song_id)
            mine = sorted(
                files.get(song_id, []), key=lambda e: 0 if e.owner is FileOwner.USER else 1
            )
            local = mine[0] if mine else None
            if not song.marked and drive_id is not None:

                async def remove(song_id: str = song_id, drive_id: str = drive_id) -> None:
                    await self._drive.delete(drive_id)
                    on_drive.pop(song_id, None)

                await attempt(remove)
            elif song.marked and drive_id is None and local is not None:

                async def upload(
                    song_id: str = song_id, meta: SongMeta = meta, local: FileEntry = local
                ) -> None:
                    file = await self._drive.upload(
                        songs_folder,
                        f"{song_id}.{meta.ext}",
                        mime_type(meta.ext),
                        song_id,
                        local.size,
                        lambda: self._folder.open(local.key),
                    )
                    on_drive[song_id] = file.id

                await attempt(upload)
            elif song.marked and drive_id is not None and local is None and can_see_files:
                await attempt(lambda s=song_id, m=meta, d=drive_id: self._download(s, m, d))

        if failure is not None:
            raise failure
        return on_drive

    async def _download(self, song_id: str, meta: SongMeta, drive_id: str) -> None:
        async with self._lock:
            pending = self._folder.begin_write(file_name(meta))
            try:
                with open(pending.part, "wb") as out:
                    await self._drive.download(drive_id, out)
                scanned = await asyncio.to_thread(self._folder.finish_write, pending)
            except BaseException:
                self._folder.abort_write(pending)
                raise
            self._index.add_app_file(scanned, song_id)

    async def _delete_local(self, entry: FileEntry) -> None:
        async with self._lock:
            await asyncio.to_thread(self._folder.delete, entry.key)
            self._index.remove(entry.key)
