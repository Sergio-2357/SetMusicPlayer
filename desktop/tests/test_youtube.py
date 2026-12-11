"""Downloading a song from a YouTube link (PC only): the job flow with a fake
fetcher, and yt-dlp's format choice against a local server."""

from __future__ import annotations

import functools
import http.server
import io
import json
import shutil
import threading
from collections.abc import Callable
from pathlib import Path

import pytest
from audio import make_m4a
from fastapi.testclient import TestClient
from mutagen.mp4 import MP4
from PIL import Image

from setmusicplayer.data.paths import AppPaths
from setmusicplayer.library.file_index import FileOwner
from setmusicplayer.library.youtube import (
    DUPLICATE,
    FAILED,
    FORMAT,
    IN_LIBRARY,
    ON_PC,
    REVIEW,
    DownloadError,
    Fetched,
    YtDlpFetcher,
    song_names,
    square_cover,
)
from setmusicplayer.server.app import create_app
from setmusicplayer.server.container import Container

HEADERS = {"X-SetMusicPlayer": "1"}


def picture(
    size: tuple[int, int], inner: tuple[int, int, int, int] | None = None, fmt: str = "PNG"
) -> bytes:
    """A black picture with a red box at `inner` (the whole picture if None)."""
    img = Image.new("RGB", size, (0, 0, 0) if inner else (200, 30, 30))
    if inner:
        img.paste((200, 30, 30), inner)
    out = io.BytesIO()
    img.save(out, fmt)
    return out.getvalue()


def opened(data: bytes) -> Image.Image:
    return Image.open(io.BytesIO(data)).convert("RGB")


class FakeFetcher:
    """Serves prepared m4a files by URL, as yt-dlp would download them."""

    def __init__(self, sources: dict[str, Path]) -> None:
        self.sources = sources

    def fetch(self, url: str, folder: Path, progress: Callable[[float | None], None]) -> Fetched:
        if url not in self.sources:
            raise DownloadError("That link isn't a video yt-dlp can download.")
        progress(0.5)
        out = folder / "abc.m4a"
        shutil.copy(self.sources[url], out)
        progress(1.0)
        cover = picture((128, 72))
        return Fetched(out, "Song " + url[-1], "Band", "mp4a.40.2", 129, cover)


class Server:
    def __init__(self, tmp: Path) -> None:
        self.music = tmp / "music"
        paths = AppPaths(tmp / "app")
        paths.root.mkdir(parents=True)
        paths.config.write_text(json.dumps({"format": 1, "musicFolder": str(self.music)}))
        src = tmp / "src"
        self.fetcher = FakeFetcher(
            {
                "https://youtu.be/a": make_m4a(src / "a.m4a", 440),
                "https://youtu.be/b": make_m4a(src / "b.m4a", 660),
            }
        )
        self.c = Container(paths, background=False, fetcher=self.fetcher)
        self.client = TestClient(create_app(self.c), base_url="http://127.0.0.1")

    def download(self, url: str) -> dict:
        r = self.client.post("/api/downloads", json={"url": url}, headers=HEADERS)
        assert r.status_code == 200, r.text
        self.client.portal.call(self.c.downloads.wait_idle)
        return self.job(r.json()["id"])

    def job(self, job_id: int) -> dict:
        jobs = self.client.get("/api/downloads").json()["jobs"]
        return next(j for j in jobs if j["id"] == job_id)

    def library(self) -> dict:
        return self.client.get("/api/library").json()


@pytest.fixture
def server(tmp_path: Path):
    s = Server(tmp_path)
    with s.client:
        yield s


