"""`device.json` (FORMAT §7): this device's identity and counters."""

from __future__ import annotations

from dataclasses import dataclass, replace
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from ..core.ids import new_device_id
from ..core.rng import RandomSource
from .files import read_json, write_json


@dataclass(frozen=True)
class DeviceInfo:
    device_id: str
    name: str
    last_hlc: str | None
    next_seq: int

    def to_json(self) -> dict[str, Any]:
        out: dict[str, Any] = {
            "format": FORMAT_VERSION,
            "deviceId": self.device_id,
            "name": self.name,
        }
        if self.last_hlc is not None:
            out["lastHlc"] = self.last_hlc
        out["nextSeq"] = self.next_seq
        return out

    def with_last_hlc(self, hlc: str) -> DeviceInfo:
        return replace(self, last_hlc=hlc)


def load_or_create_device(path: Path, default_name: str, rng: RandomSource) -> DeviceInfo:
    """Loads `device.json`, creating a new identity on first run."""
    obj = read_json(path)
    if obj is not None:
        return DeviceInfo(
            device_id=obj["deviceId"],
            name=obj["name"],
            last_hlc=obj.get("lastHlc"),
            next_seq=int(obj["nextSeq"]),
        )
    created = DeviceInfo(new_device_id(rng), default_name, None, 1)
    write_json(path, created.to_json())
    return created
