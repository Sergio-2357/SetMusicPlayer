"""Playback queue and play modes (SEMANTICS §7)."""

from __future__ import annotations

from typing import Sequence

from .rng import RandomSource

IN_ORDER = "in_order"
SHUFFLE = "shuffle"
REPEAT_ONE = "repeat_one"
PLAY_MODES = (IN_ORDER, SHUFFLE, REPEAT_ONE)


class PlayQueue:
    """Which song plays now and next. Pure: the random source is injected.

    `next()`/`previous()` are user skips; `track_ended()` is the natural end
    of a song (which repeats it in `repeat_one`).
    """

    def __init__(
        self,
        songs: Sequence[str],
        mode: str,
        rng: RandomSource,
        start: str | None = None,
    ) -> None:
        if not songs:
            raise ValueError("cannot play an empty list")
        if mode not in PLAY_MODES:
            raise ValueError(f"unknown play mode: {mode!r}")
        self.songs: tuple[str, ...] = tuple(songs)
        self.mode = mode
        self._rng = rng
        self._index = self.songs.index(start) if start in self.songs else 0
        self._order: list[int] = []
        self._order_pos = 0
        if mode == SHUFFLE:
            self._new_order(first=self._index if start in self.songs else None)

    @property
    def current(self) -> str:
        return self.songs[self._index]

    def next(self) -> str:
        n = len(self.songs)
        if self.mode == SHUFFLE:
            self._order_pos += 1
            if self._order_pos == n:
                order = self._shuffled()
                if n > 1 and order[0] == self._index:
                    order[0], order[-1] = order[-1], order[0]
                self._order, self._order_pos = order, 0
            self._index = self._order[self._order_pos]
        else:
            self._index = (self._index + 1) % n
        return self.current

    def previous(self) -> str:
        n = len(self.songs)
        if self.mode == SHUFFLE:
            self._order_pos = (self._order_pos - 1) % n
            self._index = self._order[self._order_pos]
        else:
            self._index = (self._index - 1) % n
        return self.current

    def upcoming(self) -> str | None:
        """The song that plays when the current one ends on its own, without
        changing anything; None when not decided yet (shuffle, end of a round)."""
        if self.mode == REPEAT_ONE:
            return self.current
        if self.mode == SHUFFLE:
            nxt = self._order_pos + 1
            return self.songs[self._order[nxt]] if nxt < len(self.songs) else None
        return self.songs[(self._index + 1) % len(self.songs)]

    def track_ended(self) -> str:
        if self.mode == REPEAT_ONE:
            return self.current
        return self.next()

    def set_mode(self, mode: str) -> None:
        if mode not in PLAY_MODES:
            raise ValueError(f"unknown play mode: {mode!r}")
        if mode == SHUFFLE and self.mode != SHUFFLE:
            self._new_order(first=self._index)
        self.mode = mode

    # --- shuffling ----------------------------------------------------------------

    def _shuffled(self) -> list[int]:
        """Fisher–Yates: for i from n-1 down to 1, swap a[i] with a[nextInt(i+1)]."""
        order = list(range(len(self.songs)))
        for i in range(len(order) - 1, 0, -1):
            j = self._rng.next_int(i + 1)
            order[i], order[j] = order[j], order[i]
        return order

    def _new_order(self, first: int | None) -> None:
        order = self._shuffled()
        if first is not None:
            k = order.index(first)
            order[0], order[k] = order[k], order[0]
        self._order, self._order_pos = order, 0
        self._index = order[0]
