"""`Drive` over the Drive v3 REST API with httpx. A port of Android's `DriveRest.kt`:
the same requests, fields and query strings, streamed transfers."""

from __future__ import annotations

import json
import time
from collections.abc import AsyncIterator, Callable
from datetime import datetime
from typing import Any, BinaryIO, Protocol

import httpx

from ..sync.drive import ChangePage, DriveError, RemoteChange, RemoteFile, SignInRequiredError

API = "https://www.googleapis.com/drive/v3"
UPLOAD = "https://www.googleapis.com/upload/drive/v3"
FOLDER = "application/vnd.google-apps.folder"
JSON = "application/json; charset=UTF-8"
FILE_FIELDS = "id,name,parents,appProperties,createdTime,trashed"
TIMEOUT_S = 60.0
CHUNK = 64 * 1024


class TokenSource(Protocol):
    async def token(self) -> str:
        """A valid access token. Raises `SignInRequiredError` if the user must sign in again."""
        ...

    async def invalidate(self, token: str) -> None:
        """Drops a token Drive refused, so the next `token()` call gets a fresh one."""
        ...


class DriveHttpError(DriveError):
    """Drive answered with an error status."""

    def __init__(self, code: int, detail: str) -> None:
        super().__init__(f"Drive {code}: {detail}")
        self.code = code


def escape(s: str) -> str:
    """Escapes a value inside a Drive query string literal."""
    return s.replace("\\", "\\\\").replace("'", "\\'")


def metadata(
    name: str, parent_id: str, mime_type: str | None = None, song_id: str | None = None
) -> dict[str, Any]:
    out: dict[str, Any] = {"name": name, "parents": [parent_id]}
    if mime_type is not None:
        out["mimeType"] = mime_type.split(";")[0]
    if song_id is not None:
        out["appProperties"] = {"songId": song_id}
    return out


def _millis(text: str | None) -> int:
    if not text:
        return 0
    try:
        return int(datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp() * 1000)
    except ValueError:
        return 0


def parse_file(o: dict[str, Any]) -> RemoteFile:
    if not o.get("id"):
        raise DriveError("file without id")
    props = o.get("appProperties")
    return RemoteFile(
        id=o["id"],
        name=o.get("name") or "",
        parents=tuple(o.get("parents") or ()),
        song_id=props.get("songId") if isinstance(props, dict) else None,
        created_time=_millis(o.get("createdTime")),
        trashed=o.get("trashed") is True,
    )


