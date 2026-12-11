"""The PC's data and library layers (FORMAT §7, SYNC §1, PLAN §5.6)."""

from __future__ import annotations

import asyncio
import io
import json
import os
from pathlib import Path

import pytest
from audio import add_cover, make_mp3
from PIL import Image

from setmusicplayer.core.commands import CommandError, CreateStaticPlaylist, MarkSong
from setmusicplayer.core.fingerprint import fingerprint_file
from setmusicplayer.core.model import (
    KIND_STATIC,
    LibraryState,
    PlaylistRecord,
    PlaylistRename,
    Register,
)
from setmusicplayer.core.rng import SplitMix64
from setmusicplayer.data.files import OutboxFile
from setmusicplayer.data.paths import AppPaths
from setmusicplayer.data.settings import Config, ConfigFile, Settings, SettingsFile
from setmusicplayer.data.tags import read_tags
from setmusicplayer.library.catalog import NEW_LIST, Catalog
from setmusicplayer.library.covers import CoverResult, Covers, embedded_picture
from setmusicplayer.library.file_index import FileIndex, FileOwner
from setmusicplayer.library.importer import ADDED, ALREADY, MARKED, NOT_AUDIO, Importer
from setmusicplayer.library.music_folder import MusicFolder, safe_file_name
from setmusicplayer.library.store import LibraryStore
from setmusicplayer.library.watcher import FolderWatcher


class Wall:
    def __init__(self) -> None:
        self.ms = 1_765_400_000_000

    def __call__(self) -> int:
        self.ms += 1
        return self.ms


class Env:
    def __init__(self, tmp: Path) -> None:
        self.paths = AppPaths(tmp / "app")
        self.music = tmp / "music"
        self.store = LibraryStore(self.paths, "PC", wall=Wall(), rng=SplitMix64(7))
        self.store.load()
        self.index = FileIndex(self.paths.file_index)
        self.watcher = FolderWatcher(MusicFolder(self.music), self.index)
        self.importer = Importer(self.watcher, self.store, self.paths.root / "tmp")

    def catalog(self) -> Catalog:
        return Catalog(self.store.view, self.index.entries)


@pytest.fixture
def env(tmp_path: Path) -> Env:
    return Env(tmp_path)


# --- data -----------------------------------------------------------------------------------------


def test_outbox_survives_a_torn_line_and_removes_from_the_front(tmp_path: Path):
    outbox = OutboxFile(tmp_path / "outbox.jsonl")
    ops = [PlaylistRename(f"1765400000000-000{i}-pc00000000", "p", f"n{i}") for i in range(3)]
    outbox.append(ops)
    with open(outbox.path, "a", encoding="utf-8") as f:
        f.write('{"t": "playlist.ren')  # crash in the middle of an append
    assert outbox.read_all() == ops
    outbox.remove_first(2)
    assert outbox.read_all() == ops[2:]


def test_settings_and_config_fill_in_defaults(tmp_path: Path):
    settings = SettingsFile(tmp_path / "settings.json")
    assert settings.load() == Settings()
    settings.path.write_text('{"format":1,"playMode":"bogus","lastTimerMinutes":45}')
    assert settings.load() == Settings(last_timer_minutes=45)
    assert settings.update(sync_enabled=True).sync_enabled
    assert SettingsFile(settings.path).load().sync_enabled

    config = ConfigFile(tmp_path / "config.json")
    loaded = config.load()
    assert loaded.port == 8765 and loaded.music_folder.endswith("SetMusicPlayer")
    assert json.loads(config.path.read_text())["musicFolder"] == loaded.music_folder
    config.save(Config(9000, "/x"))
    assert config.load() == Config(9000, "/x")


def test_tags_are_read_and_missing_tags_are_empty(tmp_path: Path):
    tagged = make_mp3(tmp_path / "a.mp3", 1, "Song", "Band")
    tags = read_tags(tagged)
    assert (tags.title, tags.artist) == ("Song", "Band")
    assert 900 < tags.duration_ms < 1200  # 40 frames × 26.1 ms
    assert read_tags(make_mp3(tmp_path / "b.mp3", 2)).title == ""
    (tmp_path / "c.mp3").write_bytes(b"not audio")
    assert read_tags(tmp_path / "c.mp3").duration_ms == 0


def test_safe_file_names():
    assert safe_file_name('AC/DC: "Hi"?', "mp3") == "AC_DC_ _Hi__.mp3"
    assert safe_file_name("  ", "mp3") == "song.mp3"


