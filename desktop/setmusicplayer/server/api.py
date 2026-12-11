"""REST endpoints (ARCHITECTURE §4.3): the web page's only access to data.
This module only translates between HTTP and the services; no rules live here."""

from __future__ import annotations

import asyncio
import os
import time
from pathlib import Path
from typing import Any

from fastapi import APIRouter, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse

from ..core.candidates import extension
from ..core.codec import FormatError, decode_expr, encode_expr, encode_meta
from ..core.commands import CommandError, decode_command
from ..core.ids import ALL
from ..core.model import PlaylistCreate
from ..core.plays import MAX_SIZE_ROOT, MIN_SIZE_ROOT, clamp_size_root
from ..data.levels import Levels
from ..data.settings import NORMALIZATIONS, max_app_volume
from ..data.tags import sample_rate
from ..library.catalog import Catalog, SongItem
from ..library.covers import CoverResult
from ..library.youtube import DownloadError
from ..sync.audio import mime_type
from .container import Container
from .player import NothingToPlay, QueueState

APP_ID = "SetMusicPlayer"


COVER_CACHE = "public, max-age=31536000, immutable"
"""Cover URLs carry the file's version (`?v=`), so a cached cover never goes stale."""
NO_COVER_CACHE = "public, max-age=86400"


def _song(s: SongItem, cat: Catalog) -> dict[str, Any]:
    return {
        "id": s.id,
        "title": s.title,
        "artist": s.artist,
        "durationMs": s.duration_ms,
        "isNew": s.is_new,
        "hasFile": s.has_file,
        "search": s.search_text,
        "cover": cat.file_version(s.id),
    }


def _queue(state: QueueState | None) -> dict[str, Any] | None:
    if state is None:
        return None
    return {
        "list": state.list_id,
        "mode": state.mode,
        "song": state.song,
        "upcoming": state.upcoming,
    }


def _error(status: int, code: str, **detail: Any) -> JSONResponse:
    return JSONResponse({"error": code, "detail": detail}, status_code=status)


