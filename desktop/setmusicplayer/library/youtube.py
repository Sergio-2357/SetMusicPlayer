"""Downloading a song from a YouTube link (PC only, in the New tab).

The audio is the best **real** m4a stream the video has: the AAC track YouTube
serves, saved as it is. Nothing is converted, so the file is never a re-encode
dressed up at a higher bitrate (SEMANTICS: audio is never re-encoded). A video
with no m4a audio is refused rather than converted.

The video's thumbnail becomes the song's cover: black bars trimmed, cropped to
a centered square and embedded as a JPEG (a missing thumbnail is no error).

Steps: download into a temp folder → write title/artist/cover tags → fingerprint →
if the same audio is already on this PC or in the library, say so and keep
nothing → otherwise move it into the music folder, where it shows up under New,
and the page plays it so the user can check it: **OK** keeps it, **Delete**
removes it (a wrong link).

The kept file is the user's own (`owner: user`): it is a New song they chose
to keep, like a file they copied into the folder themselves, so the app never
deletes it on its own.
"""

from __future__ import annotations

import asyncio
import io
import itertools
import logging
import shutil
import tempfile
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

from ..core.fingerprint import fingerprint_file
from ..core.view import LibraryView
from .file_index import FileOwner
from .music_folder import safe_file_name
from .watcher import FolderWatcher

log = logging.getLogger(__name__)

# Job states.
DOWNLOADING = "downloading"
CHECKING = "checking"
REVIEW = "review"
"""In the music folder and playing: waits for OK or Delete."""
DUPLICATE = "duplicate"
"""The same audio is already here; nothing was kept."""
FAILED = "failed"

ON_PC = "new"
"""A duplicate's place: a file in the music folder that isn't in the library."""
IN_LIBRARY = "library"

# The best m4a (AAC) audio-only stream, as served. YouTube's "-drc" variants
# are dynamic-range-compressed copies of the same track, so they come last.
FORMAT = "bestaudio[ext=m4a][acodec^=mp4a][format_id!*=drc]/bestaudio[ext=m4a][acodec^=mp4a]"


class DownloadError(Exception):
    """A message for the user."""


@dataclass(frozen=True)
class Fetched:
    path: Path
    title: str
    artist: str
    codec: str
    """e.g. "mp4a.40.2"."""
    bitrate_kbps: int | None
    cover: bytes | None = None
    """The video's thumbnail as it was downloaded (any format Pillow reads)."""


class Fetcher(Protocol):
    def fetch(self, url: str, folder: Path, progress: Callable[[float | None], None]) -> Fetched:
        """Downloads `url`'s audio into `folder` (blocking). Raises DownloadError."""
        ...


@dataclass
class Job:
    id: int
    url: str
    state: str = DOWNLOADING
    progress: float | None = None
    """0..1 while downloading, when the size is known."""
    title: str = ""
    artist: str = ""
    codec: str = ""
    bitrate_kbps: int | None = None
    song_id: str | None = None
    duplicate_of: dict[str, str] | None = None
    """{"song", "title", "artist", "where": "library" | "new"}."""
    error: str = ""
    file_key: str | None = field(default=None, repr=False)

    def to_json(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "url": self.url,
            "state": self.state,
            "progress": self.progress,
            "title": self.title,
            "artist": self.artist,
            "codec": self.codec,
            "bitrateKbps": self.bitrate_kbps,
            "song": self.song_id,
            "duplicateOf": self.duplicate_of,
            "error": self.error,
        }


