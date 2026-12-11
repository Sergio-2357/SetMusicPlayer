"""The sync engine and the audio step. A port of Android's `SyncEngineTest.kt`
and `AudioSyncTest.kt`, plus the format-version rule (SYNC §7)."""

from __future__ import annotations

import asyncio
import io
from pathlib import Path

import pytest
from audio import make_mp3
from fake_drive import FakeDrive

from setmusicplayer.core.commands import (
    CreateStaticPlaylist,
    MarkSong,
    RenamePlaylist,
    UnmarkSong,
)
from setmusicplayer.core.fingerprint import fingerprint_file
from setmusicplayer.core.model import SongMeta
from setmusicplayer.core.rng import SplitMix64
from setmusicplayer.data.paths import AppPaths
from setmusicplayer.library.file_index import FileIndex, FileOwner
from setmusicplayer.library.music_folder import MusicFolder
from setmusicplayer.library.store import LibraryStore
from setmusicplayer.library.watcher import FolderWatcher
from setmusicplayer.sync.audio import AudioSync, file_name
from setmusicplayer.sync.drive import DriveError
from setmusicplayer.sync.engine import (
    FORMAT_FILE,
    KEEP_OPS_MS,
    ROOT,
    SNAPSHOT_EVERY,
    SyncEngine,
    SyncOutcome,
)
from setmusicplayer.sync.state import SyncStateFile


class Clock:
    def __init__(self) -> None:
        self.ms = 1_700_000_000_000

    def __call__(self) -> int:
        return self.ms


class Device:
    def __init__(
        self,
        tmp: Path,
        drive: FakeDrive,
        clock: Clock,
        name: str,
        seed: int,
        snapshot_every: int = SNAPSHOT_EVERY,
        with_audio: bool = False,
    ) -> None:
        self.dir = tmp / name
        paths = AppPaths(self.dir)
        self.store = LibraryStore(paths, name, wall=clock, rng=SplitMix64(seed))
        self.store.load()
        self.state_file = SyncStateFile(paths.sync)
        self.music = self.dir / "music"
        self.index = FileIndex(paths.file_index)
        self.watcher = FolderWatcher(MusicFolder(self.music), self.index)
        self.scanned = True
        audio = None
        if with_audio:

            async def barrier() -> bool:
                await self.watcher.scan()
                return self.scanned

            audio = AudioSync(
                drive,
                lambda: self.store.view,
                self.index,
                self.watcher.folder,
                barrier,
                self.watcher.lock,
            )
        self.engine = SyncEngine(
            drive,
            self.store,
            self.state_file,
            name,
            "pc",
            audio,
            now=clock,
            snapshot_every=snapshot_every,
        )

    def sync(self) -> None:
        assert asyncio.run(self.engine.sync()) is SyncOutcome.DONE

    def run(self, command) -> None:
        self.store.execute(command)

    def names(self) -> list[str]:
        return sorted(p.name for p in self.store.view.playlists.values())

    def id_of(self, name: str) -> str:
        return next(p.id for p in self.store.view.playlists.values() if p.name == name)


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def drive(clock: Clock) -> FakeDrive:
    return FakeDrive(clock)


@pytest.fixture
def device(tmp_path: Path, drive: FakeDrive, clock: Clock):
    def make(name: str, seed: int, **kw) -> Device:
        return Device(tmp_path, drive, clock, name, seed, **kw)

    return make


# --- SyncEngineTest -------------------------------------------------------------------------------


def test_edits_travel_both_ways_and_the_outbox_empties(device, drive: FakeDrive):
    phone, pc = device("phone", 1), device("pc", 2)
    phone.run(CreateStaticPlaylist("Gym"))
    phone.sync()
    assert phone.store.pending_ops() == []

    pc.sync()  # bootstrap: finds the folders and the phone's ops
    assert pc.names() == ["Gym"]

    pc.run(RenamePlaylist(pc.id_of("Gym"), "Gym 2"))
    pc.run(CreateStaticPlaylist("Chill"))
    pc.sync()
    phone.sync()  # pull through the change feed (several pages)
    assert phone.names() == ["Chill", "Gym 2"]
    assert sum(1 for e in drive.entries.values() if e.file.name == ROOT) == 1


