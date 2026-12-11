"""Owns the library state (SYNC §1). Every method runs on the event loop, so
there are no locks; everyone else reads immutable `LibraryView`s.

Write path: command → ops → outbox (fsync) → state → new view → debounced save.
"""

from __future__ import annotations

import asyncio
import logging
from collections.abc import Callable

from ..core.clock import HlcClock, wall_clock_millis
from ..core.codec import decode_state_file, encode_state_file
from ..core.commands import Command, Commands
from ..core.conflicts import resolve
from ..core.merge import apply_ops, copy_state, merge_state
from ..core.model import LibraryState, Op
from ..core.rng import RandomSource, SecureRandomSource
from ..core.view import LibraryView
from ..data.device import DeviceInfo, load_or_create_device
from ..data.files import OutboxFile, read_json, write_json
from ..data.paths import AppPaths

log = logging.getLogger(__name__)

Listener = Callable[[], None]


class LibraryStore:
    def __init__(
        self,
        paths: AppPaths,
        device_name: str,
        wall: Callable[[], int] = wall_clock_millis,
        rng: RandomSource | None = None,
        save_delay_s: float = 2.0,
    ) -> None:
        self._paths = paths
        self._device_name = device_name
        self._wall = wall
        self._rng = rng or SecureRandomSource()
        self._save_delay_s = save_delay_s
        self._outbox = OutboxFile(paths.outbox)
        self._state = LibraryState()
        self._view: LibraryView | None = None
        self._save_handle: asyncio.TimerHandle | None = None
        self._view_listeners: list[Listener] = []
        self._local_listeners: list[Listener] = []

    def load(self) -> None:
        """Loads state.json, then re-applies the outbox (SYNC §1). Call once at startup."""
        self._device = load_or_create_device(self._paths.device, self._device_name, self._rng)
        try:
            obj = read_json(self._paths.state)
            self._state = decode_state_file(obj) if obj is not None else LibraryState()
        except (ValueError, KeyError, TypeError):
            # Keep the damaged file for inspection; the outbox and Drive rebuild the state.
            log.exception("state.json is damaged")
            self._paths.state.replace(self._paths.state.with_name("state.corrupt.json"))
            self._state = LibraryState()
        self._clock = HlcClock(self._device.device_id, self._wall, self._device.last_hlc)
        pending = self._outbox.read_all()
        apply_ops(self._state, pending)
        for op in pending:
            self._clock.observe(op.c)
        self._commands = Commands(self._clock, self._rng)
        self._publish()

    # --- reading ---------------------------------------------------------------------------------

    @property
    def view(self) -> LibraryView:
        if self._view is None:
            raise RuntimeError("library not loaded")
        return self._view

    @property
    def device_id(self) -> str:
        return self._device.device_id

    @property
    def device_name(self) -> str:
        return self._device.name

    def on_view(self, listener: Listener) -> None:
        """Called after every change of the view (local or merged)."""
        self._view_listeners.append(listener)

    def on_local_change(self, listener: Listener) -> None:
        """Called after every local change (the sync scheduler listens to it)."""
        self._local_listeners.append(listener)

    # --- local changes ---------------------------------------------------------------------------

    def execute(self, command: Command) -> list[Op]:
        """Runs a command; raises `CommandError` if it is not valid now."""
        ops = self._commands.execute(self.view, command)
        if ops:
            self._outbox.append(ops)
            apply_ops(self._state, ops)
            self._publish()
            self._schedule_save()
            for listener in self._local_listeners:
                listener()
        return ops

    def flush(self) -> None:
        """Saves immediately (at shutdown)."""
        if self._view is None:
            return
        if self._save_handle is not None:
            self._save_handle.cancel()
            self._save_handle = None
        self._save_now()

    # --- sync (SYNC §3): the sync engine's only way in -----------------------------------------

    def pending_ops(self) -> list[Op]:
        """Local ops not yet uploaded, oldest first."""
        return self._outbox.read_all()

    def mark_pushed(self, count: int) -> None:
        """Removes the first `count` outbox ops once they are safely on Drive."""
        self._outbox.remove_first(count)

    def merge_remote(self, ops: list[Op]) -> None:
        """Merges another device's ops. Applying an op twice is harmless."""
        if not ops:
            return
        apply_ops(self._state, ops)
        for op in ops:
            self._clock.observe(op.c)
        self._publish()
        self._schedule_save()

    def merge_snapshot(self, other: LibraryState) -> None:
        """Merges another device's snapshot (catching up after its old ops were deleted)."""
        # Like merged ops (SEMANTICS §1): later local edits must come after every clock seen.
        self._observe_clocks(other)
        merge_state(self._state, other)
        self._publish()
        self._schedule_save()

    def resolve_conflicts(self) -> None:
        """Numbers name clashes between devices (SEMANTICS §12); the renames sync like any edit."""
        for command in resolve(self.view):
            self.execute(command)

    def snapshot(self) -> LibraryState:
        """A copy of the full state, for this device's snapshot."""
        return copy_state(self._state)

    def clock_now(self) -> str:
        """The latest clock value this device has seen (for devices/<id>.json)."""
        return self._clock.last

    # --- internals -------------------------------------------------------------------------------

    def _observe_clocks(self, other: LibraryState) -> None:
        observe = self._clock.observe
        for song in other.songs.values():
            for reg in (song.meta, song.marked, song.title):
                if reg is not None:
                    observe(reg.c)
            if song.unmarked_at is not None:
                observe(song.unmarked_at)
        for playlist in other.playlists.values():
            if playlist.created_at is not None:
                observe(playlist.created_at)
            for reg in (playlist.name, playlist.deleted, playlist.expr):
                if reg is not None:
                    observe(reg.c)
            for member in playlist.members.values():
                for reg in (member.in_, member.pos):
                    if reg is not None:
                        observe(reg.c)

    def _publish(self) -> None:
        self._view = LibraryView(self._state)
        for listener in self._view_listeners:
            listener()

    def _schedule_save(self) -> None:
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            self._save_now()  # no event loop (scripts, tests): save right away
            return
        if self._save_handle is not None:
            self._save_handle.cancel()
        self._save_handle = loop.call_later(self._save_delay_s, self._save_now)

    def _save_now(self) -> None:
        self._save_handle = None
        self._device = self._device.with_last_hlc(self._clock.last)
        write_json(self._paths.device, self._device.to_json())
        write_json(self._paths.state, encode_state_file(self._state))


__all__ = ["DeviceInfo", "LibraryStore"]
