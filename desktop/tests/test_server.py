"""The HTTP API (ARCHITECTURE §4.3), with a fake Drive and a fake Google sign-in."""

from __future__ import annotations

import asyncio
import io
import json
import time
from pathlib import Path

import pytest
from audio import add_cover, make_mp3
from fake_drive import FakeDrive
from fastapi.testclient import TestClient
from PIL import Image

from setmusicplayer.core.plays import PlaysFile, PlayStat
from setmusicplayer.data.paths import AppPaths
from setmusicplayer.server.app import create_app
from setmusicplayer.server.container import Container
from setmusicplayer.server.events import LIBRARY, SYNC, EventHub

HEADERS = {"X-SetMusicPlayer": "1"}


class FakeAuth:
    def check_client(self) -> None:
        pass

    async def sign_in(self) -> None:
        pass

    def sign_out(self) -> None:
        pass

    async def token(self) -> str:
        return "t"

    async def invalidate(self, token: str) -> None:
        pass


class Server:
    def __init__(self, tmp: Path) -> None:
        self.music = tmp / "music"
        paths = AppPaths(tmp / "app")
        paths.root.mkdir(parents=True)
        paths.config.write_text(json.dumps({"format": 1, "musicFolder": str(self.music)}))
        self.drive = FakeDrive()
        self.c = Container(paths, drive=self.drive, auth=FakeAuth(), background=False)
        self.client = TestClient(create_app(self.c), base_url="http://127.0.0.1")

    def call(self, fn, *args):
        return self.client.portal.call(fn, *args)

    def scan(self) -> None:
        self.call(self.c.watcher.scan)

    def post(self, url: str, body: dict | None = None):
        return self.client.post(url, json=body or {}, headers=HEADERS)

    def library(self) -> dict:
        return self.client.get("/api/library").json()


@pytest.fixture
def server(tmp_path: Path):
    s = Server(tmp_path)
    with s.client:
        yield s


def test_ping_and_local_only_rules(server: Server):
    assert server.client.get("/api/ping").json()["app"] == "SetMusicPlayer"
    other = TestClient(server.client.app, base_url="http://evil.example")
    assert other.get("/api/ping").status_code == 403
    r = server.client.post("/api/commands", json={"type": "createStaticPlaylist", "name": "x"})
    assert r.status_code == 403  # no client header: another web site can't change anything
    assert server.client.get("/").status_code == 200


def test_new_files_are_marked_by_id_and_commands_report_errors(server: Server):
    make_mp3(server.music / "a.mp3", 1, "Alpha", "Band")
    server.scan()
    lib = server.library()
    (song,) = lib["newSongs"]
    assert lib["songs"][song]["title"] == "Alpha" and lib["allSongs"] == []

    assert server.post("/api/commands", {"type": "markSong", "song": song}).json()["ok"]
    lib = server.library()
    assert lib["allSongs"] == [song] and lib["newSongs"] == []

    r = server.post("/api/commands", {"type": "markSong", "song": song})
    assert r.status_code == 409 and r.json()["error"] == "already_marked"
    r = server.post("/api/commands", {"type": "nonsense"})
    assert r.status_code == 400


def test_playlists_carry_their_songs_and_expression(server: Server):
    make_mp3(server.music / "a.mp3", 1)
    server.scan()
    song = server.library()["newSongs"][0]
    gym = server.post("/api/commands", {"type": "createStaticPlaylist", "name": "Gym"}).json()[
        "playlist"
    ]
    assert server.library()["playlists"][0]["id"] == gym
    server.post("/api/commands", {"type": "addSongs", "playlist": gym, "songs": [{"song": song}]})
    server.post(
        "/api/commands",
        {
            "type": "createDynamicPlaylist",
            "name": "Not gym",
            "expr": {"op": "difference", "args": [{"ref": "all"}, {"ref": gym}]},
        },
    )
    pls = {p["name"]: p for p in server.library()["playlists"]}
    assert pls["Gym"]["songs"] == [song] and pls["Gym"]["kind"] == "static"
    assert pls["Not gym"]["songs"] == [] and pls["Not gym"]["expr"]["op"] == "difference"
    assert pls["Gym"]["dependents"] == [pls["Not gym"]["id"]] and pls["Not gym"]["dependents"] == []
    r = server.post("/api/commands", {"type": "deletePlaylist", "playlist": gym})
    assert r.json() == {"error": "in_use", "detail": {"playlists": [pls["Not gym"]["id"]]}}


