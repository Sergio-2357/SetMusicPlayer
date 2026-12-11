"""`settings.json` and `config.json` (FORMAT §7). Missing fields take defaults,
so files written by older versions still load (ARCHITECTURE §6, "New setting")."""

from __future__ import annotations

import math
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Any

from ..core import FORMAT_VERSION
from ..core.playqueue import IN_ORDER, PLAY_MODES
from ..core.plays import DEFAULT_SIZE_ROOT, clamp_size_root
from .files import read_json, write_json
from .paths import default_music_folder

DEFAULT_PORT = 8765
DEFAULT_TIMER_MINUTES = 30

# App volume (SEMANTICS §13): the slider in percent.
DEFAULT_APP_VOLUME = 100
MAX_APP_VOLUME = 100
MAX_APP_VOLUME_BOOSTED = 200

# Volume normalization (SEMANTICS §14).
NORMALIZATION_OFF = "off"
NORMALIZATIONS = (NORMALIZATION_OFF, "loudness", "peak")


def max_app_volume(boost: bool) -> int:
    return MAX_APP_VOLUME_BOOSTED if boost else MAX_APP_VOLUME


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
    app_volume: int = DEFAULT_APP_VOLUME
    volume_boost: bool = False
    """*Volume up to 200%*; while off, `app_volume` is at most 100."""
    volume_slider: bool = False
    """*Volume slider*; while off the slider is hidden and counts as 100 %."""
    normalization: str = NORMALIZATION_OFF
    playlist_size_root: float = DEFAULT_SIZE_ROOT
    """Playlist order (SEMANTICS §15): a total is divided by the k-th root of its song count."""

    def to_json(self) -> dict[str, Any]:
        return {
            "format": FORMAT_VERSION,
            "playMode": self.play_mode,
            "lastTimerMinutes": self.last_timer_minutes,
            "syncEnabled": self.sync_enabled,
            "lastSyncAt": self.last_sync_at,
            "appVolume": self.app_volume,
            "volumeBoost": self.volume_boost,
            "volumeSlider": self.volume_slider,
            "normalization": self.normalization,
            "playlistSizeRoot": self.playlist_size_root,
        }

    @staticmethod
    def from_json(obj: dict[str, Any]) -> Settings:
        d = Settings()
        mode = obj.get("playMode", d.play_mode)
        minutes = obj.get("lastTimerMinutes", d.last_timer_minutes)
        boost = obj.get("volumeBoost") is True
        volume = obj.get("appVolume")
        if not isinstance(volume, int) or isinstance(volume, bool):
            volume = d.app_volume
        normalization = obj.get("normalization")
        root = obj.get("playlistSizeRoot")
        if not isinstance(root, int | float) or isinstance(root, bool) or not math.isfinite(root):
            root = d.playlist_size_root
        return Settings(
            play_mode=mode if mode in PLAY_MODES else d.play_mode,
            last_timer_minutes=minutes
            if isinstance(minutes, int) and minutes > 0
            else d.last_timer_minutes,
            sync_enabled=obj.get("syncEnabled") is True,
            last_sync_at=obj["lastSyncAt"] if isinstance(obj.get("lastSyncAt"), int) else 0,
            app_volume=min(max(volume, 0), max_app_volume(boost)),
            volume_boost=boost,
            volume_slider=obj.get("volumeSlider") is True,
            normalization=normalization if normalization in NORMALIZATIONS else d.normalization,
            playlist_size_root=clamp_size_root(float(root)),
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
        """Applies the changes; values out of range are brought into it the same
        way as when loading (turning the 200% switch off clamps the volume to 100)."""
        settings = Settings.from_json(replace(self.load(), **changes).to_json())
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
