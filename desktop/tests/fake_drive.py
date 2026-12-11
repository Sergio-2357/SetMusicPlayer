"""Google Drive in memory, with a change feed. Shared by several test devices.
A port of Android's `FakeDrive.kt`."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, replace
from typing import BinaryIO

from setmusicplayer.sync.drive import ChangePage, DriveError, RemoteChange, RemoteFile

PAGE = 3


@dataclass
class Entry:
    file: RemoteFile
    data: bytes
    folder: bool


class FakeDrive:
    def __init__(self, clock: Callable[[], int] = lambda: 0) -> None:
        self.clock = clock
        self.entries: dict[str, Entry] = {}
        self.feed: list[RemoteChange] = []
        self._next_id = 1
        self.fail_next: str | None = None
        """Set to make the next call of that name fail (after doing its work if `after_work`)."""
        self.after_work = False

    def _maybe_fail(self, call: str, before: bool) -> None:
        if self.fail_next == call and self.after_work != before:
            self.fail_next = None
            raise DriveError(f"fake failure in {call}")

    def _add(
        self,
        parent_id: str | None,
        name: str,
        data: bytes,
        folder: bool,
        song_id: str | None = None,
    ) -> RemoteFile:
        f = RemoteFile(f"f{self._next_id}", name, (parent_id or "root",), song_id, self.clock())
        self._next_id += 1
        self.entries[f.id] = Entry(f, data, folder)
        self.feed.append(RemoteChange(f.id, False, f))
        return f

    # --- helpers for tests -----------------------------------------------------------------------

    def files(self, parent_id: str) -> list[RemoteFile]:
        return [
            e.file for e in self.entries.values() if not e.folder and parent_id in e.file.parents
        ]

    def folder_id(self, name: str) -> str:
        return next(e.file.id for e in self.entries.values() if e.folder and e.file.name == name)

    def text(self, file_id: str) -> str:
        return self.entries[file_id].data.decode()

    def put(self, parent_id: str, name: str, text: str) -> RemoteFile:
        """A file written by some other device."""
        return self._add(parent_id, name, text.encode(), False)

    # --- Drive -----------------------------------------------------------------------------------

    async def find(self, parent_id: str | None, name: str) -> RemoteFile | None:
        parent = parent_id or "root"
        for e in self.entries.values():
            if parent in e.file.parents and e.file.name == name:
                return e.file
        return None

    async def list(self, parent_id: str) -> list[RemoteFile]:
        return [e.file for e in self.entries.values() if parent_id in e.file.parents]

    async def create_folder(self, parent_id: str | None, name: str) -> RemoteFile:
        return self._add(parent_id, name, b"", True)

    async def create_json(self, parent_id: str, name: str, text: str) -> RemoteFile:
        self._maybe_fail("create_json", before=True)
        f = self._add(parent_id, name, text.encode(), False)
        self._maybe_fail("create_json", before=False)
        return f

    async def update_json(self, file_id: str, text: str) -> None:
        e = self.entries.get(file_id)
        if e is None:
            raise DriveError("404")
        e.data = text.encode()
        self.feed.append(RemoteChange(file_id, False, e.file))

    async def read_json(self, file_id: str) -> str:
        e = self.entries.get(file_id)
        if e is None:
            raise DriveError("404")
        return e.data.decode()

    async def upload(
        self,
        parent_id: str,
        name: str,
        mime_type: str,
        song_id: str,
        length: int,
        open_file: Callable[[], BinaryIO],
    ) -> RemoteFile:
        self._maybe_fail("upload", before=True)
        with open_file() as f:
            data = f.read()
        assert len(data) == length
        return self._add(parent_id, name, data, False, song_id)

    async def download(self, file_id: str, out: BinaryIO) -> None:
        e = self.entries.get(file_id)
        if e is None:
            raise DriveError("404")
        out.write(e.data)

    async def delete(self, file_id: str) -> None:
        if self.entries.pop(file_id, None) is None:
            raise DriveError("404")
        self.feed.append(RemoteChange(file_id, True, None))

    async def start_page_token(self) -> str:
        return str(len(self.feed))

    async def changes(self, page_token: str) -> ChangePage:
        start = int(page_token)
        page = self.feed[start : start + PAGE]
        end = start + len(page)
        if end < len(self.feed):
            return ChangePage(page, str(end), None)
        return ChangePage(page, None, str(end))

    def age(self, file_id: str, created_time: int) -> None:
        e = self.entries[file_id]
        e.file = replace(e.file, created_time=created_time)
