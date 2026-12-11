"""The effective library (SEMANTICS §3–4).

A `LibraryView` is computed eagerly from a state and never changes afterwards,
so it can be shared freely (UI, playback, HTTP handlers) while the state keeps
evolving.
"""

from __future__ import annotations

import dataclasses
from dataclasses import dataclass

from .ids import ALL
from .model import (
    DIFFERENCE,
    INTERSECTION,
    KIND_DYNAMIC,
    KIND_STATIC,
    SYMMETRIC_DIFFERENCE,
    UNION,
    Expr,
    LibraryState,
    Ref,
    SongMeta,
    expr_refs,
)
from .search import normalize


@dataclass(frozen=True)
class SongInfo:
    id: str
    meta: SongMeta | None
    marked: bool
    marked_at: str | None
    """Clock of the last mark/unmark."""


@dataclass(frozen=True)
class PlaylistInfo:
    id: str
    name: str
    kind: str
    expr: Expr | None
    """Dynamic playlists only."""
    members: tuple[tuple[str, str], ...]
    """Static playlists only: counted (songId, pos) pairs in playlist order."""
    created_at: str | None = None
    """Clock of its creation (names the device that created it)."""


@dataclass(frozen=True)
class Evaluation:
    songs: tuple[str, ...]
    broken: bool


_EMPTY_BROKEN = Evaluation((), True)