# --- scanning -------------------------------------------------------------------------------------


def test_scan_finds_audio_in_subfolders_and_keeps_fingerprints(env: Env, monkeypatch):
    make_mp3(env.music / "a.mp3", 1, "A", "X")
    make_mp3(env.music / "sub" / "b.mp3", 2)
    (env.music / "notes.txt").write_text("hi")
    assert asyncio.run(env.watcher.scan())
    entries = {Path(e.key).name: e for e in env.index.entries}
    assert set(entries) == {"a.mp3", "b.mp3"}
    assert entries["a.mp3"].title == "A" and entries["a.mp3"].owner is FileOwner.USER
    assert entries["b.mp3"].song_id == fingerprint_file(str(env.music / "sub" / "b.mp3"))

    import setmusicplayer.library.watcher as watcher

    calls = []
    monkeypatch.setattr(watcher, "_fingerprint", lambda key: calls.append(key))
    (env.music / "sub" / "b.mp3").unlink()
    asyncio.run(env.watcher.scan())
    assert calls == []  # unchanged files are not fingerprinted again
    assert [Path(e.key).name for e in env.index.entries] == ["a.mp3"]

    reloaded = FileIndex(env.paths.file_index)
    reloaded.load()
    assert reloaded.entries == env.index.entries


def test_an_unreachable_folder_keeps_the_index(env: Env, tmp_path: Path):
    make_mp3(env.music / "a.mp3", 1)
    asyncio.run(env.watcher.scan())
    blocker = tmp_path / "file"
    blocker.write_text("")
    env.watcher.folder = MusicFolder(blocker / "music")  # can't be created
    assert not asyncio.run(env.watcher.scan())
    assert not env.watcher.progress.folder_ok
    assert len(env.index.entries) == 1


# --- store ----------------------------------------------------------------------------------------


def test_store_persists_through_outbox_and_state(env: Env):
    env.store.execute(CreateStaticPlaylist("Gym"))
    assert len(env.store.pending_ops()) == 1
    again = LibraryStore(env.paths, "PC", wall=Wall())
    again.load()
    assert [p.name for p in again.view.playlists.values()] == ["Gym"]
    assert again.device_id == env.store.device_id
    with pytest.raises(CommandError):
        env.store.execute(CreateStaticPlaylist(" "))


def test_store_observes_remote_clocks(env: Env):
    future = "1999999999999-0005-phone00000"
    env.store.merge_remote([PlaylistRename(future, "p", "x")])
    assert env.store.clock_now() == "1999999999999-0005-" + env.store.device_id
    (op,) = env.store.execute(CreateStaticPlaylist("Later"))
    assert op.c > future


def test_edits_made_after_merging_a_snapshot_come_after_its_clocks(env: Env):
    ahead = "1800000000000-0000-otherdev00"
    snapshot = LibraryState()
    snapshot.playlists["pRemote"] = PlaylistRecord(
        kind=KIND_STATIC, created_at=ahead, name=Register("Gym", ahead)
    )
    env.store.merge_snapshot(snapshot)
    (op,) = env.store.execute(CreateStaticPlaylist("Run"))
    assert int(op.c.split("-")[0]) >= 1_800_000_000_000


def test_device_file_without_next_seq_loads(tmp_path: Path):
    paths = AppPaths(tmp_path)
    paths.device.parent.mkdir(parents=True, exist_ok=True)
    paths.device.write_text(
        json.dumps({"format": 1, "deviceId": "pc0000abcd", "name": "PC", "lastHlc": None})
    )
    store = LibraryStore(paths, "PC", wall=Wall())
    store.load()
    assert store.device_id == "pc0000abcd"
    store.execute(CreateStaticPlaylist("Gym"))
    store.flush()
    assert json.loads(paths.device.read_text())["lastHlc"]
    assert "nextSeq" not in json.loads(paths.device.read_text())


def test_store_notifies_listeners(env: Env):
    views, local = [], []
    env.store.on_view(lambda: views.append(1))
    env.store.on_local_change(lambda: local.append(1))
    env.store.execute(CreateStaticPlaylist("A"))
    env.store.merge_remote([PlaylistRename("1765400000000-0000-phone00000", "p", "x")])
    assert (len(views), len(local)) == (2, 1)


# --- catalog --------------------------------------------------------------------------------------