class DriveRest:
    def __init__(self, tokens: TokenSource, client: httpx.AsyncClient | None = None) -> None:
        self._tokens = tokens
        self._client = client or httpx.AsyncClient(timeout=TIMEOUT_S)
        self._token: str | None = None

    async def aclose(self) -> None:
        await self._client.aclose()

    # --- Drive -----------------------------------------------------------------------------------

    async def find(self, parent_id: str | None, name: str) -> RemoteFile | None:
        q = f"'{parent_id or 'root'}' in parents and name = '{escape(name)}' and trashed = false"
        files = await self._query(q)
        return files[0] if files else None

    async def list(self, parent_id: str) -> list[RemoteFile]:
        return await self._query(f"'{parent_id}' in parents and trashed = false")

    async def _query(self, q: str) -> list[RemoteFile]:
        out: list[RemoteFile] = []
        page: str | None = None
        while True:
            params = {
                "pageSize": "1000",
                "spaces": "drive",
                "fields": f"nextPageToken,files({FILE_FIELDS})",
                "q": q,
            }
            if page:
                params["pageToken"] = page
            o = await self._json("GET", f"{API}/files", params=params)
            out.extend(parse_file(f) for f in o.get("files") or [])
            page = o.get("nextPageToken")
            if not page:
                return out

    async def create_folder(self, parent_id: str | None, name: str) -> RemoteFile:
        meta = metadata(name, parent_id or "root", mime_type=FOLDER)
        o = await self._json(
            "POST",
            f"{API}/files",
            params={"fields": FILE_FIELDS},
            content=json.dumps(meta).encode(),
            content_type=JSON,
        )
        return parse_file(o)

    async def create_json(self, parent_id: str, name: str, text: str) -> RemoteFile:
        boundary = f"smp{time.monotonic_ns()}"
        meta = json.dumps(metadata(name, parent_id, mime_type=JSON))
        body = (
            f"--{boundary}\r\nContent-Type: {JSON}\r\n\r\n{meta}\r\n"
            f"--{boundary}\r\nContent-Type: {JSON}\r\n\r\n{text}\r\n--{boundary}--\r\n"
        ).encode()
        o = await self._json(
            "POST",
            f"{UPLOAD}/files",
            params={"uploadType": "multipart", "fields": FILE_FIELDS},
            content=body,
            content_type=f"multipart/related; boundary={boundary}",
        )
        return parse_file(o)

    async def update_json(self, file_id: str, text: str) -> None:
        await self._request(
            "PATCH",
            f"{UPLOAD}/files/{file_id}",
            params={"uploadType": "media", "fields": "id"},
            content=text.encode(),
            content_type=JSON,
        )

    async def read_json(self, file_id: str) -> str:
        r = await self._request("GET", f"{API}/files/{file_id}", params={"alt": "media"})
        return r.content.decode("utf-8")

    async def upload(
        self,
        parent_id: str,
        name: str,
        mime_type: str,
        song_id: str,
        length: int,
        open_file: Callable[[], BinaryIO],
    ) -> RemoteFile:
        # Resumable upload: one request for the metadata, one streamed PUT for the bytes.
        meta = json.dumps(metadata(name, parent_id, mime_type, song_id)).encode()
        session = await self._request(
            "POST",
            f"{UPLOAD}/files",
            params={"uploadType": "resumable", "fields": FILE_FIELDS},
            content=meta,
            content_type=JSON,
            headers={"X-Upload-Content-Type": mime_type, "X-Upload-Content-Length": str(length)},
        )
        location = session.headers.get("Location")
        if not location:
            raise DriveError("no upload location")

        async def chunks() -> AsyncIterator[bytes]:
            with open_file() as f:
                while chunk := f.read(CHUNK):
                    yield chunk

        try:
            put = await self._client.put(
                location,
                content=chunks(),
                headers={"Content-Type": mime_type, "Content-Length": str(length)},
            )
        except httpx.HTTPError as e:
            raise DriveError(f"upload failed: {e}") from e
        _check(put)
        return parse_file(put.json())

    async def download(self, file_id: str, out: BinaryIO) -> None:
        token = await self._get_token()
        try:
            async with self._client.stream(
                "GET",
                f"{API}/files/{file_id}",
                params={"alt": "media"},
                headers={"Authorization": f"Bearer {token}"},
            ) as r:
                if r.status_code == 401:
                    await self._drop_token()
                if r.status_code >= 300:
                    await r.aread()
                _check(r)
                async for chunk in r.aiter_bytes(CHUNK):
                    out.write(chunk)
        except httpx.HTTPError as e:
            raise DriveError(f"download failed: {e}") from e

    async def delete(self, file_id: str) -> None:
        try:
            await self._request("DELETE", f"{API}/files/{file_id}")
        except DriveHttpError as e:
            if e.code != 404:  # already gone: fine
                raise

    async def start_page_token(self) -> str:
        o = await self._json("GET", f"{API}/changes/startPageToken")
        token = o.get("startPageToken")
        if not token:
            raise DriveError("no start page token")
        return str(token)

    async def changes(self, page_token: str) -> ChangePage:
        fields = f"nextPageToken,newStartPageToken,changes(fileId,removed,file({FILE_FIELDS}))"
        o = await self._json(
            "GET",
            f"{API}/changes",
            params={
                "pageSize": "1000",
                "spaces": "drive",
                "fields": fields,
                "pageToken": page_token,
            },
        )
        changes = [
            RemoteChange(
                file_id=c.get("fileId") or "",
                removed=c.get("removed") is True,
                file=parse_file(c["file"]) if isinstance(c.get("file"), dict) else None,
            )
            for c in o.get("changes") or []
        ]
        return ChangePage(changes, o.get("nextPageToken"), o.get("newStartPageToken"))

    # --- HTTP ------------------------------------------------------------------------------------

    async def _get_token(self) -> str:
        if self._token is None:
            self._token = await self._tokens.token()
        return self._token

    async def _drop_token(self) -> None:
        if self._token is not None:
            await self._tokens.invalidate(self._token)
        self._token = None

    async def _json(self, method: str, url: str, **kw: Any) -> dict[str, Any]:
        r = await self._request(method, url, **kw)
        try:
            o = r.json()
        except ValueError as e:
            raise DriveError(f"Drive sent no JSON: {e}") from e
        if not isinstance(o, dict):
            raise DriveError("Drive sent unexpected JSON")
        return o

    async def _request(
        self,
        method: str,
        url: str,
        params: dict[str, str] | None = None,
        content: bytes | None = None,
        content_type: str | None = None,
        headers: dict[str, str] | None = None,
    ) -> httpx.Response:
        """A small request; retried once with a fresh token after a 401."""
        for _attempt in range(2):
            h = dict(headers or {})
            h["Authorization"] = f"Bearer {await self._get_token()}"
            if content_type:
                h["Content-Type"] = content_type
            try:
                r = await self._client.request(
                    method, url, params=params, content=content, headers=h
                )
            except httpx.HTTPError as e:
                raise DriveError(f"no connection to Drive ({type(e).__name__}: {e})") from e
            if r.status_code == 401:
                await self._drop_token()
                continue
            _check(r)
            return r
        raise SignInRequiredError()


def _check(r: httpx.Response) -> None:
    if not 200 <= r.status_code < 300:
        raise DriveHttpError(r.status_code, r.text[:300])