def test_upload_copies_and_marks(server: Server, tmp_path: Path):
    data = make_mp3(tmp_path / "Song.mp3", 4, "Song").read_bytes()
    r = server.client.post(
        "/api/upload",
        headers=HEADERS,
        files=[
            ("files", ("Song.mp3", data, "audio/mpeg")),
            ("files", ("notes.txt", b"x", "text/plain")),
        ],
    )
    results = r.json()["results"]
    assert [x["status"] for x in results] == ["added", "not_audio"]
    assert (server.music / "Song.mp3").read_bytes() == data
    assert server.library()["allSongs"] == [results[0]["song"]]


def test_queue_and_audio_with_ranges(server: Server):
    for i in range(3):
        make_mp3(server.music / f"{i}.mp3", i)
    server.scan()
    songs = server.library()["newSongs"]
    q = server.post("/api/queue", {"list": "new", "start": songs[1]}).json()["queue"]
    assert q == {"list": "new", "mode": "in_order", "song": songs[1], "upcoming": songs[2]}
    assert server.post("/api/queue/next").json()["queue"]["song"] == songs[2]
    assert server.post("/api/queue/previous").json()["queue"]["song"] == songs[1]
    r = server.client.put("/api/queue/mode", json={"mode": "repeat_one"}, headers=HEADERS)
    assert r.json()["mode"] == "repeat_one"
    assert server.post("/api/queue/ended").json()["queue"]["song"] == songs[1]
    assert server.client.get("/api/settings").json()["playMode"] == "repeat_one"
    assert server.post("/api/queue", {"list": "all"}).status_code == 409

    r = server.client.get(f"/audio/{songs[0]}", headers={"Range": "bytes=0-9"})
    assert r.status_code == 206 and len(r.content) == 10
    assert r.headers["content-type"] == "audio/mpeg"
    assert server.client.get("/audio/" + "0" * 32).status_code == 404


def test_play_a_combination_without_saving_it(server: Server):
    for i in range(3):
        make_mp3(server.music / f"{i}.mp3", i)
    server.scan()
    songs = server.library()["newSongs"]
    server.post("/api/commands", {"type": "markSong", "song": songs[0]})
    server.post("/api/commands", {"type": "markSong", "song": songs[1]})
    gym = server.post("/api/commands", {"type": "createStaticPlaylist", "name": "Gym"}).json()[
        "playlist"
    ]
    server.post(
        "/api/commands", {"type": "addSongs", "playlist": gym, "songs": [{"song": songs[0]}]}
    )
    expr = {"op": "difference", "args": [{"ref": "all"}, {"ref": gym}]}
    before = server.library()["playlists"]
    q = server.post("/api/queue", {"expr": expr}).json()["queue"]
    assert q["list"] == "" and q["song"] == songs[1]
    assert server.library()["playlists"] == before  # nothing saved
    empty = {"op": "intersection", "args": [{"ref": "all"}, {"ref": gym}, {"ref": "new"}]}
    assert server.post("/api/queue", {"expr": empty}).status_code == 409
    assert server.post("/api/queue", {"expr": {"op": 3}}).status_code == 400


def test_make_a_dynamic_playlist_normal(server: Server):
    make_mp3(server.music / "a.mp3", 1)
    server.scan()
    song = server.library()["newSongs"][0]
    server.post("/api/commands", {"type": "markSong", "song": song})
    expr = {"op": "union", "args": [{"ref": "all"}, {"ref": "all"}]}
    dyn = server.post(
        "/api/commands", {"type": "createDynamicPlaylist", "name": "Everything", "expr": expr}
    ).json()["playlist"]
    r = server.post("/api/commands", {"type": "materializePlaylist", "playlist": dyn}).json()
    (made,) = server.library()["playlists"]
    assert r["playlist"] == made["id"] != dyn
    assert made["kind"] == "static" and made["name"] == "Everything" and made["songs"] == [song]


