"""Turns sync on and off, decides when it runs and reports its status (SYNC §6).
The PC's counterpart of Android's `SyncController.kt`: a sync 3 s after the
last local change, and a pull every 30 s while the server runs. Failures are
retried on the next tick and shown on the Settings page word for word."""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

from ..data.settings import SettingsFile
from ..library.play_counts import PlayCounts
from ..library.store import LibraryStore
from .drive import SignInRequiredError
from .engine import SyncOutcome
from .state import SyncStateFile

log = logging.getLogger(__name__)

PUSH_DELAY_S = 3.0
PULL_INTERVAL_S = 30.0
MAX_ROUNDS = 3

OFF = "off"
SIGNING_IN = "signing_in"
RUNNING = "running"
IDLE = "idle"
FAILED = "failed"
NEEDS_SIGN_IN = "needs_sign_in"
NEEDS_APP_UPDATE = "needs_app_update"


@dataclass(frozen=True)
class SyncStatus:
    state: str
    last_sync_at: int = 0
    """Milliseconds since the epoch; 0 if no sync has finished yet."""
    error: str = ""
    """What went wrong, as Drive or Google said it."""


class Engine(Protocol):
    async def sync(self) -> SyncOutcome: ...


class Auth(Protocol):
    def check_client(self) -> None: ...

    async def sign_in(self) -> None: ...

    def sign_out(self) -> None: ...


class SyncController:
    def __init__(
        self,
        settings: SettingsFile,
        library: LibraryStore,
        state_file: SyncStateFile,
        auth: Auth,
        engine: Engine,
        clock: Callable[[], float] = time.time,
        plays: PlayCounts | None = None,
    ) -> None:
        self._settings = settings
        self._library = library
        self._plays = plays
        self._state_file = state_file
        self._auth = auth
        self._engine = engine
        self._clock = clock
        s = settings.load()
        self.status = SyncStatus(IDLE, s.last_sync_at) if s.sync_enabled else SyncStatus(OFF)
        self._wake = asyncio.Event()
        self._push_handle: asyncio.TimerHandle | None = None
        self._listeners: list[Callable[[], None]] = []
        library.on_local_change(self._local_change)

    @property
    def enabled(self) -> bool:
        return self._settings.load().sync_enabled

    def on_status(self, listener: Callable[[], None]) -> None:
        self._listeners.append(listener)

    def _set(self, status: SyncStatus) -> None:
        self.status = status
        for listener in self._listeners:
            listener()

    # --- switch ----------------------------------------------------------------------------------

    async def enable(self) -> None:
        """The switch turned on: Google sign-in, then sync. Goes back off if sign-in fails."""
        self._set(SyncStatus(SIGNING_IN))
        try:
            await self._auth.sign_in()
        except Exception as e:  # noqa: BLE001 — every reason is shown on the page
            log.warning("sign-in failed: %s", e)
            self._set(SyncStatus(OFF, error=str(e) or type(e).__name__))
            return
        s = self._settings.update(sync_enabled=True)
        self._set(SyncStatus(IDLE, s.last_sync_at))
        self.request()

    async def sign_in_again(self) -> None:
        """ "Sign in with Google" after Google asked again; sync stays on."""
        try:
            await self._auth.sign_in()
        except Exception as e:  # noqa: BLE001
            self._set(SyncStatus(NEEDS_SIGN_IN, self.status.last_sync_at, str(e)))
            return
        self.request()

    def disable(self) -> None:
        """Stops syncing and forgets Drive on this PC. Local songs, playlists and files stay."""
        self._settings.update(sync_enabled=False, last_sync_at=0)
        self._auth.sign_out()
        self._state_file.clear()
        if self._plays is not None:
            self._plays.forget_drive()
        self._set(SyncStatus(OFF))

    # --- scheduling ------------------------------------------------------------------------------

    def request(self) -> None:
        """Syncs soon ("Sync now", after a change, every 30 s)."""
        self._wake.set()

    def _local_change(self) -> None:
        if not self.enabled:
            return
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            return
        if self._push_handle is not None:
            self._push_handle.cancel()
        self._push_handle = loop.call_later(PUSH_DELAY_S, self.request)

    async def run_forever(self) -> None:
        while True:
            try:
                await asyncio.wait_for(self._wake.wait(), PULL_INTERVAL_S)
            except TimeoutError:
                pass
            self._wake.clear()
            if self.enabled and self.status.state != SIGNING_IN:
                await self.run()

    async def run(self) -> None:
        """Runs one sync (a few rounds if changes were made meanwhile)."""
        last = self._settings.load().last_sync_at
        self._set(SyncStatus(RUNNING, last))
        try:
            for _ in range(MAX_ROUNDS):
                outcome = await self._engine.sync()
                if outcome is not SyncOutcome.DONE or not self._library.pending_ops():
                    break
            if outcome is SyncOutcome.NEEDS_APP_UPDATE:
                self._set(SyncStatus(NEEDS_APP_UPDATE, last))
                return
            s = self._settings.update(last_sync_at=int(self._clock() * 1000))
            self._set(SyncStatus(IDLE, s.last_sync_at))
        except SignInRequiredError as e:
            self._set(SyncStatus(NEEDS_SIGN_IN, last, str(e)))
        except OSError as e:
            log.warning("sync failed: %s", e)
            self._set(SyncStatus(FAILED, last, str(e) or type(e).__name__))
        except Exception as e:  # noqa: BLE001 — a bug must show, not stop syncing for good
            log.exception("sync failed")
            self._set(SyncStatus(FAILED, last, f"{type(e).__name__}: {e}"))
