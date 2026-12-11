"""Where the PC keeps its files (FORMAT §7)."""

from __future__ import annotations

import os
import sys
from dataclasses import dataclass
from pathlib import Path

APP_NAME = "SetMusicPlayer"


def default_app_dir() -> Path:
    """`%APPDATA%\\SetMusicPlayer` on Windows; a per-user data folder elsewhere (development)."""
    if sys.platform == "win32" and os.environ.get("APPDATA"):
        return Path(os.environ["APPDATA"]) / APP_NAME
    base = os.environ.get("XDG_DATA_HOME") or str(Path.home() / ".local" / "share")
    return Path(base) / APP_NAME


def default_music_folder() -> Path:
    """`Music\\SetMusicPlayer` in the user's folder, like the phone's `Music/SetMusicPlayer`."""
    return Path.home() / "Music" / APP_NAME


@dataclass(frozen=True)
class AppPaths:
    root: Path

    @property
    def device(self) -> Path:
        return self.root / "device.json"

    @property
    def state(self) -> Path:
        return self.root / "library" / "state.json"

    @property
    def outbox(self) -> Path:
        return self.root / "library" / "outbox.jsonl"

    @property
    def sync(self) -> Path:
        return self.root / "sync" / "sync.json"

    @property
    def file_index(self) -> Path:
        return self.root / "files" / "index.json"

    @property
    def settings(self) -> Path:
        return self.root / "settings.json"

    @property
    def config(self) -> Path:
        return self.root / "config.json"

    @property
    def token(self) -> Path:
        return self.root / "token.json"

    @property
    def client_secret(self) -> Path:
        return self.root / "client_secret.json"

    @property
    def levels(self) -> Path:
        return self.root / "levels.json"

    @property
    def plays(self) -> Path:
        return self.root / "plays.json"

    @property
    def covers(self) -> Path:
        return self.root / "covers"

    @property
    def logs(self) -> Path:
        return self.root / "logs"
