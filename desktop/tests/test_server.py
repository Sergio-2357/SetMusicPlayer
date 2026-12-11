"""The HTTP API (ARCHITECTURE §4.3), with a fake Drive and a fake Google sign-in."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

import pytest
from audio import make_mp3
from fake_drive import FakeDrive
from fastapi.testclient import TestClient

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
    assert q == {"list": "new", "mode": "in_order", "song": songs[1]}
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
