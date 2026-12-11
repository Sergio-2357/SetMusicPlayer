"""Name clashes between devices (SEMANTICS §12); mirrors Kotlin `Conflicts`.

Playlists with the same name, or different recordings with the same title and
artist, that come from two devices are numbered ("Gym 1", "Gym 2"). Nothing is
deleted or merged. The result depends only on the library, so every device
proposes the same names and the renames converge.
"""

from __future__ import annotations

from .clock import parse_hlc
from .commands import Command, RenamePlaylist, RenameSong
from .view import LibraryView


def _key(text: str) -> str:
    return text.strip().lower()


def _device(hlc: str | None) -> str | None:
    if hlc is None:
        return None
    try:
        return parse_hlc(hlc)[2]
    except ValueError:
        return None


def resolve(view: LibraryView) -> list[Command]:
    return _playlists(view) + _songs(view)


def _playlists(view: LibraryView) -> list[Command]:
    everything = list(view.playlists.values())
    taken = {_key(p.name) for p in everything}
    groups: dict[str, list] = {}
    for p in everything:
        groups.setdefault(_key(p.name), []).append(p)
    out: list[Command] = []
    for k in sorted(groups):
        group = groups[k]
        if len(group) < 2 or len({d for d in (_device(p.created_at) for p in group) if d}) < 2:
            continue
        n = 1
        for p in sorted(group, key=lambda p: (p.created_at or "", p.id)):
            while True:
                name = f"{p.name.strip()} {n}"
                n += 1
                if _key(name) not in taken:
                    taken.add(_key(name))
                    break
            out.append(RenamePlaylist(p.id, name))
    return out


def _songs(view: LibraryView) -> list[Command]:
    marked = [view.songs[i] for i in view.all_songs if view.songs[i].meta is not None]

    def song_key(title: str, artist: str) -> str:
        return _key(title) + "\0" + _key(artist)

    taken = {song_key(s.meta.title, s.meta.artist) for s in marked}
    groups: dict[str, list] = {}
    for s in marked:
        groups.setdefault(song_key(s.meta.title, s.meta.artist), []).append(s)
    out: list[Command] = []
    for k in sorted(groups):
        group = groups[k]
        if len(group) < 2 or len({d for d in (_device(s.marked_at) for s in group) if d}) < 2:
            continue
        artist = group[0].meta.artist
        n = 1
        for s in sorted(group, key=lambda s: (s.marked_at or "", s.id)):
            while True:
                title = f"{s.meta.title.strip()} {n}"
                n += 1
                if song_key(title, artist) not in taken:
                    taken.add(song_key(title, artist))
                    break
            out.append(RenameSong(s.id, title))
    return out
