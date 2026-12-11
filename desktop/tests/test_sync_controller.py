"""The sync switch, scheduling and the status the Settings page shows."""

from __future__ import annotations

import asyncio
from pathlib import Path

from setmusicplayer.core.commands import CreateStaticPlaylist
from setmusicplayer.core.rng import SplitMix64
from setmusicplayer.data.drive import DriveHttpError
from setmusicplayer.data.paths import AppPaths
from setmusicplayer.data.settings import SettingsFile
from setmusicplayer.library.store import LibraryStore
from setmusicplayer.sync import controller as c
from setmusicplayer.sync.drive import SignInRequiredError
from setmusicplayer.sync.engine import SyncOutcome
from setmusicplayer.sync.state import SyncStateFile


class FakeAuth:
    def __init__(self, fail: Exception | None = None) -> None:
        self.fail = fail
        self.signed_in = False

    def check_client(self) -> None:
        pass

    async def sign_in(self) -> None:
        if self.fail:
            raise self.fail
        self.signed_in = True

    def sign_out(self) -> None:
        self.signed_in = False


class FakeEngine:
    def __init__(self, store: LibraryStore) -> None:
        self.store = store
        self.result: object = SyncOutcome.DONE
        self.calls = 0

    async def sync(self) -> SyncOutcome:
        self.calls += 1
        if isinstance(self.result, Exception):
            raise self.result
        self.store.mark_pushed(len(self.store.pending_ops()))
        return self.result


def setup(tmp_path: Path, auth: FakeAuth | None = None):
    paths = AppPaths(tmp_path)
    store = LibraryStore(paths, "PC", rng=SplitMix64(1))
    store.load()
    engine = FakeEngine(store)
    state = SyncStateFile(paths.sync)
    ctl = c.SyncController(
        SettingsFile(paths.settings), store, state, auth or FakeAuth(), engine, clock=lambda: 1234.5
    )
    return ctl, engine, store, state


def test_off_by_default_and_on_after_sign_in(tmp_path: Path):
    ctl, engine, _, _ = setup(tmp_path)
    assert ctl.status == c.SyncStatus(c.OFF) and not ctl.enabled
    asyncio.run(ctl.enable())
    assert ctl.enabled and ctl.status.state == c.IDLE
    asyncio.run(ctl.run())
    assert ctl.status == c.SyncStatus(c.IDLE, 1234500)


def test_a_failed_sign_in_leaves_the_switch_off_with_the_reason(tmp_path: Path):
    ctl, _, _, _ = setup(tmp_path, FakeAuth(SignInRequiredError("Google sign-in failed: denied")))
    asyncio.run(ctl.enable())
    assert not ctl.enabled
    assert ctl.status == c.SyncStatus(c.OFF, error="Google sign-in failed: denied")


def test_failures_show_drives_answer_and_keep_the_last_sync(tmp_path: Path):
    ctl, engine, _, _ = setup(tmp_path)
    asyncio.run(ctl.enable())
    asyncio.run(ctl.run())
    engine.result = DriveHttpError(403, "The user has not granted the app access")
    asyncio.run(ctl.run())
    assert ctl.status == c.SyncStatus(
        c.FAILED, 1234500, "Drive 403: The user has not granted the app access"
    )
    engine.result = SignInRequiredError()
    asyncio.run(ctl.run())
    assert ctl.status.state == c.NEEDS_SIGN_IN
    engine.result = KeyError("bug")
    asyncio.run(ctl.run())
    assert ctl.status.state == c.FAILED and "KeyError" in ctl.status.error
    engine.result = SyncOutcome.NEEDS_APP_UPDATE
    asyncio.run(ctl.run())
    assert ctl.status.state == c.NEEDS_APP_UPDATE


def test_turning_off_forgets_drive_but_keeps_the_library(tmp_path: Path):
    ctl, _, store, state = setup(tmp_path)
    asyncio.run(ctl.enable())
    state.path.parent.mkdir(parents=True, exist_ok=True)
    state.path.write_text("{}")
    store.execute(CreateStaticPlaylist("Gym"))
    ctl.disable()
    assert not state.path.exists() and ctl.status.state == c.OFF
    assert [p.name for p in store.view.playlists.values()] == ["Gym"]


def test_a_local_change_syncs_after_the_delay(tmp_path: Path, monkeypatch):
    monkeypatch.setattr(c, "PUSH_DELAY_S", 0.01)
    ctl, engine, store, _ = setup(tmp_path)

    async def scenario() -> None:
        await ctl.enable()
        loop = asyncio.create_task(ctl.run_forever())
        await asyncio.sleep(0.05)  # the sync requested by enable()
        first = engine.calls
        store.execute(CreateStaticPlaylist("Gym"))
        await asyncio.sleep(0.1)
        loop.cancel()
        assert first == 1 and engine.calls == 2

    asyncio.run(scenario())