class LibraryView:
    def __init__(self, state: LibraryState) -> None:
        self.songs: dict[str, SongInfo] = {}
        for song_id, rec in state.songs.items():
            marked = rec.marked is not None and rec.marked.v is True
            meta = rec.meta.v if rec.meta else None
            if meta is not None and rec.title is not None:
                meta = dataclasses.replace(meta, title=rec.title.v)
            self.songs[song_id] = SongInfo(
                song_id,
                meta,
                marked,
                rec.marked.c if rec.marked else None,
            )

        marked_songs = [s for s in self.songs.values() if s.marked]
        # Newest marked first; ties by songId. Two-pass stable sort.
        marked_songs.sort(key=lambda s: s.id)
        marked_songs.sort(key=lambda s: s.marked_at or "", reverse=True)
        self.all_songs: tuple[str, ...] = tuple(s.id for s in marked_songs)

        self.playlists: dict[str, PlaylistInfo] = {}
        for pl_id, rec in state.playlists.items():
            if rec.kind is None or rec.name is None or rec.deleted is None or rec.deleted.v:
                continue
            members: tuple[tuple[str, str], ...] = ()
            if rec.kind == KIND_STATIC:
                counted = []
                for song_id, m in rec.members.items():
                    if m.in_ is None or not m.in_.v:
                        continue
                    song = state.songs.get(song_id)
                    if song is None or song.marked is None or not song.marked.v:
                        continue
                    if song.unmarked_at is not None and not m.in_.c > song.unmarked_at:
                        continue
                    counted.append((song_id, m.pos.v if m.pos else ""))
                counted.sort(key=lambda sp: (sp[1], sp[0]))
                members = tuple(counted)
            expr = rec.expr.v if (rec.kind == KIND_DYNAMIC and rec.expr) else None
            self.playlists[pl_id] = PlaylistInfo(
                pl_id, rec.name.v, rec.kind, expr, members, rec.created_at
            )

        self.playlist_order: tuple[str, ...] = tuple(
            sorted(self.playlists, key=lambda p: (normalize(self.playlists[p].name), p))
        )
        self._cyclic = self._find_cyclic()
        self._evaluations: dict[str, Evaluation] = {}
        for pl_id in self.playlist_order:
            self._evaluate_ref(pl_id)

    # --- queries -------------------------------------------------------------------

    def is_marked(self, song_id: str) -> bool:
        info = self.songs.get(song_id)
        return info is not None and info.marked

    def evaluate(self, ref: str) -> Evaluation:
        """Ordered songs of `all` or a playlist id. Unknown/deleted ids give an empty broken result."""
        if ref == ALL:
            return Evaluation(self.all_songs, False)
        return self._evaluations.get(ref, _EMPTY_BROKEN)

    def evaluate_expression(self, expr: Expr) -> Evaluation:
        """Evaluates an expression that is not saved as a playlist (playing a combination, SEMANTICS §4)."""
        return self._evaluate_expr(expr)

    def member_ids(self, pl_id: str) -> list[str]:
        info = self.playlists.get(pl_id)
        return [s for s, _ in info.members] if info else []

    def referrers(self, pl_id: str) -> list[str]:
        """Visible dynamic playlists (other than pl_id) whose expression refers to pl_id directly."""
        return [
            p
            for p in self.playlist_order
            if p != pl_id
            and self.playlists[p].expr is not None
            and pl_id in expr_refs(self.playlists[p].expr)  # type: ignore[arg-type]
        ]

    def reaches(self, start: str, target: str) -> bool:
        """True if `target` is reachable from dynamic playlist `start` through expressions."""
        seen: set[str] = set()
        stack = [start]
        while stack:
            p = stack.pop()
            if p == target:
                return True
            if p in seen:
                continue
            seen.add(p)
            info = self.playlists.get(p)
            if info is not None and info.expr is not None:
                stack.extend(expr_refs(info.expr))
        return False

    # --- evaluation --------------------------------------------------------------------

    def _dynamic_edges(self, pl_id: str) -> list[str]:
        info = self.playlists.get(pl_id)
        if info is None or info.expr is None:
            return []
        return [
            r
            for r in expr_refs(info.expr)
            if r in self.playlists and self.playlists[r].kind == KIND_DYNAMIC
        ]

    def _find_cyclic(self) -> frozenset[str]:
        """Dynamic playlists that can reach themselves."""
        cyclic = set()
        for pl_id, info in self.playlists.items():
            if info.kind != KIND_DYNAMIC:
                continue
            seen: set[str] = set()
            stack = list(self._dynamic_edges(pl_id))
            while stack:
                p = stack.pop()
                if p == pl_id:
                    cyclic.add(pl_id)
                    break
                if p not in seen:
                    seen.add(p)
                    stack.extend(self._dynamic_edges(p))
        return frozenset(cyclic)

    def _evaluate_ref(self, ref: str) -> Evaluation:
        if ref == ALL:
            return Evaluation(self.all_songs, False)
        cached = self._evaluations.get(ref)
        if cached is not None:
            return cached
        info = self.playlists.get(ref)
        if info is None:
            return _EMPTY_BROKEN
        if info.kind == KIND_STATIC:
            result = Evaluation(tuple(s for s, _ in info.members), False)
        elif ref in self._cyclic or info.expr is None:
            result = _EMPTY_BROKEN
        else:
            result = self._evaluate_expr(info.expr)
        self._evaluations[ref] = result
        return result

    def _evaluate_expr(self, expr: Expr) -> Evaluation:
        if isinstance(expr, Ref):
            return self._evaluate_ref(expr.id)
        if not expr.args:
            return _EMPTY_BROKEN
        args = [self._evaluate_expr(a) for a in expr.args]
        broken = any(a.broken for a in args)
        first = args[0].songs
        if expr.op == UNION:
            seen: set[str] = set()
            out: list[str] = []
            for a in args:
                for s in a.songs:
                    if s not in seen:
                        seen.add(s)
                        out.append(s)
            return Evaluation(tuple(out), broken)
        if expr.op == INTERSECTION:
            others = [set(a.songs) for a in args[1:]]
            return Evaluation(tuple(s for s in first if all(s in o for o in others)), broken)
        if expr.op == DIFFERENCE:
            removed = set().union(*(a.songs for a in args[1:]))
            return Evaluation(tuple(s for s in first if s not in removed), broken)
        if expr.op == SYMMETRIC_DIFFERENCE:
            acc = first
            for a in args[1:]:
                acc_set, b_set = set(acc), set(a.songs)
                acc = tuple(s for s in acc if s not in b_set) + tuple(
                    s for s in a.songs if s not in acc_set
                )
            return Evaluation(acc, broken)
        return _EMPTY_BROKEN