class Downloads:
    """The page's download jobs. Runs on the event loop; blocking work in threads."""

    def __init__(
        self,
        watcher: FolderWatcher,
        view: Callable[[], LibraryView],
        temp_dir: Path,
        fetcher: Fetcher | None = None,
    ) -> None:
        self._watcher = watcher
        self._view = view
        self._temp_dir = temp_dir
        self._fetcher = fetcher
        self._jobs: dict[int, Job] = {}
        self._ids = itertools.count(1)
        self._one_at_a_time = asyncio.Lock()
        self._listeners: list[Callable[[], None]] = []
        self._tasks: set[asyncio.Task[None]] = set()

    def on_change(self, listener: Callable[[], None]) -> None:
        self._listeners.append(listener)

    def jobs(self) -> list[Job]:
        return list(self._jobs.values())

    def start(self, url: str) -> Job:
        url = url.strip()
        if not url.lower().startswith(("http://", "https://")):
            raise DownloadError("Paste a link that starts with https://")
        job = Job(next(self._ids), url)
        self._jobs[job.id] = job
        task = asyncio.get_running_loop().create_task(self._run(job))
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)
        self._changed()
        return job

    def dismiss(self, job_id: int) -> None:
        """OK: keeps the file (if any) and forgets the job."""
        if self._jobs.pop(job_id, None) is not None:
            self._changed()

    async def delete(self, job_id: int) -> None:
        """Delete: removes the downloaded file (a wrong link). Refused once the
        song was added to the library: then it is deleted like any song."""
        job = self._jobs.get(job_id)
        if job is None:
            return
        if job.state == REVIEW and job.file_key is not None:
            if job.song_id is not None and self._view().is_marked(job.song_id):
                raise DownloadError("It was added to your library already.")
            key = job.file_key
            async with self._watcher.lock:
                await asyncio.to_thread(self._watcher.folder.delete, key)
                self._watcher.index.remove(key)
        self._jobs.pop(job_id, None)
        self._changed()

    async def wait_idle(self) -> None:
        """For tests: waits for every running job."""
        while self._tasks:
            await asyncio.gather(*list(self._tasks), return_exceptions=True)

    # --- internals -------------------------------------------------------------------------------

    def _changed(self) -> None:
        for listener in self._listeners:
            listener()

    async def _run(self, job: Job) -> None:
        loop = asyncio.get_running_loop()
        last = [0.0]

        def progress(fraction: float | None) -> None:  # called from the download thread
            now = time.monotonic()
            if now - last[0] < 0.25 and fraction not in (None, 1.0):
                return
            last[0] = now
            loop.call_soon_threadsafe(self._set_progress, job, fraction)

        async with self._one_at_a_time:
            self._temp_dir.mkdir(parents=True, exist_ok=True)
            work = Path(tempfile.mkdtemp(prefix="download-", dir=self._temp_dir))
            try:
                fetched = await asyncio.to_thread(self._fetch, job.url, work, progress)
                job.title, job.artist = fetched.title, fetched.artist
                job.codec, job.bitrate_kbps = fetched.codec, fetched.bitrate_kbps
                job.state, job.progress = CHECKING, None
                self._changed()
                song_id = await asyncio.to_thread(_tag_and_fingerprint, fetched)
                job.song_id = song_id
                duplicate = self._duplicate(song_id)
                if duplicate is not None:
                    job.state, job.duplicate_of = DUPLICATE, duplicate
                else:
                    job.file_key = await self._keep(fetched, song_id)
                    job.state = REVIEW
            except DownloadError as e:
                job.state, job.error = FAILED, str(e)
            except Exception as e:  # noqa: BLE001 — shown to the user, details in the log
                log.exception("download of %s failed", job.url)
                job.state, job.error = FAILED, f"The download failed: {e}"
            finally:
                await asyncio.to_thread(shutil.rmtree, work, True)
            self._changed()

    def _fetch(self, url: str, folder: Path, progress: Callable[[float | None], None]) -> Fetched:
        fetcher = self._fetcher or YtDlpFetcher()
        return fetcher.fetch(url, folder, progress)

    def _set_progress(self, job: Job, fraction: float | None) -> None:
        if job.state == DOWNLOADING:
            job.progress = fraction
            self._changed()

    def _duplicate(self, song_id: str) -> dict[str, str] | None:
        """The song with the same audio, if this PC or the library has it already."""
        view = self._view()
        song = view.songs.get(song_id)
        if view.is_marked(song_id) and song is not None and song.meta is not None:
            return {
                "song": song_id,
                "title": song.meta.title,
                "artist": song.meta.artist,
                "where": IN_LIBRARY,
            }
        files = self._watcher.index.files_of(song_id)
        if files:
            f = files[0]
            return {"song": song_id, "title": f.title or f.name, "artist": f.artist, "where": ON_PC}
        return None

    async def _keep(self, fetched: Fetched, song_id: str) -> str:
        name = safe_file_name(
            f"{fetched.artist} - {fetched.title}" if fetched.artist else fetched.title or "Song",
            "m4a",
        )
        async with self._watcher.lock:
            with open(fetched.path, "rb") as f:
                scanned = await asyncio.to_thread(self._watcher.folder.copy_in, f, name)
            self._watcher.index.add_file(scanned, song_id, FileOwner.USER)
        return scanned.key


