"""Random sources (SEMANTICS §12).

Production code uses `SecureRandomSource`. Tests use `SplitMix64` so that the
Python and Kotlin implementations produce identical sequences.
"""

from __future__ import annotations

import secrets
from typing import Protocol

MASK64 = (1 << 64) - 1


class RandomSource(Protocol):
    def next_u64(self) -> int: ...

    def next_int(self, bound: int) -> int: ...


def _next_int(u64: int, bound: int) -> int:
    """Map a 64-bit value to [0, bound) using its upper 32 bits."""
    if bound <= 0:
        raise ValueError("bound must be positive")
    return ((u64 >> 32) * bound) >> 32


class SplitMix64:
    """Deterministic generator, bit-identical to the Kotlin `SplitMix64`."""

    def __init__(self, seed: int) -> None:
        self._state = seed & MASK64

    def next_u64(self) -> int:
        self._state = (self._state + 0x9E3779B97F4A7C15) & MASK64
        z = self._state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK64
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK64
        return z ^ (z >> 31)

    def next_int(self, bound: int) -> int:
        return _next_int(self.next_u64(), bound)


class SecureRandomSource:
    def next_u64(self) -> int:
        return secrets.randbits(64)

    def next_int(self, bound: int) -> int:
        return _next_int(self.next_u64(), bound)
