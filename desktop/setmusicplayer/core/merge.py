"""Applying ops and merging states (SEMANTICS §2).

Every function here is commutative, associative and idempotent: the final
state does not depend on the order or repetition of what is merged.
"""

from __future__ import annotations

from typing import Any, Callable, TypeVar

from .codec import canonical, encode_expr, encode_meta
from .model import (
    KIND_DYNAMIC,
    LibraryState,
    Member,
    Op,
    PlaylistAddSong,
    PlaylistCreate,
    PlaylistDelete,
    PlaylistMoveSong,
    PlaylistRecord,
    PlaylistRemoveSong,
    PlaylistRename,
    PlaylistSetExpression,
    Register,
    SongMark,
    SongRecord,
    SongRename,
    SongUnmark,
)

T = TypeVar("T")


def _plain(v: Any) -> Any:
    return v


def merge_reg(
    a: Register[T] | None, b: Register[T] | None, enc: Callable[[T], Any] = _plain
) -> Register[T] | None:
    """Last writer wins. Equal clocks with different values (never produced by
    a correct app) are resolved by comparing canonical JSON, to stay deterministic."""
    if a is None:
        return b
    if b is None:
        return a
    if a.c != b.c:
        return a if a.c > b.c else b
    if a.v == b.v:
        return a
    return a if canonical(enc(a.v)) >= canonical(enc(b.v)) else b


def _max_clock(a: str | None, b: str | None) -> str | None:
    if a is None:
        return b
    if b is None:
        return a
    return max(a, b)


def _merge_kind(rec: PlaylistRecord, kind: str | None, created_at: str | None) -> None:
    """kind/createdAt never change; if two disagree (corrupt data) the earliest wins."""
    if kind is None or created_at is None:
        return
    if rec.created_at is None or (created_at, kind) < (rec.created_at, rec.kind or ""):
        rec.kind, rec.created_at = kind, created_at


# --- ops ------------------------------------------------------------------------------


def apply_op(state: LibraryState, op: Op) -> None:
    if isinstance(op, SongMark):
        song = state.songs.setdefault(op.song, SongRecord())
        song.meta = merge_reg(song.meta, Register(op.meta, op.c), encode_meta)
        song.marked = merge_reg(song.marked, Register(True, op.c))
    elif isinstance(op, SongUnmark):
        song = state.songs.setdefault(op.song, SongRecord())
        song.marked = merge_reg(song.marked, Register(False, op.c))
        song.unmarked_at = _max_clock(song.unmarked_at, op.c)
    elif isinstance(op, SongRename):
        song = state.songs.setdefault(op.song, SongRecord())
        song.title = merge_reg(song.title, Register(op.title, op.c))
    elif isinstance(op, PlaylistCreate):
        pl = state.playlists.setdefault(op.pl, PlaylistRecord())
        _merge_kind(pl, op.kind, op.c)
        pl.name = merge_reg(pl.name, Register(op.name, op.c))
        pl.deleted = merge_reg(pl.deleted, Register(False, op.c))
        if op.kind == KIND_DYNAMIC:
            pl.expr = merge_reg(pl.expr, Register(op.expr, op.c), encode_expr)
    elif isinstance(op, PlaylistRename):
        pl = state.playlists.setdefault(op.pl, PlaylistRecord())
        pl.name = merge_reg(pl.name, Register(op.name, op.c))
    elif isinstance(op, PlaylistDelete):
        pl = state.playlists.setdefault(op.pl, PlaylistRecord())
        pl.deleted = merge_reg(pl.deleted, Register(True, op.c))
    elif isinstance(op, PlaylistSetExpression):
        pl = state.playlists.setdefault(op.pl, PlaylistRecord())
        pl.expr = merge_reg(pl.expr, Register(op.expr, op.c), encode_expr)
    elif isinstance(op, PlaylistAddSong):
        m = state.playlists.setdefault(op.pl, PlaylistRecord()).members.setdefault(op.song, Member())
        m.in_ = merge_reg(m.in_, Register(True, op.c))
        m.pos = merge_reg(m.pos, Register(op.pos, op.c))
    elif isinstance(op, PlaylistRemoveSong):
        m = state.playlists.setdefault(op.pl, PlaylistRecord()).members.setdefault(op.song, Member())
        m.in_ = merge_reg(m.in_, Register(False, op.c))
    elif isinstance(op, PlaylistMoveSong):
        m = state.playlists.setdefault(op.pl, PlaylistRecord()).members.setdefault(op.song, Member())
        m.pos = merge_reg(m.pos, Register(op.pos, op.c))
    else:  # pragma: no cover
        raise TypeError(op)


def apply_ops(state: LibraryState, ops: list[Op]) -> None:
    for op in ops:
        apply_op(state, op)


# --- states ----------------------------------------------------------------------------------


def merge_state(into: LibraryState, other: LibraryState) -> None:
    """Merge `other` into `into`. `other` is not modified and shares no mutable objects afterwards."""
    for song_id, src in other.songs.items():
        dst = into.songs.setdefault(song_id, SongRecord())
        dst.meta = merge_reg(dst.meta, src.meta, encode_meta)
        dst.marked = merge_reg(dst.marked, src.marked)
        dst.unmarked_at = _max_clock(dst.unmarked_at, src.unmarked_at)
        dst.title = merge_reg(dst.title, src.title)
    for pl_id, src_pl in other.playlists.items():
        dst_pl = into.playlists.setdefault(pl_id, PlaylistRecord())
        _merge_kind(dst_pl, src_pl.kind, src_pl.created_at)
        dst_pl.name = merge_reg(dst_pl.name, src_pl.name)
        dst_pl.deleted = merge_reg(dst_pl.deleted, src_pl.deleted)
        dst_pl.expr = merge_reg(dst_pl.expr, src_pl.expr, encode_expr)
        for song_id, src_m in src_pl.members.items():
            dst_m = dst_pl.members.setdefault(song_id, Member())
            dst_m.in_ = merge_reg(dst_m.in_, src_m.in_)
            dst_m.pos = merge_reg(dst_m.pos, src_m.pos)


def copy_state(state: LibraryState) -> LibraryState:
    out = LibraryState()
    merge_state(out, state)
    return out
