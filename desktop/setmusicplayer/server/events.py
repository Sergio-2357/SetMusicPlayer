"""Server-Sent Events: tells the page what changed, so it refetches (ARCHITECTURE §4.3).
Events carry no data; a burst of changes reaches a slow page as one event."""

from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator

LIBRARY = "library"
"""Songs, playlists, New files or the scan progress changed."""
SYNC = "sync"
"""The sync status changed."""
DOWNLOADS = "downloads"
"""A YouTube download started, progressed or finished."""

KEEPALIVE_S = 15.0


class EventHub:
    def __init__(self) -> None:
        self._subscribers: set[_Subscriber] = set()

    def publish(self, event: str) -> None:
        for sub in self._subscribers:
            sub.pending.add(event)
            sub.wake.set()

    async def stream(self) -> AsyncIterator[str]:
        """One page's event stream, in SSE text format."""
        sub = _Subscriber()
        self._subscribers.add(sub)
        try:
            yield "retry: 2000\n\n"
            while True:
                try:
                    await asyncio.wait_for(sub.wake.wait(), KEEPALIVE_S)
                except TimeoutError:
                    yield ": keepalive\n\n"
                    continue
                sub.wake.clear()
                events, sub.pending = sorted(sub.pending), set()
                for event in events:
                    yield f"event: {event}\ndata: {{}}\n\n"
        finally:
            self._subscribers.discard(sub)


class _Subscriber:
    def __init__(self) -> None:
        self.pending: set[str] = set()
        self.wake = asyncio.Event()
