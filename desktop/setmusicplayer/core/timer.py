"""Sleep timer state machine (SEMANTICS §8).

Pure: callers pass the current monotonic time in milliseconds and carry out
the returned effects (fade start, pause, volume restore).
"""

from __future__ import annotations

FADE_MS = 2500

IDLE = "idle"
RUNNING = "running"
FROZEN = "frozen"
FADING = "fading"

START_FADE = "start_fade"
PAUSE = "pause"
RESTORE_VOLUME = "restore_volume"


class SleepTimer:
    def __init__(self) -> None:
        self.state = IDLE
        self._remaining = 0
        self._since = 0
        self._fade_started = 0

    # --- events ---------------------------------------------------------------------

    def set(self, minutes: int, now: int, playing: bool) -> list[str]:
        if minutes < 1:
            raise ValueError("minutes must be >= 1")
        effects = [RESTORE_VOLUME] if self.state == FADING else []
        self._remaining = minutes * 60_000
        if playing:
            self.state, self._since = RUNNING, now
        else:
            self.state = FROZEN
        return effects

    def cancel(self, now: int) -> list[str]:
        effects = [RESTORE_VOLUME] if self.state == FADING else []
        self.state = IDLE
        return effects

    def on_playing(self, now: int) -> list[str]:
        if self.state == FROZEN:
            self.state, self._since = RUNNING, now
        elif self.state == FADING:
            self.state = IDLE
            return [RESTORE_VOLUME]
        return []

    def on_paused(self, now: int) -> list[str]:
        if self.state == RUNNING:
            self._remaining = max(0, self._remaining - (now - self._since))
            self.state = FROZEN
        elif self.state == FADING:
            self.state = IDLE
            return [RESTORE_VOLUME]
        return []

    def tick(self, now: int) -> list[str]:
        if self.state == RUNNING and now >= self._since + self._remaining:
            self.state, self._fade_started = FADING, now
            return [START_FADE]
        if self.state == FADING and now >= self._fade_started + FADE_MS:
            self.state = IDLE
            return [PAUSE, RESTORE_VOLUME]
        return []

    # --- queries --------------------------------------------------------------------

    def remaining_ms(self, now: int) -> int | None:
        if self.state == RUNNING:
            return max(0, self._remaining - (now - self._since))
        if self.state == FROZEN:
            return self._remaining
        if self.state == FADING:
            return 0
        return None

    def volume(self, now: int) -> float:
        if self.state != FADING:
            return 1.0
        return max(0.0, min(1.0, 1.0 - (now - self._fade_started) / FADE_MS))

    def next_deadline(self) -> int | None:
        """When `tick` must next be called (fade steps in between are up to the driver)."""
        if self.state == RUNNING:
            return self._since + self._remaining
        if self.state == FADING:
            return self._fade_started + FADE_MS
        return None
