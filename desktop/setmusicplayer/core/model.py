"""Data model (FORMAT §3–6).

Registers, metadata, expressions and ops are immutable. Records and the
library state are mutable, but only `merge` mutates them.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Generic, TypeVar, Union

T = TypeVar("T")

KIND_STATIC = "static"
KIND_DYNAMIC = "dynamic"

UNION = "union"
INTERSECTION = "intersection"
DIFFERENCE = "difference"
SYMMETRIC_DIFFERENCE = "symmetric_difference"
SET_OPERATORS = (UNION, INTERSECTION, DIFFERENCE, SYMMETRIC_DIFFERENCE)


@dataclass(frozen=True)
class Register(Generic[T]):
    v: T
    c: str


@dataclass(frozen=True)
class SongMeta:
    title: str
    artist: str
    duration_ms: int
    ext: str
    original_name: str
    extra: dict[str, Any] = field(default_factory=dict, compare=True)
    """Unknown fields from newer app versions, preserved as-is."""


# --- expressions --------------------------------------------------------------


@dataclass(frozen=True)
class Ref:
    id: str


@dataclass(frozen=True)
class SetOp:
    op: str
    args: tuple["Expr", ...]


Expr = Union[Ref, SetOp]


def expr_refs(expr: Expr) -> list[str]:
    """All playlist ids referenced by an expression, in order of appearance."""
    if isinstance(expr, Ref):
        return [expr.id]
    out: list[str] = []
    for arg in expr.args:
        out.extend(expr_refs(arg))
    return out


# --- records ------------------------------------------------------------------


@dataclass
class SongRecord:
    meta: Register[SongMeta] | None = None
    marked: Register[bool] | None = None
    unmarked_at: str | None = None
    title: Register[str] | None = None
    """A title chosen in the app (song.rename); overrides meta.title."""


@dataclass
class Member:
    in_: Register[bool] | None = None
    pos: Register[str] | None = None


@dataclass
class PlaylistRecord:
    kind: str | None = None
    created_at: str | None = None
    name: Register[str] | None = None
    deleted: Register[bool] | None = None
    expr: Register[Expr | None] | None = None
    members: dict[str, Member] = field(default_factory=dict)


@dataclass
class LibraryState:
    songs: dict[str, SongRecord] = field(default_factory=dict)
    playlists: dict[str, PlaylistRecord] = field(default_factory=dict)


# --- operations ---------------------------------------------------------------


@dataclass(frozen=True)
class SongMark:
    c: str
    song: str
    meta: SongMeta
    t = "song.mark"


@dataclass(frozen=True)
class SongUnmark:
    c: str
    song: str
    t = "song.unmark"


@dataclass(frozen=True)
class SongRename:
    c: str
    song: str
    title: str
    t = "song.rename"


@dataclass(frozen=True)
class PlaylistCreate:
    c: str
    pl: str
    kind: str
    name: str
    expr: Expr | None = None
    t = "playlist.create"


@dataclass(frozen=True)
class PlaylistRename:
    c: str
    pl: str
    name: str
    t = "playlist.rename"


@dataclass(frozen=True)
class PlaylistDelete:
    c: str
    pl: str
    t = "playlist.delete"


@dataclass(frozen=True)
class PlaylistSetExpression:
    c: str
    pl: str
    expr: Expr
    t = "playlist.setExpression"


@dataclass(frozen=True)
class PlaylistAddSong:
    c: str
    pl: str
    song: str
    pos: str
    t = "playlist.addSong"


@dataclass(frozen=True)
class PlaylistRemoveSong:
    c: str
    pl: str
    song: str
    t = "playlist.removeSong"


@dataclass(frozen=True)
class PlaylistMoveSong:
    c: str
    pl: str
    song: str
    pos: str
    t = "playlist.moveSong"


Op = Union[
    SongMark,
    SongUnmark,
    SongRename,
    PlaylistCreate,
    PlaylistRename,
    PlaylistDelete,
    PlaylistSetExpression,
    PlaylistAddSong,
    PlaylistRemoveSong,
    PlaylistMoveSong,
]