def test_a_download_lands_in_new_and_plays(server: Server):
    job = server.download("https://youtu.be/a")
    assert job["state"] == REVIEW and job["bitrateKbps"] == 129 and job["codec"] == "mp4a.40.2"
    song = job["song"]
    assert server.library()["newSongs"] == [song]
    (f,) = server.music.iterdir()
    assert f.name == "Band - Song a.m4a"
    tags = MP4(f).tags
    assert tags["\xa9nam"] == ["Song a"] and tags["\xa9ART"] == ["Band"]
    assert opened(bytes(tags["covr"][0])).size == (72, 72)  # the thumbnail, made square
    assert server.client.get(f"/cover/{song}?v=1").headers["content-type"] == "image/jpeg"
    (entry,) = server.c.index.files_of(song)
    assert entry.owner is FileOwner.USER  # a kept New song is never deleted by the app
    q = server.client.post("/api/queue", json={"list": "new", "start": song}, headers=HEADERS)
    assert q.json()["queue"]["song"] == song
    assert server.client.get(f"/audio/{song}").status_code == 200
    r = server.client.post(f"/api/downloads/{job['id']}/ok", headers=HEADERS)
    assert r.json()["jobs"] == [] and f.exists()  # OK keeps it


def test_delete_removes_a_wrong_download(server: Server):
    job = server.download("https://youtu.be/a")
    r = server.client.delete(f"/api/downloads/{job['id']}", headers=HEADERS)
    assert r.json()["jobs"] == []
    assert list(server.music.iterdir()) == [] and server.library()["newSongs"] == []


def test_the_same_audio_is_found_and_not_kept_twice(server: Server):
    first = server.download("https://youtu.be/a")
    again = server.download("https://youtu.be/a")
    assert again["state"] == DUPLICATE and again["song"] == first["song"]
    assert again["duplicateOf"] == {
        "song": first["song"],
        "title": "Song a",
        "artist": "Band",
        "where": ON_PC,
    }
    assert len(list(server.music.iterdir())) == 1
    other = server.download("https://youtu.be/b")
    assert other["state"] == REVIEW and other["song"] != first["song"]
    # once in the library, deleting the download is refused, and a new copy says so
    server.client.post(
        "/api/commands", json={"type": "markSong", "song": first["song"]}, headers=HEADERS
    )
    r = server.client.delete(f"/api/downloads/{first['id']}", headers=HEADERS)
    assert r.status_code == 409 and len(list(server.music.iterdir())) == 2
    assert server.download("https://youtu.be/a")["duplicateOf"]["where"] == IN_LIBRARY


def test_failures_are_shown(server: Server):
    job = server.download("https://example.com/c")
    assert job["state"] == FAILED and "can download" in job["error"]
    r = server.client.post("/api/downloads", json={"url": "not a link"}, headers=HEADERS)
    assert r.status_code == 400 and r.json()["error"] == "bad_link"


@pytest.mark.parametrize(
    ("info", "expected"),
    [
        (
            {"track": "Song", "artist": "Band", "title": "Band - Song (Official Video)"},
            ("Song", "Band"),
        ),
        ({"title": "Band - Song", "channel": "BandVEVO"}, ("Song", "Band")),
        ({"title": "Song", "channel": "Band - Topic"}, ("Song", "Band")),
        ({"title": "", "uploader": "Someone"}, ("Untitled", "Someone")),
    ],
)
def test_song_names(info: dict, expected: tuple[str, str]):
    assert song_names(info) == expected


# --- the thumbnail as the cover ------------------------------------------------------------------


def test_cover_is_the_centered_square():
    img = opened(square_cover(picture((160, 90))))
    assert img.size == (90, 90)


def test_cover_trims_letterboxing():
    # A square album cover in a 16:9 thumbnail (bars at the sides), and a 16:9
    # picture in a 4:3 thumbnail (bars above and below): no black is kept.
    for size, inner, side in [
        ((1280, 720), (280, 0, 1000, 720), 720),
        ((480, 360), (0, 45, 480, 315), 270),
    ]:
        img = opened(square_cover(picture(size, inner)))
        assert img.size == (side, side)
        assert all(img.getpixel(p)[0] > 150 for p in [(0, 0), (side - 1, side - 1)])


def test_cover_size_and_bad_pictures():
    assert opened(square_cover(picture((2000, 2000), fmt="WEBP"))).size == (1200, 1200)
    dark = Image.new("RGB", (160, 90), (10, 10, 10))
    out = io.BytesIO()
    dark.save(out, "PNG")
    assert opened(square_cover(out.getvalue())).size == (90, 90)  # a dark picture isn't "all bars"
    assert square_cover(b"not a picture") is None


