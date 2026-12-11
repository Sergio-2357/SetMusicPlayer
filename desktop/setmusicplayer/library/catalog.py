"""Everything the page lists, derived from one library view and the file index.
Immutable; rebuilt whenever either changes."""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass

from ..core import plays
from ..core.candidates import extension, title_from_file_name
from ..core.ids import ALL
from ..core.model import Expr, SongMeta
from ..core.search import normalize, song_text
from ..core.view import LibraryView
from .file_index import FileEntry, FileOwner

NEW_LIST = "new"
"""List id for playing the New files (not a playlist: never stored or synced)."""


@dataclass(frozen=True)
class SongItem:
    id: str
    title: str
    artist: str
    duration_ms: int
    is_new: bool
    """True for unmarked candidates (the New list)."""
    has_file: bool
    """False while a song marked elsewhere isn't on this PC yet."""
    search_text: str


@dataclass(frozen=True)
class PlaylistItem:
    id: str
    name: str
    kind: str
    song_count: int
    broken: bool
    search_text: str


class Catalog:
    def __init__(
        self,
        view: LibraryView,
        files: list[FileEntry],
        song_weights: Mapping[str, float] | None = None,
        size_root: float = plays.DEFAULT_SIZE_ROOT,
    ) -> None:
        """`song_weights`: songId → listen weight (SEMANTICS §15; none = never played);
        `size_root`: the playlist order's setting (a total is divided by the k-th root
        of the playlist's number of songs)."""
        self.view = view
        local: dict[str, str] = {}
        mtimes: dict[str, int] = {}
        for f in sorted(files, key=lambda e: 0 if e.owner is FileOwner.USER else 1):
            if f.song_id is not None and f.song_id not in local:
                local[f.song_id] = f.key
                mtimes[f.song_id] = f.mtime
        self._local_files = local
        self._file_mtimes = mtimes

        self.all_songs: list[SongItem] = []
        for song_id in view.all_songs:
            meta = view.songs[song_id].meta
            if meta is None:
                continue
            self.all_songs.append(
                SongItem(
                    song_id,
                    meta.title,
                    meta.artist,
                    meta.duration_ms,
                    False,
                    song_id in local,
                    song_text(meta.title, meta.artist, meta.original_name),
                )
            )

        newest: dict[str, FileEntry] = {}
        for f in sorted(files, key=lambda e: e.added_at, reverse=True):
            if f.song_id is None or view.is_marked(f.song_id):
                continue
            newest.setdefault(f.song_id, f)
        self._candidate_files = newest
        self.new_songs: list[SongItem] = [
            SongItem(
                song_id,
                f.title or title_from_file_name(f.name),
                f.artist,
                f.duration_ms,
                True,
                True,
                song_text(f.title, f.artist, f.name),
            )
            for song_id, f in newest.items()
        ]
        self._songs_by_id = {s.id: s for s in self.all_songs + self.new_songs}

        # Most listened first, then by name (SEMANTICS §15).
        self.playlists: list[PlaylistItem] = []
        order = plays.rank(
            view.playlist_order, lambda p: view.evaluate(p).songs, song_weights or {}, size_root
        )
        for pl_id in order:
            info = view.playlists[pl_id]
            ev = view.evaluate(pl_id)
            self.playlists.append(
                PlaylistItem(
                    pl_id, info.name, info.kind, len(ev.songs), ev.broken, normalize(info.name)
                )
            )

    def song(self, song_id: str) -> SongItem | None:
        return self._songs_by_id.get(song_id)

    def local_file(self, song_id: str) -> str | None:
        """The file to play a song from (the user's own copy first), or None."""
        return self._local_files.get(song_id)

    def file_version(self, song_id: str) -> int | None:
        """When the song's local file last changed (seconds), or None without one.
        It names the cover's version, so an edited file's cover is fetched again."""
        return self._file_mtimes.get(song_id)

    def playlist_songs(self, list_id: str) -> list[SongItem]:
        """Songs of a playlist, of All songs (`all`) or of the New list (`new`)."""
        if list_id == NEW_LIST:
            return list(self.new_songs)
        if list_id == ALL:
            return list(self.all_songs)
        return [s for s in map(self._songs_by_id.get, self.view.evaluate(list_id).songs) if s]

    def playable(self, list_id: str) -> list[str]:
        """What to play: the list's songs that have a file on this PC (SEMANTICS §7)."""
        return [s.id for s in self.playlist_songs(list_id) if s.id in self._local_files]

    def playable_expression(self, expr: Expr) -> list[str]:
        """What to play for a combination that isn't saved (SEMANTICS §4): its
        songs that have a file on this PC."""
        songs = self.view.evaluate_expression(expr).songs
        return [s for s in songs if s in self._local_files]

    def candidate_meta(self, song_id: str) -> SongMeta | None:
        """Metadata to mark a candidate with (FORMAT §4)."""
        f = self._candidate_files.get(song_id)
        if f is None:
            return None
        return SongMeta(
            title=f.title or title_from_file_name(f.name),
            artist=f.artist,
            duration_ms=f.duration_ms,
            ext=extension(f.name),
            original_name=f.name,
        )
