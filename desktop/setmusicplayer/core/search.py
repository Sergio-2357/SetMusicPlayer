"""Search normalization and matching (SEMANTICS §9)."""

from __future__ import annotations

import unicodedata


def normalize(text: str) -> str:
    """NFKD → drop non-spacing marks → lowercase → collapse whitespace → trim."""
    decomposed = unicodedata.normalize("NFKD", text)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    return " ".join(stripped.lower().split())


def query_words(query: str) -> list[str]:
    normalized = normalize(query)
    return normalized.split(" ") if normalized else []


def matches(words: list[str], normalized_text: str) -> bool:
    """True if every query word is a substring of the (already normalized) text."""
    return all(w in normalized_text for w in words)


def song_text(title: str, artist: str, original_name: str) -> str:
    return normalize(f"{title} {artist} {original_name}")