def test_volume_settings(server: Server):
    def put(body: dict):
        return server.client.put("/api/settings", json=body, headers=HEADERS)

    s = server.client.get("/api/settings").json()
    assert (s["appVolume"], s["volumeBoost"], s["volumeSlider"], s["normalization"]) == (
        100,
        False,
        False,
        "off",
    )
    assert put({"appVolume": 150}).status_code == 400  # above 100 needs the 200% switch
    assert put({"volumeBoost": True, "appVolume": 150}).json()["appVolume"] == 150
    assert put({"volumeBoost": False}).json()["appVolume"] == 100  # clamped
    assert put({"volumeSlider": True, "normalization": "loudness"}).json()["normalization"] == (
        "loudness"
    )
    assert put({"normalization": "louder"}).status_code == 400
    saved = json.loads(server.c.paths.settings.read_text())
    assert saved["volumeSlider"] is True and saved["appVolume"] == 100


def test_levels_are_kept_per_song(server: Server):
    make_mp3(server.music / "a.mp3", 1)
    server.scan()
    song = server.library()["newSongs"][0]
    assert server.client.get(f"/api/levels/{song}/source").json() == {"sampleRate": 44100}
    r = server.client.put(
        f"/api/levels/{song}", json={"peak": 0.5, "loudness": -20.5}, headers=HEADERS
    )
    assert r.status_code == 200
    server.client.put("/api/levels/quiet", json={"peak": 0}, headers=HEADERS)
    assert server.client.get("/api/levels").json()["songs"] == {
        song: {"peak": 0.5, "loudness": -20.5},
        "quiet": {"peak": 0.0},
    }
    bad = server.client.put(f"/api/levels/{song}", json={"peak": "x"}, headers=HEADERS)
    assert bad.status_code == 400
    assert json.loads(server.c.paths.levels.read_text())["songs"][song]["peak"] == 0.5


def test_covers(server: Server):
    make_mp3(server.music / "plain.mp3", 1)
    add_cover(make_mp3(server.music / "covered.mp3", 2), (1200, 800))
    server.scan()
    lib = server.library()
    by_file = {s["search"]: s for s in lib["songs"].values()}
    covered = next(s for k, s in by_file.items() if "covered" in k)
    plain = next(s for k, s in by_file.items() if "plain" in k)
    assert isinstance(covered["cover"], int)
    r = server.client.get(f"/cover/{covered['id']}?v={covered['cover']}")
    assert r.status_code == 200 and r.headers["content-type"] == "image/jpeg"
    assert "immutable" in r.headers["cache-control"]
    with Image.open(io.BytesIO(r.content)) as img:
        assert img.size == (600, 400)
    r = server.client.get(f"/cover/{plain['id']}")
    assert r.status_code == 404 and "max-age" in r.headers["cache-control"]
    assert server.c.covers.path(plain["id"]).read_bytes() == b""  # "no cover", kept
    r = server.client.get("/cover/" + "0" * 32)
    assert r.status_code == 404 and r.headers["cache-control"] == "no-store"  # no file yet
    assert server.client.get("/cover/..%2Fsettings").status_code == 404


def test_settings(server: Server, tmp_path: Path):
    r = server.client.put("/api/settings", json={"lastTimerMinutes": 45}, headers=HEADERS)
    assert r.json()["lastTimerMinutes"] == 45
    r = server.client.put("/api/settings", json={"musicFolder": "relative"}, headers=HEADERS)
    assert r.status_code == 400 and r.json()["error"] == "bad_folder"
    other = tmp_path / "other music"
    make_mp3(other / "x.mp3", 9)
    r = server.client.put("/api/settings", json={"musicFolder": str(other)}, headers=HEADERS)
    assert r.json()["musicFolder"] == str(other.resolve())
    server.scan()
    assert len(server.library()["newSongs"]) == 1
    assert json.loads(server.c.paths.config.read_text())["musicFolder"] == str(other.resolve())


def test_sync_switch_and_status(server: Server):
    assert server.client.get("/api/sync").json()["state"] == "off"
    server.post("/api/sync/on")
    server.call(asyncio.sleep, 0.05)
    assert server.client.get("/api/sync").json()["state"] == "idle"
    server.post("/api/commands", {"type": "createStaticPlaylist", "name": "Gym"})
    server.call(server.c.sync.run)
    status = server.client.get("/api/sync").json()
    assert status["state"] == "idle" and status["lastSyncAt"] > 0
    assert server.drive.files(server.drive.folder_id("ops"))
    server.post("/api/sync/off")
    assert server.client.get("/api/sync").json()["state"] == "off"


