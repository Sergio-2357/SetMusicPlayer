"""`settings.json` and `config.json` (FORMAT §7). Missing fields take defaults,
so files written by older versions still load (ARCHITECTURE §6, "New setting")."""

from __future__ import annotations

from dataclasses import dataclass, replace
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from ..core.playqueue import IN_ORDER, PLAY_MODES
from .files import read_json, write_json
from .paths import default_music_folder

DEFAULT_PORT = 8765
DEFAULT_TIMER_MINUTES = 30


def _load(path: Path) -> dict[str, Any]:
    try:
        obj = read_json(path)
    except ValueError:
        obj = None  # damaged: fall back to defaults
    return obj if isinstance(obj, dict) else {}


@dataclass(frozen=True)
class Settings:
    """What the user changes from the page."""

    play_mode: str = IN_ORDER
    last_timer_minutes: int = DEFAULT_TIMER_MINUTES
    sync_enabled: bool = False
    last_sync_at: int = 0
    """Milliseconds since the epoch of the last successful sync; 0 if none."""

    def to_json(self) -> dict[str, Any]:
        return {
            "format": FORMAT_VERSION,
            "playMode": self.play_mode,
            "lastTimerMinutes": self.last_timer_minutes,
            "syncEnabled": self.sync_enabled,
            "lastSyncAt": self.last_sync_at,
        }

    @staticmethod
    def from_json(obj: dict[str, Any]) -> Settings:
        d = Settings()
        mode = obj.get("playMode", d.play_mode)
        minutes = obj.get("lastTimerMinutes", d.last_timer_minutes)
        return Settings(
            play_mode=mode if mode in PLAY_MODES else d.play_mode,
            last_timer_minutes=minutes
            if isinstance(minutes, int) and minutes > 0
            else d.last_timer_minutes,
            sync_enabled=obj.get("syncEnabled") is True,
            last_sync_at=obj["lastSyncAt"] if isinstance(obj.get("lastSyncAt"), int) else 0,
        )


@dataclass(frozen=True)
class Config:
    """Where things are on this PC."""

    port: int = DEFAULT_PORT
    music_folder: str = ""

    def to_json(self) -> dict[str, Any]:
        return {"format": FORMAT_VERSION, "port": self.port, "musicFolder": self.music_folder}

    @staticmethod
    def from_json(obj: dict[str, Any]) -> Config:
        port = obj.get("port")
        folder = obj.get("musicFolder")
        return Config(
            port=port if isinstance(port, int) and 0 < port < 65536 else DEFAULT_PORT,
            music_folder=folder
            if isinstance(folder, str) and folder
            else str(default_music_folder()),
        )


class SettingsFile:
    def __init__(self, path: Path) -> None:
        self.path = path

    def load(self) -> Settings:
        return Settings.from_json(_load(self.path))

    def save(self, settings: Settings) -> None:
        write_json(self.path, settings.to_json())

    def update(self, **changes: Any) -> Settings:
        settings = replace(self.load(), **changes)
        self.save(settings)
        return settings


class ConfigFile:
    def __init__(self, path: Path) -> None:
        self.path = path

    def load(self) -> Config:
        """Loads config.json, writing it with defaults on first run."""
        config = Config.from_json(_load(self.path))
        if not self.path.exists():
            self.save(config)
        return config

    def save(self, config: Config) -> None:
        write_json(self.path, config.to_json())
