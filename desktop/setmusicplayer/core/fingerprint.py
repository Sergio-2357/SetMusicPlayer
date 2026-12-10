"""Content fingerprint → songId (FORMAT §1.1).

Only the audio payload is hashed, so editing tags does not change a song's id.
Only container headers and two 256 KiB windows are read.
"""

from __future__ import annotations

import hashlib
from typing import BinaryIO, Protocol

WINDOW = 256 * 1024


class ByteSource(Protocol):
    @property
    def size(self) -> int: ...

    def read(self, offset: int, length: int) -> bytes: ...


class BytesSource:
    def __init__(self, data: bytes) -> None:
        self._data = data

    @property
    def size(self) -> int:
        return len(self._data)

    def read(self, offset: int, length: int) -> bytes:
        return self._data[offset : offset + length]


class FileSource:
    """Random-access reads from an open binary file."""

    def __init__(self, file: BinaryIO, size: int) -> None:
        self._file = file
        self._size = size

    @property
    def size(self) -> int:
        return self._size

    def read(self, offset: int, length: int) -> bytes:
        self._file.seek(offset)
        return self._file.read(length)


class _ParseError(Exception):
    pass


def fingerprint(src: ByteSource) -> str:
    start, end = payload_range(src)
    length = end - start
    if length <= 2 * WINDOW:
        data = src.read(start, length)
    else:
        data = src.read(start, WINDOW) + src.read(end - WINDOW, WINDOW)
    return hashlib.sha256(length.to_bytes(8, "big") + data).hexdigest()[:32]


def fingerprint_file(path: str) -> str:
    import os

    with open(path, "rb") as f:
        return fingerprint(FileSource(f, os.fstat(f.fileno()).st_size))


def payload_range(src: ByteSource) -> tuple[int, int]:
    """[start, end) of the audio payload; the whole file if parsing fails."""
    try:
        start, end = _detect(src)
    except _ParseError:
        return 0, src.size
    if start >= end:
        return 0, src.size
    return start, end


# --- container parsing -------------------------------------------------------


def _read(src: ByteSource, offset: int, length: int) -> bytes:
    if offset < 0 or length < 0 or offset + length > src.size:
        raise _ParseError
    data = src.read(offset, length)
    if len(data) != length:
        raise _ParseError
    return data


def _be(b: bytes) -> int:
    return int.from_bytes(b, "big")


def _le(b: bytes) -> int:
    return int.from_bytes(b, "little")


def _detect(src: ByteSource) -> tuple[int, int]:
    size = src.size
    start = _skip_id3v2(src, 0)
    head = src.read(start, min(12, size - start))
    if head[:4] == b"fLaC":
        return _strip_trailing(src, _flac_audio_start(src, start), size)
    if head[:4] == b"RIFF" and head[8:12] == b"WAVE":
        return _wav_data(src, start)
    if head[4:8] == b"ftyp":
        return _mp4_mdat(src, start)
    return _strip_trailing(src, start, size)


def _skip_id3v2(src: ByteSource, offset: int) -> int:
    while offset + 10 <= src.size and src.read(offset, 3) == b"ID3":
        header = _read(src, offset, 10)
        size_bytes = header[6:10]
        if any(b >= 0x80 for b in size_bytes):
            raise _ParseError
        tag_size = (
            (size_bytes[0] << 21) | (size_bytes[1] << 14) | (size_bytes[2] << 7) | size_bytes[3]
        )
        footer = 10 if header[5] & 0x10 else 0
        offset += 10 + tag_size + footer
        if offset > src.size:
            raise _ParseError
    return offset


def _strip_trailing(src: ByteSource, start: int, end: int) -> tuple[int, int]:
    while True:
        if end - start >= 128 and _read(src, end - 128, 3) == b"TAG":
            end -= 128
            continue
        if end - start >= 32 and _read(src, end - 32, 8) == b"APETAGEX":
            footer = _read(src, end - 32, 32)
            tag_size = _le(footer[12:16])
            flags = _le(footer[20:24])
            total = tag_size + (32 if flags & 0x80000000 else 0)
            if tag_size < 32 or total > end - start:
                raise _ParseError
            end -= total
            continue
        return start, end


def _flac_audio_start(src: ByteSource, start: int) -> int:
    offset = start + 4
    while True:
        header = _read(src, offset, 4)
        offset += 4 + _be(header[1:4])
        if offset > src.size:
            raise _ParseError
        if header[0] & 0x80:
            return offset


def _wav_data(src: ByteSource, start: int) -> tuple[int, int]:
    offset = start + 12
    while offset + 8 <= src.size:
        header = _read(src, offset, 8)
        chunk_size = _le(header[4:8])
        if header[:4] == b"data":
            return offset + 8, min(offset + 8 + chunk_size, src.size)
        offset += 8 + chunk_size + (chunk_size & 1)
    raise _ParseError


def _mp4_mdat(src: ByteSource, start: int) -> tuple[int, int]:
    offset = start
    best: tuple[int, int] | None = None
    while offset + 8 <= src.size:
        header = _read(src, offset, 8)
        box_size = _be(header[:4])
        header_len = 8
        if box_size == 1:
            box_size = _be(_read(src, offset + 8, 8))
            header_len = 16
        elif box_size == 0:
            box_size = src.size - offset
        if box_size < header_len:
            raise _ParseError
        content = (offset + header_len, min(offset + box_size, src.size))
        if header[4:8] == b"mdat" and (best is None or content[1] - content[0] > best[1] - best[0]):
            best = content
        offset += box_size
    if best is None:
        raise _ParseError
    return best