def test_same_named_playlists_from_two_devices_are_numbered_none_deleted(device):
    phone, pc = device("phone", 1), device("pc", 2)
    phone.run(CreateStaticPlaylist("Gym"))
    pc.run(CreateStaticPlaylist("Gym"))
    phone.sync()
    pc.sync()  # sees both, renames, and (next round) pushes the renames
    pc.sync()
    phone.sync()
    assert phone.names() == ["Gym 1", "Gym 2"]
    assert pc.names() == ["Gym 1", "Gym 2"]


def test_a_lost_upload_answer_only_causes_a_harmless_duplicate(device, drive: FakeDrive):
    phone, pc = device("phone", 1), device("pc", 2)
    phone.sync()
    phone.run(CreateStaticPlaylist("Gym"))
    drive.fail_next = "create_json"
    drive.after_work = True  # the file is written, but the phone hears an error
    with pytest.raises(DriveError):
        phone.sync()
    assert len(phone.store.pending_ops()) == 1
    phone.sync()  # uploads the same ops again under a new seq
    assert phone.store.pending_ops() == []
    pc.sync()
    assert pc.names() == ["Gym"]
    assert len(drive.files(drive.folder_id("ops"))) == 2


def test_compaction_keeps_late_devices_complete(device, drive: FakeDrive, clock: Clock):
    phone = device("phone", 1, snapshot_every=2)
    for name in ("A", "B", "C"):
        phone.run(CreateStaticPlaylist(name))
        phone.sync()
    clock.ms += KEEP_OPS_MS + 1
    phone.run(CreateStaticPlaylist("D"))
    phone.sync()  # snapshot covers 4 batches; the three old ones are deleted
    assert len(drive.files(drive.folder_id("ops"))) == 1

    late = device("tablet", 3)
    late.sync()
    assert late.names() == ["A", "B", "C", "D"]


def test_sync_state_survives_a_restart(device, drive: FakeDrive):
    phone = device("phone", 1)
    phone.sync()
    assert phone.state_file.load().bootstrapped
    count = len(drive.entries)
    phone.sync()  # no second bootstrap: nothing new is created
    assert len(drive.entries) == count


def test_a_newer_format_stops_syncing_and_writes_nothing(device, drive: FakeDrive):
    root = asyncio.run(drive.create_folder(None, ROOT))
    drive.put(root.id, FORMAT_FILE, '{"format": 2}')
    pc = device("pc", 2)
    pc.run(CreateStaticPlaylist("Gym"))
    assert asyncio.run(pc.engine.sync()) is SyncOutcome.NEEDS_APP_UPDATE
    assert len(pc.store.pending_ops()) == 1
    assert not any(
        e.file.name.endswith(".json") and e.file.name != FORMAT_FILE for e in drive.entries.values()
    )


def test_a_newer_batch_stops_syncing(device, drive: FakeDrive):
    phone, pc = device("phone", 1), device("pc", 2)
    phone.sync()
    pc.sync()
    drive.put(drive.folder_id("ops"), "phone00000-00000001.json", '{"format": 2}')
    assert asyncio.run(pc.engine.sync()) is SyncOutcome.NEEDS_APP_UPDATE


def test_the_device_file_names_the_pc(device, drive: FakeDrive):
    pc = device("pc", 2)
    pc.sync()
    (dev,) = drive.files(drive.folder_id("devices"))
    assert dev.name == f"{pc.store.device_id}.json"
    assert '"platform":"pc"' in drive.text(dev.id)


# --- AudioSyncTest --------------------------------------------------------------------------------


META = SongMeta("Paper Planes", "Northbound", 180_000, "mp3", "paper.mp3")


