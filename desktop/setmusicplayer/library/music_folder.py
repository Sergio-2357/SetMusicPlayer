"""The PC's music folder: the only place whose audio counts (PLAN §5.6).

Files the user puts there are theirs (`owner: user`). Files dropped on the page
and songs downloaded from Drive are written here by the app (`owner: app`).
All methods block; callers run them with `asyncio.to_thread`.
"""

from __future__ import annotations

import os
import re
import shutil
import sys
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO

from ..core.candidates import extension, is_pc_audio_file
from ..data.tags import read_tags
from .file_index import ScannedFile

_UNSAFE = re.compile(r'[\\/:*?"<>|\x00-\x1f\x7f]')
_PART = ".part"


@dataclass(frozen=True)
class FoundFile:
    """A file found by listing the folder (no tags read yet)."""

    key: str
    name: str
    size: int
    mtime: int
    added_at: int


@dataclass(frozen=True)
class PendingFile:
    part: Path
    target: Path


def safe_file_name(base: str, ext: str) -> str:
    """A name any file system accepts: no reserved characters, at most 120 characters."""
    safe = _UNSAFE.sub("_", base).strip().strip(".")[:120].strip() or "song"
    return f"{safe}.{ext}" if ext else safe


class MusicFolder:
    def __init__(self, path: Path) -> None:
        self.path = path

    def ensure(self) -> bool:
        """Creates the folder if needed; False if it can't be reached (e.g. an unplugged drive)."""
        try:
            self.path.mkdir(parents=True, exist_ok=True)
            return self.path.is_dir()
        except OSError:
            return False

    def list_audio(self) -> list[FoundFile]:
        """Every audio file in the folder and its subfolders (SEMANTICS §10)."""
        return list(self._walk())

    def _walk(self) -> Iterator[FoundFile]:
        for dirpath, dirnames, filenames in os.walk(self.path):
            dirnames[:] = [d for d in dirnames if not d.startswith(".")]
            for name in filenames:
                if name.startswith(".") or not is_pc_audio_file(name):
                    continue
                full = os.path.join(dirpath, name)
                try:
                    st = os.stat(full)
                except OSError:
                    continue
                yield FoundFile(
                    key=os.path.abspath(full),
                    name=name,
                    size=st.st_size,
                    mtime=int(st.st_mtime),
                    added_at=int(st.st_ctime if sys.platform == "win32" else st.st_mtime),
                )

    def describe(self, found: FoundFile) -> ScannedFile:
        """Adds the file's tags."""
        tags = read_tags(Path(found.key))
        return ScannedFile(
            found.key,
            found.name,
            found.size,
            found.mtime,
            found.added_at,
            tags.title,
            tags.artist,
            tags.duration_ms,
        )

    def open(self, key: str) -> BinaryIO:
        return open(key, "rb")

    def begin_write(self, file_name: str) -> PendingFile:
        """Picks a free name at the folder's top level for a new app file. The bytes go
        to a hidden partial file first, so a crash never leaves a half file the scan sees."""
        self.path.mkdir(parents=True, exist_ok=True)
        target = self._free_name(file_name)
        return PendingFile(target.with_name("." + target.name + _PART), target)

    def finish_write(self, pending: PendingFile) -> ScannedFile:
        os.replace(pending.part, pending.target)
        target = pending.target
        st = target.stat()
        added = st.st_ctime if sys.platform == "win32" else st.st_mtime
        found = FoundFile(
            str(target.resolve()), target.name, st.st_size, int(st.st_mtime), int(added)
        )
        return self.describe(found)

    def abort_write(self, pending: PendingFile) -> None:
        pending.part.unlink(missing_ok=True)

    def write(self, file_name: str, write: Callable[[BinaryIO], None]) -> ScannedFile:
        """Writes a new app file in one go (blocking)."""
        pending = self.begin_write(file_name)
        try:
            with open(pending.part, "wb") as out:
                write(out)
                out.flush()
                os.fsync(out.fileno())
            return self.finish_write(pending)
        except BaseException:
            self.abort_write(pending)
            raise

    def copy_in(self, source: BinaryIO, file_name: str) -> ScannedFile:
        return self.write(file_name, lambda out: shutil.copyfileobj(source, out, 64 * 1024))

    def delete(self, key: str) -> None:
        Path(key).unlink(missing_ok=True)

    def _free_name(self, file_name: str) -> Path:
        ext = extension(file_name)
        base = file_name[: -(len(ext) + 1)] if ext else file_name
        name = safe_file_name(base, ext)
        stem = name[: -(len(ext) + 1)] if ext else name
        candidate = self.path / name
        n = 1
        while candidate.exists():
            candidate = self.path / (f"{stem} ({n}).{ext}" if ext else f"{stem} ({n})")
            n += 1
        return candidate
