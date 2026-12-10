"""Identifiers (FORMAT §1)."""

from __future__ import annotations

import re

from .rng import RandomSource

ALL = "all"
"""Reserved id of the built-in *All songs* playlist."""

_CROCKFORD = "0123456789abcdefghjkmnpqrstvwxyz"
_DEVICE_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

SONG_ID_RE = re.compile(r"^[0-9a-f]{32}$")
PLAYLIST_ID_RE = re.compile(r"^[0-9a-hjkmnp-tv-z]{26}$")
DEVICE_ID_RE = re.compile(r"^[a-z0-9]{10}$")


def new_playlist_id(rng: RandomSource) -> str:
    """128 random bits as 26 lowercase Crockford base32 chars (most significant first)."""
    n = (rng.next_u64() << 64) | rng.next_u64()
    chars = []
    for _ in range(26):
        chars.append(_CROCKFORD[n & 31])
        n >>= 5
    return "".join(reversed(chars))


def new_device_id(rng: RandomSource) -> str:
    return "".join(_DEVICE_ALPHABET[rng.next_int(36)] for _ in range(10))