def test_catalog_lists_new_and_marked_songs(env: Env):
    make_mp3(env.music / "a.mp3", 1, "Alpha", "X")
    make_mp3(env.music / "b.mp3", 2)
    asyncio.run(env.watcher.scan())
    cat = env.catalog()
    assert {s.title for s in cat.new_songs} == {"Alpha", "b"}
    alpha = next(s for s in cat.new_songs if s.title == "Alpha")
    env.store.execute(MarkSong(alpha.id, cat.candidate_meta(alpha.id)))
    cat = env.catalog()
    assert [s.title for s in cat.all_songs] == ["Alpha"]
    assert [s.title for s in cat.new_songs] == ["b"]
    assert cat.playable("all") == [alpha.id]
    assert cat.playable(NEW_LIST) == [cat.new_songs[0].id]
    assert cat.local_file(alpha.id) == str((env.music / "a.mp3").resolve())


# --- importer -------------------------------------------------------------------------------------


def _drop(env: Env, path: Path, name: str | None = None):
    with open(path, "rb") as f:
        return asyncio.run(env.importer.import_stream(name or path.name, f))


def test_dropping_a_new_file_copies_it_into_the_music_folder_and_marks_it(env: Env, tmp_path: Path):
    source = make_mp3(tmp_path / "elsewhere" / "Song.mp3", 1, "Song", "Band")
    result = _drop(env, source)
    assert result.status == ADDED
    copy = env.music / "Song.mp3"
    assert copy.read_bytes() == source.read_bytes()
    (entry,) = env.index.entries
    assert entry.owner is FileOwner.APP and entry.song_id == result.song_id
    meta = env.store.view.songs[result.song_id].meta
    assert (meta.title, meta.artist, meta.ext, meta.original_name) == (
        "Song",
        "Band",
        "mp3",
        "Song.mp3",
    )
    assert not list((env.paths.root / "tmp").iterdir())

    # A later scan keeps it as the app's copy.
    asyncio.run(env.watcher.scan())
    assert env.index.entries[0].owner is FileOwner.APP
    # The same audio again, even with other tags: nothing is stored twice.
    retagged = make_mp3(tmp_path / "other" / "Song.mp3", 1, "Other title")
    assert _drop(env, retagged).status == ALREADY
    assert sorted(p.name for p in env.music.iterdir()) == ["Song.mp3"]


def test_dropping_audio_already_in_the_folder_only_marks_it(env: Env, tmp_path: Path):
    make_mp3(env.music / "mine.mp3", 3, "Mine")
    asyncio.run(env.watcher.scan())
    result = _drop(env, make_mp3(tmp_path / "copy.mp3", 3, "Copy"))
    assert result.status == MARKED
    assert sorted(p.name for p in env.music.iterdir()) == ["mine.mp3"]
    assert env.store.view.is_marked(result.song_id)


def test_dropping_other_files_does_nothing(env: Env):
    result = asyncio.run(env.importer.import_stream("..\\notes.txt", io.BytesIO(b"x")))
    assert (result.name, result.status) == ("notes.txt", NOT_AUDIO)


def test_dropped_names_never_overwrite(env: Env, tmp_path: Path):
    make_mp3(env.music / "Song.mp3", 1)
    asyncio.run(env.watcher.scan())
    result = _drop(env, make_mp3(tmp_path / "Song.mp3", 2))
    assert result.status == ADDED
    assert sorted(p.name for p in env.music.iterdir()) == ["Song (1).mp3", "Song.mp3"]


def test_the_front_cover_is_preferred_and_a_newer_file_is_read_again(tmp_path: Path):
    song = add_cover(make_mp3(tmp_path / "a.mp3", 1), (50, 50), kind=4, color="blue")
    add_cover(song, (40, 30), kind=3, color="green")
    with Image.open(io.BytesIO(embedded_picture(str(song)))) as img:
        assert img.size == (40, 30)
    covers = Covers(tmp_path / "covers")
    plain = make_mp3(tmp_path / "b.mp3", 2)
    assert covers.produce("b", str(plain)) is CoverResult.NONE
    os.utime(covers.path("b"), (1, 1))  # the cache is older than the file...
    add_cover(plain, (20, 20))  # ...whose tags were edited
    assert covers.produce("b", str(plain)) is CoverResult.COVER
    assert covers.produce("c", None) is CoverResult.UNKNOWN