def router(c: Container) -> APIRouter:
    api = APIRouter()

    @api.get("/api/ping")
    def ping() -> dict[str, Any]:
        return {"app": APP_ID, "device": c.store.device_id}

    @api.get("/api/library")
    def library() -> dict[str, Any]:
        cat = c.catalog
        view = cat.view
        playlists = []
        for p in cat.playlists:
            info = view.playlists[p.id]
            playlists.append(
                {
                    "id": p.id,
                    "name": p.name,
                    "kind": p.kind,
                    "songs": list(view.evaluate(p.id).songs),
                    "broken": p.broken,
                    "expr": encode_expr(info.expr) if info.expr is not None else None,
                    # Can't be deleted while this isn't empty.
                    "usedBy": view.referrers(p.id),
                    # Playlists built from this one (directly or not): using one of
                    # them in this playlist's sets would make a loop.
                    "dependents": [
                        q for q in view.playlist_order if q != p.id and view.reaches(q, p.id)
                    ],
                    "search": p.search_text,
                }
            )
        scan = c.watcher.progress
        return {
            "songs": {s.id: _song(s, cat) for s in cat.all_songs + cat.new_songs},
            "allSongs": [s.id for s in cat.all_songs],
            "newSongs": [s.id for s in cat.new_songs],
            "playlists": playlists,
            "scan": {
                "folderOk": scan.folder_ok,
                "running": scan.running,
                "done": scan.done,
                "total": scan.total,
            },
            "musicFolder": c.config.music_folder,
        }

    @api.get("/api/events")
    def events() -> StreamingResponse:
        return StreamingResponse(
            c.events.stream(), media_type="text/event-stream", headers={"Cache-Control": "no-cache"}
        )

    @api.post("/api/commands")
    async def command(request: Request) -> JSONResponse:
        body = await request.json()
        if not isinstance(body, dict):
            return _error(400, "malformed", message="expected an object")
        _fill_meta(c, body)
        try:
            ops = c.store.execute(decode_command(body))
        except CommandError as e:
            return JSONResponse(e.to_json(), status_code=409)
        except FormatError as e:
            return _error(400, "malformed", message=str(e))
        created = next((op.pl for op in ops if isinstance(op, PlaylistCreate)), None)
        return JSONResponse({"ok": True, "ops": len(ops), "playlist": created})

    @api.post("/api/upload")
    async def upload(files: list[UploadFile]) -> dict[str, Any]:
        results = []
        for f in files:
            r = await c.importer.import_stream(f.filename or "song", f.file)
            results.append({"name": r.name, "status": r.status, "song": r.song_id})
        return {"results": results}

    # --- playback --------------------------------------------------------------------------------

    @api.get("/api/queue")
    def queue_state() -> dict[str, Any]:
        return {"queue": _queue(c.player.state()), "mode": c.player.mode}

    @api.post("/api/queue")
    async def queue_play(request: Request) -> Any:
        body = await request.json()
        start = body.get("start")
        if body.get("expr") is not None:
            # A combination that isn't saved (SEMANTICS §4): it only becomes the queue.
            try:
                songs = c.catalog.playable_expression(decode_expr(body["expr"]))
            except (FormatError, KeyError, TypeError, ValueError):
                return _error(400, "malformed", message="bad expression")
            list_id = ""
        else:
            list_id = str(body.get("list") or ALL)
            songs = c.catalog.playable(list_id)
        try:
            return {"queue": _queue(c.player.play(list_id, songs, start))}
        except NothingToPlay:
            return _error(409, "nothing_to_play", list=list_id)

    @api.post("/api/queue/{step}")
    def queue_step(step: str) -> Any:
        moves = {"next": c.player.next, "previous": c.player.previous, "ended": c.player.ended}
        if step not in moves:
            raise HTTPException(404)
        try:
            return {"queue": _queue(moves[step]())}
        except NothingToPlay:
            return _error(409, "nothing_to_play", list="")

    @api.put("/api/queue/mode")
    async def queue_mode(request: Request) -> Any:
        body = await request.json()
        try:
            state = c.player.set_mode(str(body.get("mode")))
        except ValueError:
            return _error(400, "malformed", message="unknown play mode")
        return {"queue": _queue(state), "mode": c.player.mode}

    @api.post("/api/player/listened")
    async def listened(request: Request) -> Any:
        """The page heard a song long enough to count a listen (SEMANTICS §15)."""
        song_id = (await request.json()).get("songId")
        if not isinstance(song_id, str) or c.catalog.song(song_id) is None:
            return _error(404, "no_song")
        c.plays.record(song_id, int(time.time() * 1000))
        return {"ok": True}

    @api.get("/audio/{song_id}")
    def audio(song_id: str) -> FileResponse:
        key = c.catalog.local_file(song_id)
        if key is None or not os.path.isfile(key):
            raise HTTPException(404)
        return FileResponse(
            key, media_type=mime_type(extension(key)), headers={"Cache-Control": "no-cache"}
        )

    @api.get("/cover/{song_id}")
    async def cover(song_id: str) -> Any:
        """The song's embedded cover as a JPEG; 404 when it has none (the page keeps
        the icon), or when its file isn't on this PC yet (asked again later)."""
        if not _safe_id(song_id):
            raise HTTPException(404)
        key = c.catalog.local_file(song_id)
        async with c.covers_lock:
            result = await asyncio.to_thread(c.covers.produce, song_id, key)
        if result is CoverResult.COVER:
            return FileResponse(
                c.covers.path(song_id),
                media_type="image/jpeg",
                headers={"Cache-Control": COVER_CACHE},
            )
        cache = NO_COVER_CACHE if result is CoverResult.NONE else "no-store"
        return JSONResponse({"error": "no_cover"}, 404, headers={"Cache-Control": cache})

    # --- downloads from YouTube (PC only, the New tab) ----------------------------------------

    @api.get("/api/downloads")
    def downloads() -> dict[str, Any]:
        return {"jobs": [j.to_json() for j in c.downloads.jobs()]}

    @api.post("/api/downloads")
    async def download(request: Request) -> Any:
        body = await request.json()
        try:
            job = c.downloads.start(str(body.get("url") or ""))
        except DownloadError as e:
            return _error(400, "bad_link", message=str(e))
        return job.to_json()

    @api.post("/api/downloads/{job_id}/ok")
    def download_ok(job_id: int) -> dict[str, Any]:
        c.downloads.dismiss(job_id)
        return downloads()

    @api.delete("/api/downloads/{job_id}")
    async def download_delete(job_id: int) -> Any:
        try:
            await c.downloads.delete(job_id)
        except DownloadError as e:
            return _error(409, "in_library", message=str(e))
        return downloads()

    # --- volume normalization levels (SEMANTICS §14) ------------------------------------------

    @api.get("/api/levels")
    def levels() -> dict[str, Any]:
        return {"songs": {k: v.to_json() for k, v in c.levels.all().items()}}

    @api.get("/api/levels/{song_id}/source")
    async def level_source(song_id: str) -> Any:
        """The sample rate to decode the song at, so the page measures the samples
        as they are in the file (no resampling)."""
        key = c.catalog.local_file(song_id)
        if key is None:
            raise HTTPException(404)
        return {"sampleRate": await asyncio.to_thread(sample_rate, Path(key))}

    @api.put("/api/levels/{song_id}")
    async def put_levels(song_id: str, request: Request) -> Any:
        if not _safe_id(song_id):
            return _error(400, "malformed", message="bad song id")
        found = Levels.from_json(await request.json())
        if found is None:
            return _error(400, "malformed", message="bad levels")
        c.levels.put(song_id, found)
        return found.to_json()

    # --- settings and sync -----------------------------------------------------------------------

    @api.get("/api/settings")
    def settings() -> dict[str, Any]:
        s = c.settings.load()
        return {
            "playMode": s.play_mode,
            "lastTimerMinutes": s.last_timer_minutes,
            "musicFolder": c.config.music_folder,
            "appVolume": s.app_volume,
            "volumeBoost": s.volume_boost,
            "volumeSlider": s.volume_slider,
            "normalization": s.normalization,
            "playlistSizeRoot": s.playlist_size_root,
        }

    @api.put("/api/settings")
    async def put_settings(request: Request) -> Any:
        body = await request.json()
        minutes = body.get("lastTimerMinutes")
        if minutes is not None:
            if not isinstance(minutes, int) or not 0 < minutes <= 24 * 60:
                return _error(400, "malformed", message="minutes out of range")
            c.settings.update(last_timer_minutes=minutes)
        changes: dict[str, Any] = {}
        for key, field in (("volumeBoost", "volume_boost"), ("volumeSlider", "volume_slider")):
            if key in body:
                if not isinstance(body[key], bool):
                    return _error(400, "malformed", message=f"{key} must be true or false")
                changes[field] = body[key]
        if "normalization" in body:
            if body["normalization"] not in NORMALIZATIONS:
                return _error(400, "malformed", message="unknown normalization")
            changes["normalization"] = body["normalization"]
        if "appVolume" in body:
            volume = body["appVolume"]
            boost = changes.get("volume_boost", c.settings.load().volume_boost)
            if (
                not isinstance(volume, int)
                or isinstance(volume, bool)
                or not 0 <= volume <= max_app_volume(boost)
            ):
                return _error(400, "malformed", message="volume out of range")
            changes["app_volume"] = volume
        if "playlistSizeRoot" in body:
            root = body["playlistSizeRoot"]
            if (
                not isinstance(root, int | float)
                or isinstance(root, bool)
                or not MIN_SIZE_ROOT <= root <= MAX_SIZE_ROOT
                or clamp_size_root(root) != root
            ):
                return _error(
                    400, "malformed", message="playlistSizeRoot must be 1 to 5 in steps of 0.5"
                )
            changes["playlist_size_root"] = float(root)
        if changes:
            before = c.settings.load().playlist_size_root
            c.settings.update(**changes)
            if c.settings.load().playlist_size_root != before:
                c.playlist_order_changed()
        folder = body.get("musicFolder")
        if folder is not None:
            problem = await asyncio.to_thread(_check_folder, folder)
            if problem:
                return _error(400, "bad_folder", message=problem)
            c.set_music_folder(str(Path(folder).expanduser().resolve()))
        return settings()

    @api.get("/api/sync")
    def sync_status() -> dict[str, Any]:
        s = c.sync.status
        return {"state": s.state, "lastSyncAt": s.last_sync_at, "error": s.error}

    @api.post("/api/sync/on")
    async def sync_on() -> dict[str, Any]:
        asyncio.create_task(c.sync.enable())  # the sign-in waits for the browser
        return sync_status()

    @api.post("/api/sync/off")
    def sync_off() -> dict[str, Any]:
        c.sync.disable()
        return sync_status()

    @api.post("/api/sync/now")
    def sync_now() -> dict[str, Any]:
        c.sync.request()
        return sync_status()

    @api.post("/api/sync/signin")
    async def sync_sign_in() -> dict[str, Any]:
        asyncio.create_task(c.sync.sign_in_again())
        return sync_status()

    return api


