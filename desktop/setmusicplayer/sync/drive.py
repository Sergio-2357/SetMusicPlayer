"""The sync engine's port to Google Drive (implemented over REST by
`data.drive.DriveRest`, in memory by the tests). A port of Android's `Drive.kt`.

`parent_id = None` means the root of My Drive. Every call may raise `OSError`
(`DriveError`); the sync then stops and is retried.
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from typing import BinaryIO, Protocol


class DriveError(OSError):
    """Drive could not be reached, or answered with an error."""


class SignInRequiredError(DriveError):
    """The user must sign in with Google (again)."""

    def __init__(self, detail: str = "Google sign-in required") -> None:
        super().__init__(detail)


@dataclass(frozen=True)
class RemoteFile:
    id: str
    name: str
    parents: tuple[str, ...] = field(default_factory=tuple)
    song_id: str | None = None
    """`appProperties.songId` of an audio file in `songs/`."""
    created_time: int = 0
    """Milliseconds since the epoch."""
    trashed: bool = False


@dataclass(frozen=True)
class RemoteChange:
    """One entry of Drive's change feed. `file` is None when the file is gone."""

    file_id: str
    removed: bool
    file: RemoteFile | None


@dataclass(frozen=True)
class ChangePage:
    changes: list[RemoteChange]
    next_page_token: str | None
    new_start_page_token: str | None


class Drive(Protocol):
    async def find(self, parent_id: str | None, name: str) -> RemoteFile | None: ...

    async def list(self, parent_id: str) -> list[RemoteFile]:
        """Every (non-trashed) child of a folder."""
        ...

    async def create_folder(self, parent_id: str | None, name: str) -> RemoteFile: ...

    async def create_json(self, parent_id: str, name: str, text: str) -> RemoteFile: ...

    async def update_json(self, file_id: str, text: str) -> None: ...

    async def read_json(self, file_id: str) -> str: ...

    async def upload(
        self,
        parent_id: str,
        name: str,
        mime_type: str,
        song_id: str,
        length: int,
        open_file: Callable[[], BinaryIO],
    ) -> RemoteFile:
        """Streams an audio file of `length` bytes up; `open_file` is called once and
        the file closed by the callee."""
        ...

    async def download(self, file_id: str, out: BinaryIO) -> None:
        """Streams a file down into `out`."""
        ...

    async def delete(self, file_id: str) -> None: ...

    async def start_page_token(self) -> str: ...

    async def changes(self, page_token: str) -> ChangePage: ...