def _tag_and_fingerprint(fetched: Fetched) -> str:
    """Writes title and artist into the m4a (the audio data is untouched, so the
    songId doesn't depend on them) and returns the songId."""
    from mutagen.mp4 import MP4, MP4Cover

    audio = MP4(fetched.path)
    if audio.tags is None:
        audio.add_tags()
    assert audio.tags is not None
    audio.tags["\xa9nam"] = [fetched.title]
    if fetched.artist:
        audio.tags["\xa9ART"] = [fetched.artist]
    cover = square_cover(fetched.cover) if fetched.cover else None
    if cover:
        audio.tags["covr"] = [MP4Cover(cover, imageformat=MP4Cover.FORMAT_JPEG)]
    audio.save()
    return fingerprint_file(str(fetched.path))


COVER_MAX_PX = 1200
"""Largest cover kept in the file (the page's covers are shrunk again, covers.py)."""


def square_cover(image: bytes) -> bytes | None:
    """A thumbnail as a square JPEG cover: black bars (letterboxing) trimmed,
    then the centered square. None if the picture can't be read."""
    from PIL import Image

    try:
        with Image.open(io.BytesIO(image)) as img:
            img = img.convert("RGB")
            bars = img.convert("L").point(lambda v: 255 if v > 24 else 0).getbbox()
            # Only trim real bars: a dark picture keeps its size.
            if bars and bars[2] - bars[0] >= img.width / 2 and bars[3] - bars[1] >= img.height / 2:
                img = img.crop(bars)
            side = min(img.size)
            left, top = (img.width - side) // 2, (img.height - side) // 2
            img = img.crop((left, top, left + side, top + side))
            if side > COVER_MAX_PX:
                img = img.resize((COVER_MAX_PX, COVER_MAX_PX), Image.Resampling.LANCZOS)
            out = io.BytesIO()
            img.save(out, "JPEG", quality=90)
            return out.getvalue()
    except Exception:  # noqa: BLE001 — a broken thumbnail is no cover
        return None


# --- yt-dlp ---------------------------------------------------------------------------------------


def song_names(info: dict[str, Any]) -> tuple[str, str]:
    """Title and artist from the video's metadata: YouTube Music's own fields
    first, then "Artist - Title" video titles, then the channel name."""
    title = str(info.get("track") or "").strip()
    artist = str(info.get("artist") or info.get("creator") or "").strip()
    if not title:
        title = str(info.get("title") or "").strip()
        if not artist and " - " in title:
            artist, title = (part.strip() for part in title.split(" - ", 1))
    if not artist:
        artist = str(info.get("channel") or info.get("uploader") or "").strip()
        artist = artist.removesuffix(" - Topic").strip()
    return title or "Untitled", artist


class _Logger:
    def debug(self, msg: str) -> None:
        log.debug("yt-dlp: %s", msg)

    def info(self, msg: str) -> None:
        log.debug("yt-dlp: %s", msg)

    def warning(self, msg: str) -> None:
        log.info("yt-dlp: %s", msg)

    def error(self, msg: str) -> None:
        log.warning("yt-dlp: %s", msg)


