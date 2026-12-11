# Notes for the PC app (from the Android work)

Changes made on Android that the PC must mirror. Remove an entry once it is done.

Open: §9 below. Done on the PC:

1. Merging a snapshot observes every clock in it (`LibraryStore.merge_snapshot`).
2. `device.json`'s `nextSeq` is no longer written or required.
3. Cover art: `GET /cover/{songId}` and the page's song rows, mini player and
   Now playing.
4. *Make normal playlist* in a dynamic playlist's menu.
5. *Play a combination (not saved)* in the Playlists toolbar menu.
6. App volume slider and *Volume up to 200%*.
7. Home-screen widget: Android only, nothing to do.
8. *Volume slider* switch and volume normalization (`levels.json`).

How the PC does them: [`ARCHITECTURE.md`](ARCHITECTURE.md) §4.

## 9. Listen counts and playlist order (Android 0.12.0)

Rules: SEMANTICS §15. Drive file: FORMAT §5.4; local `plays.json` and the new
`sync.json` fields: FORMAT §7, §7.1; sync step: SYNC §3 (pull step 2.4, new
step 3). The library format (ops, snapshots, state) is **unchanged**; play
counts live only in the new `plays/` folder, so an older PC build keeps
working, it just doesn't see or write counts.

- **Core: done.** `desktop/setmusicplayer/core/plays.py` (`record`, `weight`,
  `weights`, `counts`, `rank`, `encode_file`, `decode_file`) is the Python
  twin of Android's `core/Plays.kt`, tested by `tests/test_spec.py`
  (`test_plays_*`, against `spec/testcases/plays.json`). Use it as is; don't
  re-derive the formulas, or the two apps may order playlists differently.
- **Counting a listen** (SEMANTICS §15): add up the time the page's audio is
  actually playing (a monotonic clock, e.g. `performance.now()` between
  `playing` and `pause`/`ended` events). Once it reaches
  `min(duration / 2, 240 000 ms)` (240 000 if the song's `durationMs` is 0),
  count one listen, at most once per pass. A pass ends when another song
  loads, when *Previous* restarts the song, when repeat-one starts it again,
  or when playback stops; the next pass starts at 0. Check on pause and at the
  end of a pass. Then the server calls
  `record(prev, int(time.time() * 1000))` for that song (e.g. a small
  `POST /api/player/listened {"songId"}` from the page).
- **Local storage**: `plays.json` in the app folder, layout in FORMAT §7
  (`version` +1 per listen; `uploaded` = version last written to Drive;
  `others` = every other device's last read file). Write it atomically like the
  other files. Turning sync off clears `others` and sets `uploaded` to 0.
- **Sync engine** (`sync/engine.py`, after conflict resolution, before audio):
  1. find or create the `plays` folder under the root, store it as
     `folders["plays"]` (it is not in `FOLDERS`: older states don't have it);
  2. if `plays_listed` (new bool in `sync.json` as `playsListed`, default
     false) is false, `list` the folder and `decode_file` every file except
     `<me>.json`, replacing that device's counts; then set it to true;
  3. if `version > uploaded`, write `plays/<me>.json` with
     `encode_file(PlaysFile(me, mine))` (create, or update the existing file
     found by name), then set `uploaded` to the version that was written.
  In `pull`, a changed file whose parent is `folders["plays"]` and whose name
  isn't `<me>.json` is read the same way. A file that fails `decode_file`
  (bad JSON, `FormatError`, newer format) is skipped and that device keeps its
  previous counts; it must not stop the sync.
- **Order of the playlist list** (UI.md §3, Playlists tab, and the search
  results that filter it):
  ```python
  w = plays.weights({**others, me: mine})
  ids = plays.rank(view.playlist_order, lambda p: view.evaluate(p).songs, w)
  ```
  where `view.evaluate(p).songs` are the playlist's evaluated song ids (empty
  for a broken one). `rank` keeps the name order for equal weights. Refresh
  the list when counts change (a listen, or another device's file read).
- **Check**: with the same Drive data both apps list playlists in the same
  order; a phone listen moves its playlists up on the PC after both synced.
