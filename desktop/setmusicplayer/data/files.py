"""Device-local JSON files (FORMAT §7): atomic writes and the outbox."""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

from ..core.codec import decode_op, encode_op
from ..core.model import Op


def write_text_atomic(path: Path, text: str) -> None:
    """Write to a temp file, fsync, rename: a crash never leaves a half-written file."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def write_json(path: Path, value: Any) -> None:
    write_text_atomic(path, json.dumps(value, ensure_ascii=False, separators=(",", ":")))


def read_json(path: Path) -> Any | None:
    """The parsed file, or None if it does not exist. Raises if it is corrupt."""
    if not path.exists():
        return None
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def _op_line(op: Op) -> str:
    return json.dumps(encode_op(op), ensure_ascii=False, separators=(",", ":")) + "\n"


class OutboxFile:
    """`library/outbox.jsonl`: ops applied locally but not yet uploaded (SYNC §1).

    Appending + fsync is the point of durability for every user action.
    """

    def __init__(self, path: Path) -> None:
        self.path = path

    def append(self, ops: list[Op]) -> None:
        if not ops:
            return
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with open(self.path, "a", encoding="utf-8", newline="\n") as f:
            f.write("".join(_op_line(op) for op in ops))
            f.flush()
            os.fsync(f.fileno())

    def read_all(self) -> list[Op]:
        """All ops. A torn or damaged line (crash during append) is ignored."""
        if not self.path.exists():
            return []
        ops: list[Op] = []
        with open(self.path, encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                try:
                    ops.append(decode_op(json.loads(line)))
                except (ValueError, KeyError, TypeError):
                    continue
        return ops

    def remove_first(self, count: int) -> None:
        """Removes the first `count` ops (after they were uploaded)."""
        rest = self.read_all()[count:]
        write_text_atomic(self.path, "".join(_op_line(op) for op in rest))