# --- yt-dlp: the format choice, against a local server ----------------------------------------


@pytest.fixture
def local_files(tmp_path: Path):
    root = tmp_path / "www"
    make_m4a(root / "aac.m4a", 440, 3.0)
    (root / "opus.webm").write_bytes(b"not used")
    (root / "hq.jpg").write_bytes(picture((480, 360), (0, 45, 480, 315), "JPEG"))
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(root))
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{httpd.server_address[1]}"
    httpd.shutdown()


def youtube_like(base: str) -> dict:
    """What yt-dlp's YouTube extractor reports: AAC (140), a DRC copy of it,
    and Opus (251) with a higher bitrate, which must not be picked."""
    audio = {"vcodec": "none", "protocol": "https"}
    return {
        "id": "vid00000001",
        "title": "Band - Song",
        "channel": "BandVEVO",
        "extractor": "youtube",
        "extractor_key": "Youtube",
        "webpage_url": "https://www.youtube.com/watch?v=vid00000001",
        # Worst first, as yt-dlp lists them; the best one doesn't exist for every video.
        "thumbnails": [
            {"url": f"{base}/hq.jpg", "id": "hq"},
            {"url": f"{base}/maxres.jpg", "id": "maxres"},
        ],
        "formats": [
            {
                **audio,
                "format_id": "140",
                "ext": "m4a",
                "acodec": "mp4a.40.2",
                "abr": 129.5,
                "url": f"{base}/aac.m4a",
                "container": "m4a_dash",
            },
            {
                **audio,
                "format_id": "140-drc",
                "ext": "m4a",
                "acodec": "mp4a.40.2",
                "abr": 129.6,
                "url": f"{base}/missing.m4a",
            },
            {
                **audio,
                "format_id": "251",
                "ext": "webm",
                "acodec": "opus",
                "abr": 160.0,
                "url": f"{base}/opus.webm",
            },
        ],
    }


def test_yt_dlp_picks_the_real_aac_stream(local_files: str, tmp_path: Path, monkeypatch):
    yt_dlp = pytest.importorskip("yt_dlp")
    monkeypatch.setattr(
        yt_dlp.YoutubeDL, "extract_info", lambda self, url, download=True: youtube_like(local_files)
    )
    seen: list[float | None] = []
    got = YtDlpFetcher().fetch("https://www.youtube.com/watch?v=vid00000001", tmp_path, seen.append)
    assert got.codec == "mp4a.40.2" and got.bitrate_kbps == 130
    assert (got.title, got.artist) == ("Song", "Band")
    assert got.path.suffix == ".m4a" and MP4(got.path).info.codec.startswith("mp4a")
    assert seen and seen[-1] == 1.0
    assert got.cover == (tmp_path / "www" / "hq.jpg").read_bytes()  # maxres is missing


def test_yt_dlp_refuses_to_convert(local_files: str, tmp_path: Path, monkeypatch):
    yt_dlp = pytest.importorskip("yt_dlp")
    info = youtube_like(local_files)
    info["formats"] = [f for f in info["formats"] if f["ext"] == "webm"]
    monkeypatch.setattr(yt_dlp.YoutubeDL, "extract_info", lambda self, url, download=True: info)
    with pytest.raises(DownloadError, match="no m4a audio"):
        YtDlpFetcher().fetch(
            "https://www.youtube.com/watch?v=vid00000001", tmp_path, lambda _: None
        )


def test_playlists_are_refused(tmp_path: Path, monkeypatch):
    yt_dlp = pytest.importorskip("yt_dlp")
    monkeypatch.setattr(
        yt_dlp.YoutubeDL,
        "extract_info",
        lambda self, url, download=True: {"_type": "playlist", "entries": []},
    )
    with pytest.raises(DownloadError, match="playlist"):
        YtDlpFetcher().fetch("https://www.youtube.com/playlist?list=x", tmp_path, lambda _: None)


def test_format_is_m4a_only():
    assert "webm" not in FORMAT and all(
        "[ext=m4a][acodec^=mp4a]" in part for part in FORMAT.split("/")
    )