def test_events_coalesce_and_keep_order():
    async def scenario() -> list[str]:
        hub = EventHub()
        stream = hub.stream()
        first = await stream.__anext__()
        hub.publish(SYNC)
        hub.publish(LIBRARY)
        hub.publish(LIBRARY)
        out = [first, await stream.__anext__(), await stream.__anext__()]
        await stream.aclose()
        return out

    first, a, b = asyncio.run(scenario())
    assert first.startswith("retry:")
    assert (a, b) == ("event: library\ndata: {}\n\n", "event: sync\ndata: {}\n\n")


def test_listens_order_the_playlists(server: Server):
    """SEMANTICS §15: most listened first, then by name; sync off forgets other devices."""
    make_mp3(server.music / "a.mp3", 1)
    make_mp3(server.music / "b.mp3", 2)
    server.scan()
    a, b = server.library()["newSongs"]

    def playlist(name: str, song: str) -> str:
        r = server.post("/api/commands", {"type": "createStaticPlaylist", "name": name})
        pl = r.json()["playlist"]
        server.post(
            "/api/commands", {"type": "addSongs", "playlist": pl, "songs": [{"song": song}]}
        )
        return pl

    playlist("Alpha", a)
    playlist("Beta", b)
    names = lambda: [p["name"] for p in server.library()["playlists"]]  # noqa: E731
    assert names() == ["Alpha", "Beta"]  # never played: by name
    assert server.post("/api/player/listened", {"songId": b}).json() == {"ok": True}
    assert names() == ["Beta", "Alpha"]
    assert server.post("/api/player/listened", {"songId": "nope"}).status_code == 404
    # Another device listened to "a" more (read from Drive): it moves up.
    other = PlaysFile("phone00000", {a: PlayStat(3, 3_000_000, int(time.time() * 1000))})
    server.c.plays.replace(other, server.c.store.device_id)
    assert names() == ["Alpha", "Beta"]
    server.c.sync.disable()
    assert names() == ["Beta", "Alpha"] and server.c.plays.others == {}
    assert json.loads((server.c.paths.plays).read_text())["mine"][b]["n"] == 1


def test_the_playlist_size_root_setting_changes_the_order(server: Server):
    """SEMANTICS §15: W = total / |p|^(1/k), k from Settings (1 to 5 in steps of 0.5, default 2)."""
    for i in range(1, 6):
        make_mp3(server.music / f"{i}.mp3", i)
    server.scan()
    songs = server.library()["newSongs"]

    def playlist(name: str, members: list[str]) -> None:
        r = server.post("/api/commands", {"type": "createStaticPlaylist", "name": name})
        pl = r.json()["playlist"]
        body = {"type": "addSongs", "playlist": pl, "songs": [{"song": s} for s in members]}
        server.post("/api/commands", body)

    playlist("Big", songs[:4])  # four songs listened to once: total 4
    playlist("Small", songs[4:])  # one song listened to three times: total 3
    for s in songs[:4]:
        server.post("/api/player/listened", {"songId": s})
    for _ in range(3):
        server.post("/api/player/listened", {"songId": songs[4]})
    names = lambda: [p["name"] for p in server.library()["playlists"]]  # noqa: E731
    assert server.client.get("/api/settings").json()["playlistSizeRoot"] == 2
    assert names() == ["Small", "Big"]  # 3 > 4 / √4
    r = server.client.put("/api/settings", json={"playlistSizeRoot": 5}, headers=HEADERS)
    assert r.status_code == 200
    assert names() == ["Big", "Small"]  # 4 / 4^0.2 ≈ 3.03 > 3
    r = server.client.put("/api/settings", json={"playlistSizeRoot": 2.5}, headers=HEADERS)
    assert (
        r.status_code == 200
        and server.client.get("/api/settings").json()["playlistSizeRoot"] == 2.5
    )
    assert names() == ["Small", "Big"]  # 4 / 4^0.4 ≈ 2.30 < 3
    server.client.put("/api/settings", json={"playlistSizeRoot": 5}, headers=HEADERS)
    for bad in (0, 0.5, 5.5, 10, 2.25, True, "3"):
        r = server.client.put("/api/settings", json={"playlistSizeRoot": bad}, headers=HEADERS)
        assert r.status_code == 400
    assert server.c.settings.load().playlist_size_root == 5
    for stored, read in ((10, 5), (0, 1), (2.3, 2.5), (2.2, 2), (1.75, 2), ("x", 2)):
        server.c.paths.settings.write_text(json.dumps({"format": 1, "playlistSizeRoot": stored}))
        assert server.c.settings.load().playlist_size_root == read  # rounded to a half, into 1–5