def _safe_id(song_id: str) -> bool:
    """Song ids name files in covers/; refuse anything that could leave the folder."""
    return 0 < len(song_id) <= 128 and all(ch.isalnum() or ch in "-_" for ch in song_id)


def _fill_meta(c: Container, body: dict[str, Any]) -> None:
    """The page marks songs by id only; the metadata comes from the New file's tags,
    or for a song marked before, from the library."""

    def meta_of(song: Any) -> Any:
        meta = c.catalog.candidate_meta(str(song))
        if meta is None:
            info = c.catalog.view.songs.get(str(song))
            meta = info.meta if info is not None else None
        return encode_meta(meta) if meta is not None else None

    if body.get("type") == "markSong" and "meta" not in body:
        meta = meta_of(body.get("song"))
        if meta is not None:
            body["meta"] = meta
    if body.get("type") == "addSongs" and isinstance(body.get("songs"), list):
        for entry in body["songs"]:
            if isinstance(entry, dict) and not entry.get("meta"):
                meta = meta_of(entry.get("song"))
                if meta is not None:
                    entry["meta"] = meta


def _check_folder(folder: Any) -> str:
    """Why a music folder can't be used, or "" if it can (it is created if missing)."""
    if not isinstance(folder, str) or not folder.strip():
        return "Choose a folder."
    path = Path(folder).expanduser()
    if not path.is_absolute():
        return "Give the full path, e.g. C:\\Users\\You\\Music."
    try:
        path.mkdir(parents=True, exist_ok=True)
    except OSError as e:
        return f"The folder can't be created: {e.strerror or e}"
    return "" if path.is_dir() else "That is not a folder."
