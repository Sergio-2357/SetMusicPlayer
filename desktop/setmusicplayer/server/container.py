"""Creates and wires every service once (the PC's counterpart of Android's AppContainer)."""

from __future__ import annotations

import asyncio
import contextlib
import logging
import socket
from pathlib import Path

from ..core.rng import SecureRandomSource
from ..data.auth import GoogleAuth
from ..data.drive import DriveRest
from ..data.levels import LevelsFile
from ..data.paths import AppPaths
from ..data.settings import Config, ConfigFile, SettingsFile
from ..library.catalog import Catalog
from ..library.covers import Covers
from ..library.file_index import FileIndex
from ..library.importer import Importer
from ..library.music_folder import MusicFolder
from ..library.play_counts import PlayCounts
from ..library.store import LibraryStore
from ..library.watcher import FolderWatcher
from ..library.youtube import Downloads, Fetcher
from ..sync.audio import AudioSync
from ..sync.controller import SyncController
from ..sync.drive import Drive
from ..sync.engine import SyncEngine
from ..sync.state import SyncStateFile
from .events import DOWNLOADS, LIBRARY, SYNC, EventHub
from .player import Player

log = logging.getLogger(__name__)

PLATFORM = "pc"


def device_name() -> str:
    return socket.gethostname() or "PC"


class Container:
    def __init__(
        self,
        paths: AppPaths,
        drive: Drive | None = None,
        auth: GoogleAuth | None = None,
        background: bool = True,
        fetcher: Fetcher | None = None,
    ) -> None:
        """`drive`, `auth` and `fetcher` (YouTube) replace the real ones in tests;
        `background=False` starts no loops."""
        self.paths = paths
        self.background = background
        self.config_file = ConfigFile(paths.config)
        self.config: Config = self.config_file.load()
        self.settings = SettingsFile(paths.settings)
        self.events = EventHub()

        name = device_name()
        self.store = LibraryStore(paths, name, rng=SecureRandomSource())
        self.index = FileIndex(paths.file_index)
        self.watcher = FolderWatcher(MusicFolder(Path(self.config.music_folder)), self.index)
        self.importer = Importer(self.watcher, self.store, paths.root / "incoming")
        self.player = Player(self.settings)
        self.levels = LevelsFile(paths.levels)
        self.plays = PlayCounts(paths.plays)
        self.covers = Covers(paths.covers)
        self.downloads = Downloads(
            self.watcher, lambda: self.store.view, paths.root / "incoming", fetcher=fetcher
        )
        self.covers_lock = asyncio.Lock()
        """Covers are read one at a time, like Android's single worker."""

        self.auth = auth or GoogleAuth(paths.client_secret, paths.token)
        self.drive: Drive = drive or DriveRest(self.auth)
        audio = AudioSync(self.drive, lambda: self.store.view, self.watcher, self.watcher.scan)
        self.sync_state = SyncStateFile(paths.sync)
        self.engine = SyncEngine(
            self.drive, self.store, self.sync_state, name, PLATFORM, audio, plays=self.plays
        )
        self.sync = SyncController(
            self.settings, self.store, self.sync_state, self.auth, self.engine, plays=self.plays
        )

        self._catalog: Catalog | None = None
        self._tasks: list[asyncio.Task[None]] = []

    # --- lifecycle -------------------------------------------------------------------------------

    def start(self) -> None:
        """Loads everything and starts the background loops (on the running event loop)."""
        self.store.load()
        self.index.load()
        self.store.on_view(self._library_changed)
        self.index.on_change(self._library_changed)
        self.plays.on_change(self._library_changed)  # the playlist order follows listens
        self.watcher.on_progress(lambda: self.events.publish(LIBRARY))
        self.sync.on_status(lambda: self.events.publish(SYNC))
        self.downloads.on_change(lambda: self.events.publish(DOWNLOADS))
        if self.background:
            self._tasks = [
                asyncio.create_task(self.watcher.run_forever()),
                asyncio.create_task(self.sync.run_forever()),
            ]
            if self.sync.enabled:
                self.sync.request()

    async def stop(self) -> None:
        for task in self._tasks:
            task.cancel()
        for task in self._tasks:
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await task
        self.store.flush()
        self.index.save()
        aclose = getattr(self.drive, "aclose", None)
        if aclose is not None:
            await aclose()

    # --- shared state ----------------------------------------------------------------------------

    @property
    def catalog(self) -> Catalog:
        """Rebuilt only when the library or the file index changed."""
        if self._catalog is None:
            self._catalog = Catalog(
                self.store.view,
                self.index.entries,
                self.plays.weights(self.store.device_id),
                self.settings.load().playlist_size_root,
            )
        return self._catalog

    def _library_changed(self) -> None:
        self._catalog = None
        self.events.publish(LIBRARY)

    def playlist_order_changed(self) -> None:
        """The playlist order's setting changed: the page lists them again."""
        self._library_changed()

    def set_music_folder(self, folder: str) -> None:
        """Switches to another music folder and rescans it."""
        self.config = Config(self.config.port, folder)
        self.config_file.save(self.config)
        self.watcher.folder = MusicFolder(Path(folder))
        if self.background:
            asyncio.create_task(self.watcher.scan())
