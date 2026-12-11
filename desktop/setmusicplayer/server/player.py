"""The play queue the page follows (SEMANTICS §7). The page's `<audio>` element
plays; which song comes next is decided here, by core's `PlayQueue`, so the
PC plays in the same order as the phone."""

from __future__ import annotations

from dataclasses import dataclass

from ..core.playqueue import PLAY_MODES, PlayQueue
from ..core.rng import SecureRandomSource
from ..data.settings import SettingsFile


class NothingToPlay(ValueError):
    """The list has no song with a file on this PC."""


@dataclass(frozen=True)
class QueueState:
    list_id: str
    """The playlist id, "all" or "new"; "" for a combination that isn't saved."""
    mode: str
    song: str
    upcoming: str | None
    """The song after this one if it ends on its own (measured ahead, SEMANTICS §14)."""


class Player:
    def __init__(self, settings: SettingsFile) -> None:
        self._settings = settings
        self._queue: PlayQueue | None = None
        self._list_id = ""

    @property
    def mode(self) -> str:
        return self._settings.load().play_mode

    def state(self) -> QueueState | None:
        if self._queue is None:
            return None
        q = self._queue
        return QueueState(self._list_id, q.mode, q.current, q.upcoming())

    def play(self, list_id: str, songs: list[str], start: str | None) -> QueueState:
        """Builds a new queue from the list as it is now (later edits don't change it).
        `list_id` is "" for a combination that isn't saved (SEMANTICS §4)."""
        if not songs:
            raise NothingToPlay(list_id)
        self._queue = PlayQueue(songs, self.mode, SecureRandomSource(), start)
        self._list_id = list_id
        return self._current()

    def next(self) -> QueueState:
        self._require().next()
        return self._current()

    def previous(self) -> QueueState:
        self._require().previous()
        return self._current()

    def ended(self) -> QueueState:
        """The song played to its end (repeat one plays it again)."""
        self._require().track_ended()
        return self._current()

    def set_mode(self, mode: str) -> QueueState | None:
        """Saves the mode; a running queue keeps its song (SEMANTICS §7)."""
        if mode not in PLAY_MODES:
            raise ValueError(f"unknown play mode: {mode}")
        self._settings.update(play_mode=mode)
        if self._queue is not None:
            self._queue.set_mode(mode)
        return self.state()

    def _require(self) -> PlayQueue:
        if self._queue is None:
            raise NothingToPlay("")
        return self._queue

    def _current(self) -> QueueState:
        state = self.state()
        assert state is not None
        return state
