"""DriveRest's requests, against a mock HTTP transport (no network)."""

from __future__ import annotations

import asyncio
import io
import json

import httpx
import pytest

from setmusicplayer.data.drive import DriveHttpError, DriveRest
from setmusicplayer.sync.drive import DriveError, SignInRequiredError


class Tokens:
    def __init__(self) -> None:
        self.issued = 0
        self.invalidated: list[str] = []

    async def token(self) -> str:
        self.issued += 1
        return f"t{self.issued}"

    async def invalidate(self, token: str) -> None:
        self.invalidated.append(token)


def make(handler) -> tuple[DriveRest, Tokens, list[httpx.Request]]:
    seen: list[httpx.Request] = []

    def record(request: httpx.Request) -> httpx.Response:
        request.read()
        seen.append(request)
        return handler(request)

    tokens = Tokens()
    client = httpx.AsyncClient(transport=httpx.MockTransport(record))
    return DriveRest(tokens, client), tokens, seen


FILE = {
    "id": "f1",
    "name": "x.mp3",
    "parents": ["p"],
    "appProperties": {"songId": "s1"},
    "createdTime": "2025-01-01T00:00:00.500Z",
}


def test_find_queries_by_name_and_parent():
    drive, _, seen = make(lambda r: httpx.Response(200, json={"files": [FILE]}))
    f = asyncio.run(drive.find(None, "it's"))
    q = seen[0].url.params["q"]
    assert q == "'root' in parents and name = 'it\\'s' and trashed = false"
    assert seen[0].headers["Authorization"] == "Bearer t1"
    assert (f.id, f.song_id, f.parents, f.created_time) == ("f1", "s1", ("p",), 1735689600500)


def test_listing_follows_pages():
    pages = iter([{"files": [FILE], "nextPageToken": "n"}, {"files": [{**FILE, "id": "f2"}]}])
    drive, _, seen = make(lambda r: httpx.Response(200, json=next(pages)))
    assert [f.id for f in asyncio.run(drive.list("p"))] == ["f1", "f2"]
    assert seen[1].url.params["pageToken"] == "n"


def test_json_files_are_created_as_multipart():
    drive, _, seen = make(lambda r: httpx.Response(200, json={"id": "f9", "name": "a.json"}))
    asyncio.run(drive.create_json("ops", "a.json", '{"format":1}'))
    r = seen[0]
    assert r.url.path == "/upload/drive/v3/files" and r.url.params["uploadType"] == "multipart"
    body = r.content.decode()
    assert '"parents": ["ops"]' in body and '"mimeType": "application/json"' in body
    assert body.count('{"format":1}') == 1


def test_audio_uploads_are_resumable_and_carry_the_song_id():
    def handler(r: httpx.Request) -> httpx.Response:
        if r.method == "POST":
            return httpx.Response(200, headers={"Location": "https://upload.example/session"})
        return httpx.Response(200, json=FILE)

    drive, _, seen = make(handler)
    f = asyncio.run(
        drive.upload("songs", "s1.mp3", "audio/mpeg", "s1", 5, lambda: io.BytesIO(b"abcde"))
    )
    start, put = seen
    meta = json.loads(start.content)
    assert meta == {
        "name": "s1.mp3",
        "parents": ["songs"],
        "mimeType": "audio/mpeg",
        "appProperties": {"songId": "s1"},
    }
    assert start.headers["X-Upload-Content-Length"] == "5"
    assert put.method == "PUT" and put.content == b"abcde"
    assert f.song_id == "s1"


def test_downloads_stream_into_the_file():
    drive, _, _ = make(lambda r: httpx.Response(200, content=b"audio bytes"))
    out = io.BytesIO()
    asyncio.run(drive.download("f1", out))
    assert out.getvalue() == b"audio bytes"


def test_a_refused_token_is_replaced_once():
    codes = iter([401, 200])
    drive, tokens, seen = make(lambda r: httpx.Response(next(codes), json={"startPageToken": "7"}))
    assert asyncio.run(drive.start_page_token()) == "7"
    assert tokens.invalidated == ["t1"] and seen[1].headers["Authorization"] == "Bearer t2"

    drive, _, _ = make(lambda r: httpx.Response(401))
    with pytest.raises(SignInRequiredError):
        asyncio.run(drive.start_page_token())


def test_errors_carry_drives_answer_and_deleting_a_missing_file_is_fine():
    drive, _, _ = make(lambda r: httpx.Response(403, text="quota exceeded"))
    with pytest.raises(DriveHttpError, match="Drive 403: quota exceeded"):
        asyncio.run(drive.read_json("f1"))
    drive, _, _ = make(lambda r: httpx.Response(404))
    asyncio.run(drive.delete("f1"))


def test_no_connection_is_a_drive_error():
    def handler(r: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("offline")

    drive, _, _ = make(handler)
    with pytest.raises(DriveError, match="no connection"):
        asyncio.run(drive.start_page_token())


def test_changes_are_parsed():
    page = {
        "changes": [
            {"fileId": "f1", "removed": False, "file": FILE},
            {"fileId": "f2", "removed": True},
        ],
        "newStartPageToken": "9",
    }
    drive, _, seen = make(lambda r: httpx.Response(200, json=page))
    result = asyncio.run(drive.changes("5"))
    assert seen[0].url.params["pageToken"] == "5"
    assert [(c.file_id, c.removed, c.file is None) for c in result.changes] == [
        ("f1", False, False),
        ("f2", True, True),
    ]
    assert (result.next_page_token, result.new_start_page_token) == (None, "9")
