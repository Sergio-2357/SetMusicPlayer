"""Hybrid logical clock (FORMAT §2, SEMANTICS §1).

Clocks are handled as strings everywhere: their fixed-width format makes plain
string comparison equal to clock order.
"""

from __future__ import annotations

import re
import time
from typing import Callable

_HLC_RE = re.compile(r"^(\d{13})-([0-9a-f]{4})-([a-z0-9]{10})$")
_MAX_COUNTER = 0xFFFF


def format_hlc(millis: int, counter: int, device_id: str) -> str:
    return f"{millis:013d}-{counter:04x}-{device_id}"


def parse_hlc(hlc: str) -> tuple[int, int, str]:
    m = _HLC_RE.match(hlc)
    if not m:
        raise ValueError(f"invalid HLC: {hlc!r}")
    return int(m.group(1)), int(m.group(2), 16), m.group(3)


def is_hlc(value: object) -> bool:
    return isinstance(value, str) and _HLC_RE.match(value) is not None


def wall_clock_millis() -> int:
    return time.time_ns() // 1_000_000


class HlcClock:
    """Generates strictly increasing clocks for one device."""

    def __init__(
        self,
        device_id: str,
        wall: Callable[[], int] = wall_clock_millis,
        last: str | None = None,
    ) -> None:
        self.device_id = device_id
        self._wall = wall
        if last is None:
            self._millis, self._counter = 0, 0
        else:
            self._millis, self._counter, _ = parse_hlc(last)

    @property
    def last(self) -> str:
        return format_hlc(self._millis, self._counter, self.device_id)

    def now(self) -> str:
        wall = self._wall()
        if wall > self._millis:
            self._millis, self._counter = wall, 0
        else:
            self._counter += 1
            if self._counter > _MAX_COUNTER:
                self._millis, self._counter = self._millis + 1, 0
        return self.last

    def observe(self, hlc: str) -> None:
        millis, counter, _ = parse_hlc(hlc)
        if (millis, counter) > (self._millis, self._counter):
            self._millis, self._counter = millis, counter
