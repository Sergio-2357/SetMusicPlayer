# Notes for the PC app (from the Android work)

Changes made on Android that the PC must mirror. Remove an entry once it is done.

## 1. Observe the clocks of a merged snapshot (SEMANTICS §1)

`LibraryStore.mergeSnapshot` on Android now calls `clock.observe` on every clock
in the incoming snapshot before merging it: each register's `c` (song `meta`,
`marked`, `title`; playlist `name`, `deleted`, `expr`; member `in`, `pos`), plus
`unmarkedAt` and `createdAt`. Without this, a device that catches up only
through a snapshot (its old op files compacted away) and whose wall clock is
behind can stamp new edits earlier than edits it has already seen, so they lose.

- Do the same in `desktop/setmusicplayer/library/store.py` → `merge_snapshot`.
- Test (Android: `LibraryStoreTest`, "edits made after merging a snapshot come
  after its clocks"): with a frozen wall clock, merge a snapshot holding a
  playlist stamped far in the future, create a playlist, and check that its
  clock is not earlier than the snapshot's.

## 2. `device.json` `nextSeq` is no longer written (optional)

FORMAT §7 dropped `nextSeq` (`sync.json`'s `lastSeq` replaced it). The PC may
keep writing it, but should not require it when reading.

## 3. Cover art (TODO item 1)

Android now shows each song's cover. Do the same on the PC page so both look alike.

- **Source:** only the picture embedded in the song's own file (mutagen: ID3
  `APIC`, FLAC pictures, MP4 `covr`, Ogg `METADATA_BLOCK_PICTURE`). Prefer the
  front-cover picture, else the first one.
- **No Drive or format change** (decided: option A). Covers sync because the
  audio files go to Drive byte for byte. Nothing is uploaded for covers.
- **Light:** read a cover only when the page asks for it, once per song. Keep it
  as a JPEG of at most 600 px (quality 85) in `%APPDATA%\SetMusicPlayer\covers\<songId>.jpg`,
  where an empty file means "no cover". A cached file older than the song's file
  (tags edited) is read again. A song with no local file yet gets no answer and
  is asked again later.
- **Where:** a song row's 40 × 40 tile, the mini player's tile and the 220 × 220
  artwork on Now playing. Show the cover with rounded corners (the tile's radius),
  cropped to a square; keep the `song` icon when there is none. Playlist rows are
  unchanged. See `docs/UI.md` §1 ("Covers") and the screenshots
  `06_all_songs`, `16_playing_in_playlist` and `17_now_playing`.
- **Suggested API:** `GET /cover/{songId}` → the JPEG with a long cache header,
  or 404 when there is none (the page then keeps the icon).
- Android reference: `android/app/src/main/kotlin/app/setmusicplayer/library/Covers.kt`
  and `ui/common/CoverImage.kt`.

## 4. Make a dynamic playlist normal (TODO item 2)

New core command `materializePlaylist(pl)` (SEMANTICS §6). It is already in the
Python core (`core/commands.py`, `MaterializePlaylist`) with shared test cases in
`spec/testcases/commands.json`, so the PC only needs the page:

- In a dynamic playlist's `⋮` menu (row and detail screen), after *Edit sets*:
  **Make normal playlist**.
- First, if other dynamic playlists are built from it, show the same dialog as
  for Delete ("Can't change "X"", listing them) and send nothing. Otherwise ask:
  title *Make it a normal playlist?*, text *"X" will keep the songs it has now,
  and you can add, remove and reorder them. Changes to the playlists it was built
  from will no longer affect it. This can't be undone.*, buttons *Cancel* /
  *Make normal*. Then send `{"type": "materializePlaylist", "playlist": id}`.
- On the detail screen, then show the new normal playlist (its id is the `pl` of
  the first op, `playlist.create`).
- Screenshot: `docs/screenshots/android/25_make_normal_confirm.png`.

## 5. Play a combination without saving it (TODO item 3)

The temporary playlist: a set combination that exists only as the play queue.
Nothing is stored or synced (SEMANTICS §4, last points).

- Core: `LibraryView.evaluate_expression(expr)` is already in the Python core.
- Page: in the Playlists tab's toolbar `⋮`, above Settings, add **Play a
  combination (not saved)**. It opens the dynamic-playlist editor without the
  name field, titled *Play a combination*, whose button reads *Play* (enabled
  with 2+ operands). *Play* builds the queue from the expression's songs, the
  way a playlist is played, then goes back. If nothing can be played, show
  "Nothing to play". Screenshot: `26_play_combination`.
- Suggested API: `GET /api/queue` with an `expr` parameter (FORMAT §4.1 JSON)
  in place of `playlist`.

## 6. App volume slider and the 200% setting (TODO item 4)

Rules in SEMANTICS §13; settings fields in FORMAT §7.

- Player page: a slider between the play modes and the sleep timer button,
  with the `volume` icon (already in `web/generated/icons.js`) on the left and
  the value ("80%") on the right. Range 0–100, or 0–200 with the setting on;
  step 1. Change the volume live while dragging; save on release.
- Gain: $g = (s/100)^2$ up to 100, $g = s/100$ above. `audio.volume` stops at 1,
  so route the `<audio>` element through a Web Audio `GainNode`
  (`createMediaElementSource` → gain → destination) and set `gain.value` to
  $g \times f$, or only use the node while $g > 1$.
- The sleep timer fade multiplies the app volume ($g \times f$) instead of
  setting the volume to $f$; restoring the volume restores $g$.
- Settings page: a second switch **Volume up to 200%**, text *Lets the app
  volume slider on the player screen go up to 200% for quiet songs. Above 100%
  the sound may distort and use a little more battery.* Turning it off clamps
  the saved volume to 100.
- Save `appVolume` (int, default 100) and `volumeBoost` (bool, default false) in
  the PC `settings.json`. They are per device, never synced.
- Screenshots: `docs/screenshots/android/17_now_playing.png` and
  `24_settings_sync_off.png`.

## 7. Home-screen widget (TODO item 5): nothing to do

Android only (UI.md §5). Its `lastPlayed` field in `settings.json` (FORMAT §7)
is Android-only too; the PC needs no change.

## 8. Volume slider toggle and volume normalization

Rules in SEMANTICS §13 (first paragraph, last bullet) and §14; settings fields
and `levels.json` in FORMAT §7. Screenshots: `24_settings_sync_off`,
`28_normalization_choice`.

- **Volume slider switch** (Settings, before *Volume up to 200%*): *Volume
  slider*, text *Shows a volume slider on the player screen that works on top of
  the phone's volume, for fine control at low volume. While off, the app plays
  at full volume.* (say "computer's" on the PC). Off by default: the player hides
  the slider and the app volume counts as 100 % (the saved value is kept). The
  200% switch is shown only while it is on. Saved as `volumeSlider`.
- **Volume normalization** row (after the 200% switch): title, its value in the
  accent color (*Off* / *Same loudness* / *Same peak*), the explanation text
  from `strings.xml` (`normalization_detail`); tap → a single-choice dialog.
  Saved as `normalization` (`off` / `loudness` / `peak`).
- **Measuring**: decode the whole file once per `songId` and compute the peak
  and the BS.1770 loudness exactly as SEMANTICS §14 says (Android:
  `playback/LevelMeter.kt`, a direct port is easiest; test it with the −23 dBFS
  sine). In the page, `AudioContext.decodeAudioData` on the file gives float
  samples per channel; or measure on the server in Python if a decoder is at hand.
  Keep the results in the PC's `levels.json`.
- **Playing**: gain = normalization × app volume × fade, through the same
  `GainNode` as §6 (normalization can go above 1). An unmeasured song waits for
  its measurement, 3 s at most (then plays at gain 1 this time). Measure the next
  song ahead: the core now has `PlayQueue.upcoming()` (Python: `upcoming()`,
  already in `core/playqueue.py`, tested in `tests/test_playqueue.py`).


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