def _songs_on_drive(drive: FakeDrive):
    return [e for e in drive.entries.values() if e.file.song_id is not None]


def test_a_marked_song_uploads_once_downloads_elsewhere_and_unmarking_cleans_up(device, drive):
    phone = device("phone", 1, with_audio=True)
    user_file = make_mp3(phone.music / "paper.mp3", 5, "Paper Planes", "Northbound")
    song = fingerprint_file(str(user_file))
    asyncio.run(phone.watcher.scan())
    phone.run(MarkSong(song, META))
    phone.sync()
    (on_drive,) = _songs_on_drive(drive)
    assert on_drive.file.name == f"{song}.mp3"

    pc = device("pc", 2, with_audio=True)
    pc.scanned = False
    pc.sync()
    assert not pc.music.exists() or not any(pc.music.iterdir()), "no download before the barrier"
    pc.scanned = True
    pc.sync()
    (copy,) = pc.index.entries
    assert copy.owner is FileOwner.APP and copy.song_id == song
    assert Path(copy.key).name == "Northbound - Paper Planes.mp3"
    assert Path(copy.key).read_bytes() == user_file.read_bytes()
    assert not [p for p in pc.music.iterdir() if p.name.startswith(".")], "no partial file left"
    phone.sync()
    assert len(_songs_on_drive(drive)) == 1, "still uploaded only once"

    pc.sync()  # a later scan keeps the download as the app's copy
    assert pc.index.entries[0].owner is FileOwner.APP

    phone.run(UnmarkSong(song))
    phone.sync()
    assert _songs_on_drive(drive) == []
    assert user_file.exists(), "the user's own file is kept"
    pc.sync()
    assert not any(pc.music.iterdir()), "the downloaded copy is removed"
    assert pc.index.entries == []


def test_an_old_copy_on_this_pc_is_reused_instead_of_downloaded(device, drive):
    phone = device("phone", 1, with_audio=True)
    song = fingerprint_file(str(make_mp3(phone.music / "paper.mp3", 5)))
    asyncio.run(phone.watcher.scan())
    phone.run(MarkSong(song, META))
    phone.sync()

    pc = device("pc", 2, with_audio=True)
    make_mp3(pc.music / "old" / "same audio.mp3", 5, "Other tags")  # never marked on the PC
    pc.sync()
    assert len(list(pc.music.rglob("*.mp3"))) == 1
    (entry,) = pc.index.entries
    assert entry.owner is FileOwner.USER


def test_duplicate_uploads_keep_the_oldest(device, drive, clock):
    phone, pc = device("phone", 1, with_audio=True), device("pc", 2, with_audio=True)
    song = fingerprint_file(str(make_mp3(phone.music / "a.mp3", 5)))
    make_mp3(pc.music / "a.mp3", 5)
    for d in (phone, pc):
        asyncio.run(d.watcher.scan())
        d.run(MarkSong(song, META))
    phone.sync()  # bootstraps and uploads
    clock.ms += 1000
    pc.sync()  # bootstraps (sees the phone's copy), so it doesn't upload
    assert len(_songs_on_drive(drive)) == 1
    # Both upload at once: each sees the other's file only later in the feed.
    phone2 = device("phone2", 3, with_audio=True)
    phone2.sync()
    first = _songs_on_drive(drive)[0].file.id
    asyncio.run(
        drive.upload(
            drive.folder_id("songs"), f"{song}.mp3", "audio/mpeg", song, 1, lambda: io.BytesIO(b"x")
        )
    )
    phone2.sync()
    assert [e.file.id for e in _songs_on_drive(drive)] == [first]


def test_downloaded_file_names_are_safe():
    assert file_name(SongMeta("A/B", "", 1, "mp3", "x.mp3")) == "A_B.mp3"
    assert file_name(SongMeta("", "", 1, "flac", "orig.name.flac")) == "orig.name.flac"
