from setmusicplayer.core.clock import format_hlc
from setmusicplayer.core.codec import decode_op, decode_state_file, encode_op, encode_state_file
from setmusicplayer.core.commands import RenamePlaylist, RenameSong
from setmusicplayer.core.conflicts import resolve
from setmusicplayer.core.merge import apply_ops
from setmusicplayer.core.model import LibraryState, PlaylistCreate, SongMark, SongMeta, SongRename
from setmusicplayer.core.view import LibraryView


def c(ms: int, device: str) -> str:
    return format_hlc(1_700_000_000_000 + ms, 0, device)


def meta(title: str, artist: str = "Band") -> SongMeta:
    return SongMeta(title, artist, 1000, "mp3", f"{title}.mp3")


def view(*ops) -> LibraryView:
    state = LibraryState()
    apply_ops(state, list(ops))
    return LibraryView(state)


def test_same_playlist_name_from_two_devices_numbers_both():
    v = view(
        PlaylistCreate(c(1, "phone00000"), "p1", "static", "Gym"),
        PlaylistCreate(c(2, "pc00000000"), "p2", "static", "gym "),
        PlaylistCreate(c(3, "pc00000000"), "p3", "static", "Gym 1"),
    )
    assert resolve(v) == [RenamePlaylist("p1", "Gym 2"), RenamePlaylist("p2", "gym 3")]


def test_duplicates_made_on_one_device_are_left_alone():
    v = view(
        PlaylistCreate(c(1, "phone00000"), "p1", "static", "Gym"),
        PlaylistCreate(c(2, "phone00000"), "p2", "static", "Gym"),
        SongMark(c(3, "phone00000"), "s1", meta("Intro")),
        SongMark(c(4, "phone00000"), "s2", meta("Intro")),
    )
    assert resolve(v) == []


def test_same_title_from_two_devices_numbers_both_songs():
    v = view(
        SongMark(c(1, "phone00000"), "s1", meta("Intro")),
        SongMark(c(2, "pc00000000"), "s2", meta("Intro")),
        SongMark(c(3, "pc00000000"), "s3", meta("Intro", artist="Other band")),
    )
    assert resolve(v) == [RenameSong("s1", "Intro 1"), RenameSong("s2", "Intro 2")]


def test_rename_round_trips_through_the_file_format():
    op = SongRename(c(1, "phone00000"), "s1", "Intro 1")
    assert decode_op(encode_op(op)) == op
    state = LibraryState()
    apply_ops(state, [SongMark(c(0, "pc00000000"), "s1", meta("Intro")), op])
    back = decode_state_file(encode_state_file(state))
    assert LibraryView(back).songs["s1"].meta.title == "Intro 1"
