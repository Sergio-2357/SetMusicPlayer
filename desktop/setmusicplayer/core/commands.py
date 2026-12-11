"""Commands: validated user intents that produce ops (SEMANTICS §6).

Commands are the only way new ops are created. Each command reads the current
`LibraryView` and returns a list of ops (possibly empty) or raises
`CommandError`.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Union

from .clock import HlcClock
from .codec import FormatError, decode_expr, decode_meta
from .ids import ALL, new_playlist_id
from .model import (
    KIND_DYNAMIC,
    KIND_STATIC,
    SET_OPERATORS,
    Expr,
    Op,
    PlaylistAddSong,
    PlaylistCreate,
    PlaylistDelete,
    PlaylistMoveSong,
    PlaylistRemoveSong,
    PlaylistRename,
    PlaylistSetExpression,
    Ref,
    SongMark,
    SongMeta,
    SongRename,
    SongUnmark,
    expr_refs,
)
from .positions import key_between
from .rng import RandomSource
from .view import LibraryView


class CommandError(Exception):
    """Error codes are part of the spec (SEMANTICS §6) and shared with Kotlin."""

    def __init__(self, code: str, **detail: Any) -> None:
        super().__init__(code)
        self.code = code
        self.detail = detail

    def to_json(self) -> dict[str, Any]:
        out: dict[str, Any] = {"error": self.code}
        if self.detail:
            out["detail"] = self.detail
        return out


# --- command types ---------------------------------------------------------------------------


@dataclass(frozen=True)
class MarkSong:
    song: str
    meta: SongMeta


@dataclass(frozen=True)
class UnmarkSong:
    song: str


@dataclass(frozen=True)
class CreateStaticPlaylist:
    name: str


@dataclass(frozen=True)
class CreateDynamicPlaylist:
    name: str
    expr: Expr


@dataclass(frozen=True)
class SetExpression:
    playlist: str
    expr: Expr


@dataclass(frozen=True)
class RenamePlaylist:
    playlist: str
    name: str


@dataclass(frozen=True)
class RenameSong:
    song: str
    title: str


@dataclass(frozen=True)
class DeletePlaylist:
    playlist: str


@dataclass(frozen=True)
class MaterializePlaylist:
    """Turns a dynamic playlist into a normal one holding its songs right now."""

    playlist: str


@dataclass(frozen=True)
class SongToAdd:
    song: str
    meta: SongMeta | None = None
    """Needed only when the song was never marked before."""


@dataclass(frozen=True)
class AddSongs:
    playlist: str
    songs: tuple[SongToAdd, ...] = field(default_factory=tuple)


@dataclass(frozen=True)
class RemoveSong:
    playlist: str
    song: str


@dataclass(frozen=True)
class MoveSong:
    playlist: str
    song: str
    to_index: int
    """Index in the playlist after the song is taken out of it."""


Command = Union[
    MarkSong,
    UnmarkSong,
    CreateStaticPlaylist,
    CreateDynamicPlaylist,
    SetExpression,
    RenamePlaylist,
    RenameSong,
    DeletePlaylist,
    MaterializePlaylist,
    AddSongs,
    RemoveSong,
    MoveSong,
]


# --- execution ---------------------------------------------------------------------------------


class Commands:
    def __init__(self, clock: HlcClock, rng: RandomSource) -> None:
        self._clock = clock
        self._rng = rng

    def execute(self, view: LibraryView, cmd: Command) -> list[Op]:
        handler = getattr(self, "_" + type(cmd).__name__)
        return handler(view, cmd)

    # songs

    def _MarkSong(self, view: LibraryView, cmd: MarkSong) -> list[Op]:
        if view.is_marked(cmd.song):
            raise CommandError("already_marked", song=cmd.song)
        return [SongMark(self._clock.now(), cmd.song, cmd.meta)]

    def _UnmarkSong(self, view: LibraryView, cmd: UnmarkSong) -> list[Op]:
        if not view.is_marked(cmd.song):
            raise CommandError("not_marked", song=cmd.song)
        return [SongUnmark(self._clock.now(), cmd.song)]

    # playlists

    def _CreateStaticPlaylist(self, view: LibraryView, cmd: CreateStaticPlaylist) -> list[Op]:
        name = _clean_name(cmd.name)
        return [PlaylistCreate(self._clock.now(), new_playlist_id(self._rng), KIND_STATIC, name)]

    def _CreateDynamicPlaylist(self, view: LibraryView, cmd: CreateDynamicPlaylist) -> list[Op]:
        name = _clean_name(cmd.name)
        validate_expression(view, cmd.expr, None)
        return [
            PlaylistCreate(
                self._clock.now(), new_playlist_id(self._rng), KIND_DYNAMIC, name, cmd.expr
            )
        ]

    def _SetExpression(self, view: LibraryView, cmd: SetExpression) -> list[Op]:
        _require(view, cmd.playlist, KIND_DYNAMIC)
        validate_expression(view, cmd.expr, cmd.playlist)
        return [PlaylistSetExpression(self._clock.now(), cmd.playlist, cmd.expr)]

    def _RenamePlaylist(self, view: LibraryView, cmd: RenamePlaylist) -> list[Op]:
        _require(view, cmd.playlist, None)
        return [PlaylistRename(self._clock.now(), cmd.playlist, _clean_name(cmd.name))]

    def _RenameSong(self, view: LibraryView, cmd: RenameSong) -> list[Op]:
        info = view.songs.get(cmd.song)
        if info is None or info.meta is None:
            raise CommandError("unknown_song", song=cmd.song)
        return [SongRename(self._clock.now(), cmd.song, _clean_name(cmd.title))]

    def _DeletePlaylist(self, view: LibraryView, cmd: DeletePlaylist) -> list[Op]:
        _require(view, cmd.playlist, None)
        users = view.referrers(cmd.playlist)
        if users:
            raise CommandError("in_use", playlists=users)
        return [PlaylistDelete(self._clock.now(), cmd.playlist)]

    def _MaterializePlaylist(self, view: LibraryView, cmd: MaterializePlaylist) -> list[Op]:
        info = _require(view, cmd.playlist, KIND_DYNAMIC)
        users = view.referrers(cmd.playlist)
        if users:
            raise CommandError("in_use", playlists=users)
        new_id = new_playlist_id(self._rng)
        ops: list[Op] = [PlaylistCreate(self._clock.now(), new_id, KIND_STATIC, info.name)]
        last: str | None = None
        for song in view.evaluate(cmd.playlist).songs:
            last = key_between(last, None)
            ops.append(PlaylistAddSong(self._clock.now(), new_id, song, last))
        ops.append(PlaylistDelete(self._clock.now(), cmd.playlist))
        return ops

    # membership

    def _AddSongs(self, view: LibraryView, cmd: AddSongs) -> list[Op]:
        info = _require(view, cmd.playlist, KIND_STATIC)
        present = {s for s, _ in info.members}
        last = info.members[-1][1] if info.members else None
        ops: list[Op] = []
        for item in cmd.songs:
            if item.song in present:
                continue
            present.add(item.song)
            if not view.is_marked(item.song):
                known = view.songs.get(item.song)
                meta = item.meta or (known.meta if known else None)
                if meta is None:
                    raise CommandError("unknown_song", song=item.song)
                ops.append(SongMark(self._clock.now(), item.song, meta))
            last = key_between(last, None)
            ops.append(PlaylistAddSong(self._clock.now(), cmd.playlist, item.song, last))
        return ops

    def _RemoveSong(self, view: LibraryView, cmd: RemoveSong) -> list[Op]:
        info = _require(view, cmd.playlist, KIND_STATIC)
        if cmd.song not in {s for s, _ in info.members}:
            raise CommandError("not_member", playlist=cmd.playlist, song=cmd.song)
        return [PlaylistRemoveSong(self._clock.now(), cmd.playlist, cmd.song)]

    def _MoveSong(self, view: LibraryView, cmd: MoveSong) -> list[Op]:
        info = _require(view, cmd.playlist, KIND_STATIC)
        ids = [s for s, _ in info.members]
        if cmd.song not in ids:
            raise CommandError("not_member", playlist=cmd.playlist, song=cmd.song)
        current = ids.index(cmd.song)
        others = [m for m in info.members if m[0] != cmd.song]
        index = max(0, min(cmd.to_index, len(others)))
        if index == current:
            return []
        a = others[index - 1][1] if index > 0 else None
        b = others[index][1] if index < len(others) else None
        if a is not None and b is not None and a >= b:
            # Equal keys (concurrent inserts): use the next strictly greater key.
            b = next((pos for _, pos in others[index:] if pos > a), None)
        return [PlaylistMoveSong(self._clock.now(), cmd.playlist, cmd.song, key_between(a, b))]


# --- validation ------------------------------------------------------------------------------------


def _clean_name(name: str) -> str:
    cleaned = name.strip()
    if not cleaned:
        raise CommandError("blank_name")
    return cleaned


def _require(view: LibraryView, pl_id: str, kind: str | None):
    info = view.playlists.get(pl_id)
    if info is None:
        raise CommandError("not_found", playlist=pl_id)
    if kind is not None and info.kind != kind:
        raise CommandError("not_" + kind, playlist=pl_id)
    return info


def validate_expression(view: LibraryView, expr: Expr, self_id: str | None) -> None:
    def walk(e: Expr) -> None:
        if isinstance(e, Ref):
            if e.id == ALL:
                return
            if e.id == self_id:
                raise CommandError("invalid_expression", reason="self_ref", ref=e.id)
            if e.id not in view.playlists:
                raise CommandError("invalid_expression", reason="unknown_ref", ref=e.id)
            return
        if e.op not in SET_OPERATORS:
            raise CommandError("invalid_expression", reason="unknown_operator", op=e.op)
        if len(e.args) < 2:
            raise CommandError("invalid_expression", reason="too_few_args", op=e.op)
        for a in e.args:
            walk(a)

    walk(expr)
    if self_id is not None:
        for ref in expr_refs(expr):
            if ref != ALL and view.reaches(ref, self_id):
                raise CommandError("invalid_expression", reason="cycle", ref=ref)


# --- JSON form (used by tests and the PC HTTP API) ------------------------------------------------


def decode_command(obj: dict[str, Any]) -> Command:
    try:
        t = obj["type"]
        if t == "markSong":
            return MarkSong(obj["song"], decode_meta(obj["meta"]))
        if t == "unmarkSong":
            return UnmarkSong(obj["song"])
        if t == "createStaticPlaylist":
            return CreateStaticPlaylist(obj["name"])
        if t == "createDynamicPlaylist":
            return CreateDynamicPlaylist(obj["name"], decode_expr(obj["expr"]))
        if t == "setExpression":
            return SetExpression(obj["playlist"], decode_expr(obj["expr"]))
        if t == "renamePlaylist":
            return RenamePlaylist(obj["playlist"], obj["name"])
        if t == "deletePlaylist":
            return DeletePlaylist(obj["playlist"])
        if t == "materializePlaylist":
            return MaterializePlaylist(obj["playlist"])
        if t == "addSongs":
            return AddSongs(
                obj["playlist"],
                tuple(
                    SongToAdd(s["song"], decode_meta(s["meta"]) if s.get("meta") else None)
                    for s in obj["songs"]
                ),
            )
        if t == "removeSong":
            return RemoveSong(obj["playlist"], obj["song"])
        if t == "moveSong":
            return MoveSong(obj["playlist"], obj["song"], int(obj["toIndex"]))
    except (KeyError, TypeError) as e:
        raise FormatError(f"malformed command: {e}") from e
    raise FormatError(f"unknown command type: {obj.get('type')!r}")
