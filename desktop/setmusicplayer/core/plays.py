"""Play counts and the playlist order they give (SEMANTICS §15, FORMAT §5.4)."""

from __future__ import annotations

import math
from collections.abc import Callable, Collection, Mapping, Sequence
from dataclasses import dataclass
from typing import Any

from . import FORMAT_VERSION
from .codec import FormatError, check_format

HALF_LIFE_MS = 30 * 24 * 60 * 60 * 1000
"""A listen weighs half as much every 30 days."""

EPOCH_MS = 1_767_225_600_000
"""2026-01-01T00:00:00Z: weights are compared as of this moment."""

UNIT = 1_000_000
"""`PlayStat.score` unit: one listen = 1 000 000."""

DEFAULT_SIZE_ROOT = 2.0
MIN_SIZE_ROOT = 1.0
MAX_SIZE_ROOT = 5.0
SIZE_ROOT_STEP = 0.5
"""A playlist's total is divided by the k-th root of its number of songs; k is a
setting from 1 to 5 in steps of 0.5."""


def clamp_size_root(value: float) -> float:
    """The nearest allowed k: rounded to a half (halves up), then into 1–5."""
    rounded = math.floor(value / SIZE_ROOT_STEP + 0.5) * SIZE_ROOT_STEP
    return min(max(rounded, MIN_SIZE_ROOT), MAX_SIZE_ROOT)


@dataclass(frozen=True)
class PlayStat:
    """One device's listens of one song: `count`, and `score`, the listens
    decayed to the time `at` of the last one, in millionths."""

    count: int
    score: int
    at: int


def record(prev: PlayStat | None, at: int) -> PlayStat:
    """`prev` (or nothing) plus one listen at `at` (Unix ms)."""
    if prev is None:
        return PlayStat(1, UNIT, at)
    elapsed = max(0, at - prev.at)
    decayed = math.floor(prev.score * math.pow(2.0, -elapsed / HALF_LIFE_MS) + 0.5)
    return PlayStat(prev.count + 1, decayed + UNIT, max(at, prev.at))


def weight(stat: PlayStat) -> float:
    """A stat's weight as of EPOCH_MS (the same scale for every song and device)."""
    return stat.score / UNIT * math.pow(2.0, (stat.at - EPOCH_MS) / HALF_LIFE_MS)


def weights(by_device: Mapping[str, Mapping[str, PlayStat]]) -> dict[str, float]:
    """songId -> weight, adding up every device's stats in device order."""
    total: dict[str, float] = {}
    for device in sorted(by_device):
        for song, stat in by_device[device].items():
            total[song] = total.get(song, 0.0) + weight(stat)
    return total


def counts(by_device: Mapping[str, Mapping[str, PlayStat]]) -> dict[str, int]:
    """Total listens of each song, all devices together."""
    total: dict[str, int] = {}
    for stats in by_device.values():
        for song, stat in stats.items():
            total[song] = total.get(song, 0) + stat.count
    return total


def size_divisor(n: int, root: float) -> float:
    """n^(1/root): exactly n for 1, the correctly rounded square root for 2."""
    if root == 1:
        return float(n)
    if root == 2:
        return math.sqrt(n)
    return math.pow(n, 1.0 / root)


def playlist_weight(
    songs: Collection[str], song_weights: Mapping[str, float], root: float = DEFAULT_SIZE_ROOT
) -> float:
    """A playlist's weight: its songs' weights, added in songId order, divided by
    the `root`-th root of its number of songs (0 for an empty playlist)."""
    distinct = sorted(set(songs))
    if not distinct:
        return 0.0
    total = 0.0
    for song in distinct:
        total += song_weights.get(song, 0.0)
    return total / size_divisor(len(distinct), root)


def rank(
    order: Sequence[str],
    songs_of: Callable[[str], Collection[str]],
    song_weights: Mapping[str, float],
    root: float = DEFAULT_SIZE_ROOT,
) -> list[str]:
    """`order` (the name order) re-sorted by weight, heaviest first; equal weights keep `order`."""
    w = {p: playlist_weight(songs_of(p), song_weights, root) for p in order}
    return sorted(order, key=lambda p: -w[p])


# --- plays/<deviceId>.json (FORMAT §5.4) ---


@dataclass(frozen=True)
class PlaysFile:
    device: str
    songs: dict[str, PlayStat]


def encode_file(file: PlaysFile) -> dict[str, Any]:
    return {
        "format": FORMAT_VERSION,
        "device": file.device,
        "songs": {
            song: {"n": s.count, "s": s.score, "at": s.at} for song, s in sorted(file.songs.items())
        },
    }


def decode_file(obj: Any) -> PlaysFile:
    """Reads a plays file; songs with missing or bad fields are skipped."""
    if not isinstance(obj, dict):
        raise FormatError("plays file: not an object")
    check_format(obj)
    device = obj.get("device")
    if not isinstance(device, str):
        raise FormatError("plays file: no device")
    songs: dict[str, PlayStat] = {}
    raw = obj.get("songs")
    for song, value in (raw if isinstance(raw, dict) else {}).items():
        if not isinstance(value, dict):
            continue
        n, s, at = value.get("n"), value.get("s"), value.get("at")
        if not all(isinstance(x, int) and not isinstance(x, bool) for x in (n, s, at)) or n <= 0:
            continue
        songs[song] = PlayStat(n, max(0, s), at)
    return PlaysFile(device, songs)