class YtDlpFetcher:
    """Downloads with yt-dlp. Its JavaScript runtime (deno, for YouTube) and
    ffmpeg (only to fix the container: stream copy, no re-encoding) come from
    pip packages, so `pip install -r requirements.txt` is all it needs."""

    _lock = threading.Lock()

    def fetch(self, url: str, folder: Path, progress: Callable[[float | None], None]) -> Fetched:
        try:
            import yt_dlp
        except ImportError as e:
            raise DownloadError(
                "yt-dlp isn't installed: run python -m pip install -r requirements.txt"
            ) from e

        def hook(d: dict[str, Any]) -> None:
            if d.get("status") == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate")
                done = d.get("downloaded_bytes")
                progress(min(done / total, 1.0) if total and done is not None else None)

        options: dict[str, Any] = {
            "format": FORMAT,
            "noplaylist": True,
            "outtmpl": {"default": str(folder / "%(id)s.%(ext)s")},
            "progress_hooks": [hook],
            "logger": _Logger(),
            "quiet": True,
            "noprogress": True,
            "overwrites": True,
            "windowsfilenames": True,
            **_tools(),
        }
        with self._lock, yt_dlp.YoutubeDL(options) as ydl:
            try:
                info = ydl.extract_info(url, download=False)
                if info is None:
                    raise DownloadError("Nothing to download at that link.")
                if info.get("_type") in ("playlist", "multi_video"):
                    raise DownloadError("That's a playlist. Paste the link of one video.")
                info = ydl.process_ie_result(info, download=True)
            except yt_dlp.utils.YoutubeDLError as e:
                raise DownloadError(_explain(str(e))) from e
            cover = _thumbnail(ydl, info)
        downloads = info.get("requested_downloads") or []
        path = Path(downloads[0]["filepath"]) if downloads else None
        if path is None or not path.exists():
            raise DownloadError("The download didn't produce a file.")
        title, artist = song_names(info)
        abr = info.get("abr")
        return Fetched(
            path=path,
            title=title,
            artist=artist,
            codec=str(info.get("acodec") or ""),
            bitrate_kbps=round(abr) if isinstance(abr, int | float) else None,
            cover=cover,
        )


def _thumbnail(ydl: Any, info: dict[str, Any]) -> bytes | None:
    """The best thumbnail that downloads (yt-dlp lists them worst first, and
    the biggest ones don't exist for every video); None if none does."""
    urls = [t["url"] for t in reversed(info.get("thumbnails") or []) if t.get("url")]
    if not urls and info.get("thumbnail"):
        urls = [info["thumbnail"]]
    for url in urls[:4]:
        try:
            with ydl.urlopen(url) as r:
                data = r.read()
            if data:
                return data
        except Exception as e:  # noqa: BLE001 — try the next one
            log.info("thumbnail %s: %s", url, e)
    return None


def _tools() -> dict[str, Any]:
    """ffmpeg and deno from their pip packages, when installed."""
    out: dict[str, Any] = {}
    try:
        import imageio_ffmpeg

        out["ffmpeg_location"] = imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:  # noqa: BLE001 — then yt-dlp looks for ffmpeg on PATH
        pass
    try:
        import deno

        out["js_runtimes"] = {"deno": {"path": deno.find_deno_bin()}}
    except Exception:  # noqa: BLE001 — then yt-dlp looks for deno on PATH
        pass
    return out


def _explain(message: str) -> str:
    text = message.removeprefix("ERROR: ").strip()
    if "Requested format is not available" in text:
        return (
            "This video has no m4a audio. Nothing is converted from another format,"
            " so nothing was downloaded."
        )
    if "Unsupported URL" in text:
        return "That link isn't a video yt-dlp can download."
    if "Sign in to confirm" in text:
        return "YouTube wants a signed-in account for this video, so it can't be downloaded."
    return text or "The download failed."
