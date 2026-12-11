# Architecture

How the code is organised on both platforms. The data rules are in
[`/spec`](../spec); this document covers which component does what.

---

## 1. Overview

```mermaid
flowchart LR
  subgraph Phone[Android app]
    PUI[UI] --> PLib[Library store] --> PCore[(core)]
    PSvc[Playback service] --> PLib
    PSync[Sync engine] --> PLib
    PScan[Media scanner] --> PLib
  end
  subgraph PC[PC: Python server + browser]
    Web[Browser page] -- HTTP / SSE --> Srv[Server API] --> DLib[Library store] --> DCore[(core)]
    DSync[Sync engine] --> DLib
    DWatch[Folder watcher] --> DLib
  end
  PSync <--> Drive[(Google Drive<br/>SetMusicPlayer/)]
  DSync <--> Drive
```

The same layers exist on both sides. **Dependencies point inward only**:

| Layer | Contents | Knows about |
|---|---|---|
| **core** | Model, merge, clocks, expression evaluation, positions, commands, queue builder, sleep timer, search. Pure, no I/O. | nothing else |
| **data** | Adapters to the outside world: JSON files, MediaStore / file system, Drive REST, Google auth. | core types |
| **services** | Orchestration: library store, sync engine, scanner, playback. They depend on *interfaces* (ports) that `data` implements, so they can be tested with fakes. | core, port interfaces |
| **ui** | Screens; they observe state and send commands. | services |

Rules that keep this maintainable:
1. **All business rules live in `core`**, and `core` is tested against
   `spec/testcases`. Android and PC can't drift apart silently.
2. **State changes only through commands → ops** (SEMANTICS.md §6). No screen
   or sync code edits the state directly.
3. **One writer:** library state is mutated only on the library store's single
   thread. Everyone else gets immutable snapshots.

## 2. Shared `core` (Kotlin `:core` and Python `setmusicplayer.core`)

The two implementations have the same module structure and names, adapted to
each language's conventions.

| Module | Responsibility | Spec |
|---|---|---|
| `rng` | `RandomSource`, `SplitMix64`, secure source | SEMANTICS §11 |
| `ids` | id generation | FORMAT §1 |
| `fingerprint` | container parsers (MP3/ID3, FLAC, MP4, WAV) → payload range → songId; works on a random-access byte reader | FORMAT §1.1 |
| `clock` | `Hlc`, `HlcClock` (generate / observe) | SEMANTICS §1 |
| `model` | `Register`, `SongRecord`, `PlaylistRecord`, `Member`, `LibraryState`, `Op` (sealed type) | FORMAT §3–6 |
| `codec` | JSON ↔ model, canonical JSON, unknown-field preservation | FORMAT |
| `merge` | `apply(state, op)`, `merge(state, state)` | SEMANTICS §2 |
| `view` | `LibraryView`: the effective library (visible songs/playlists, counted members), memoized evaluation | SEMANTICS §3–4 |
| `expr` | evaluation, validation, cycle detection | SEMANTICS §4 |
| `positions` | `keyBetween`, helpers for append and move | SEMANTICS §5 |
| `commands` | one function per command → `Result<List<Op>>` with typed errors | SEMANTICS §6 |
| `playqueue` | `PlayQueue`, `PlayMode` | SEMANTICS §7 |
| `timer` | `SleepTimer` state machine | SEMANTICS §8 |
| `search` | `normalize`, `matches` | SEMANTICS §9 |
| `plays` | listen stats: `record`, weights, playlist `rank`, `plays/` file codec | SEMANTICS §15, FORMAT §5.4 |
| `migrations` | format upgrades (empty in v1) | SYNC §7 |

`LibraryState` is mutable only inside `merge`. `LibraryView` is an immutable
value built from a state version, so the UI and the playback service can read it
from any thread.

## 3. Android app

### 3.1 Gradle modules
- `:core`: Kotlin/JVM library. Dependencies: `kotlinx-serialization-json` only.
  Tests: JUnit, reading `../../spec/testcases`.
- `:app`: the Android application.

**Dependencies:**
- Chosen: AndroidX AppCompat, Fragment, RecyclerView, Lifecycle/ViewModel,
  Material Components (bottom navigation, sheets, dialogs), Kotlin coroutines,
  Media3 (ExoPlayer, Session), WorkManager, Play services auth. Drive is reached
  with the platform HTTP client (no OkHttp needed).
- Deliberately not used, for runtime cost or complexity: Jetpack Compose, Hilt/Dagger
  (manual DI instead), Room (JSON files suffice), Retrofit, Google API Java client.

### 3.2 Packages in `:app`

```
app/
  App.kt                 Application: builds AppContainer
  AppContainer.kt        manual dependency injection: creates and wires every service once
  data/
    JsonFiles            atomic JSON writes (tmp + fsync + rename)
    OutboxFile           append + fsync, replayed at startup
    DeviceFile           device.json: deviceId, name, last clock
    media/   MediaStoreSource (queries, exclusions), ContentResolverOpener, MediaObserver
             AppAudioWriter (Music/SetMusicPlayer, through MediaStore)
             CoverReader (the picture embedded in a file, via MediaMetadataRetriever)
             LevelReader (decodes a song with MediaCodec into a LevelMeter)
    drive/   DriveRest (Drive v3 REST over HttpURLConnection, streamed transfers)
    auth/    GoogleAuth (AuthorizationClient → access token)
  library/
    LibraryStore         owns LibraryState; executes commands; StateFlow<LibraryView>
    FileIndex            files/index.json: local files ↔ songIds (fingerprint cache)
    ScanService          scans MediaStore, fingerprints new files one at a time on a
                         low-priority thread
    Catalog              LibraryView + file index → what screens list (songs, New, playlists;
                         playlists ranked by listens)
    PlayCounts           plays.json: this device's listen stats + other devices' (SEMANTICS §15)
    Covers               song covers: read on demand, once per song, from the song's own
                         file; kept as 600 px JPEGs in filesDir/covers (empty file = none)
                         plus a 6 MB bitmap cache. Screens use ui/common/CoverImage
  sync/
    Drive                the port to Drive (DriveRest; FakeDrive in tests)
    SyncEngine           SYNC.md §2–5: bootstrap, push, pull, play counts, compaction
    AudioSync            SYNC.md §4: uploads, downloads after the scan barrier, cleanup
    SyncController       on/off, status for the screen, WorkManager scheduling (SyncWorker)
    SyncStateFile        sync/sync.json
  playback/
    PlaybackEngine       queue + play mode + sleep timer (pure logic over two ports)
    PlaybackService      MediaSessionService: ExoPlayer, session commands, notification
    ExoOutput            the engine's AudioOutput on ExoPlayer
    QueuePlayer          ForwardingPlayer: next/previous go through the engine
    AlarmTimerScheduler  exact alarm + Handler; TimerAlarmReceiver
    SessionContract      custom commands and session extras shared with the UI
    AppVolume            the app volume slider's curve (SEMANTICS §13)
    LevelMeter           peak + EBU R128 loudness from PCM (pure); Normalization: the gain
    SongLevels           levels.json cache, measures on one background thread (≤ 3 s wait)
  widget/
    PlayerWidget         home-screen widget (AppWidgetProvider, RemoteViews); the service
                         calls show() on every song or play/pause change
  ui/
    MainActivity         single activity, bottom navigation: Playlists · All songs · New;
                         playlist screens open on top (Navigator)
    MainViewModel        the screens' one entry point: catalog, scan progress, actions
    player/              PlayerRemote (+ MediaControllerRemote), MiniPlayer, PlayerFragment,
                         TimerDialog
    common/              Row + RowAdapter (the one list row), ListScreen and PickerSheet
                         base classes, SearchField, Dialogs, SongActions/PlaylistActions,
                         Format (durations, error messages)
    screens/             PlaylistsFragment, AllSongsFragment, NewSongsFragment,
                         PlaylistFragment (drag to reorder), SongPickerSheet, PlaylistPickerSheet,
                         DynamicEditorFragment + OperandPickerSheet
                         SettingsFragment (Drive sync switch, status, sync now)
```

The dynamic editor edits a flat `SetFormula` (one operation over a list of
playlist refs, `ui/common/SetFormula`) and saves it as an `Expr`. Deeper nesting
comes from using another dynamic playlist as an operand, so the editor never
needs a tree view. Validation (too few operands, unknown refs, loops) is the
core's `validateExpression`; the operand picker already hides choices that would
loop, using `view.reaches`.

Every list screen extends `ListScreen` and only says which rows to show and
what tapping them does. Rows are plain data (`Row`), built off the main thread
and only while the screen is visible. The PC page renders the same rows, so the
two look alike.

### 3.3 Data flow of a user action

```mermaid
sequenceDiagram
  participant UI as Fragment/ViewModel
  participant LS as LibraryStore (single thread)
  participant OB as Outbox file
  participant SS as SyncScheduler
  UI->>LS: execute(AddSongs(pl, [s1,s2]))
  LS->>LS: core.commands → ops (with HLC)
  LS->>OB: append + fsync
  LS->>LS: core.merge.apply(ops)
  LS-->>UI: StateFlow emits new LibraryView
  LS->>SS: changed()
  SS-->>SS: in 3 s → SyncWorker (push + pull)
```

Sync uses the same entry point: `LibraryStore.mergeRemote(opsOrSnapshot)` runs
on the same single thread, so there are no locks or races.

### 3.4 Playback
- `PlaybackService` (a Media3 `MediaSessionService`) owns ExoPlayer and is the only
  place audio plays. The screens talk to it through a `MediaController`
  (`ui/player/MediaControllerRemote`), the same channel the notification, lock
  screen and headphones use. The screens learn what plays from the session extras
  (`SessionContract.Extras`). The controller is connected only while the app is
  visible; each time the app comes back it asks the service for the current
  state (`GET_STATE`), so a song change made while away always shows.
- `PlaybackEngine` holds everything except decoding, and is tested on the JVM with
  fakes:
  - the queue (core `PlayQueue`, so phone and PC play in the same order);
  - the play mode (saved in `settings.json`);
  - the sleep timer (core `SleepTimer`).
- ExoPlayer only ever holds the **current song**. When it ends, the engine loads
  the next one. Repeat-one uses ExoPlayer's own loop, so it has no gap. `QueuePlayer` (a
  `ForwardingPlayer`) routes next/previous from the notification to the engine.
- App-only session commands (`SessionContract`): `PLAY_LIST(list, start)`, `PLAY_EXPR`, `SET_MODE`,
  `SET_TIMER`, `CANCEL_TIMER`, `SET_VOLUME`, `SET_VOLUME_BOOST`, `SET_VOLUME_SLIDER`, `SET_NORMALIZATION`,
  `WIDGET_BUTTON`. Only this app's own controller may send them. The mode and
  the timer reach the screens as session extras whenever they change. The screens
  count down locally, so the service sends nothing every second.
- **Sleep timer:** "playing" means the user wants music and nothing (a call, another
  app) holds it back. It stays true while the next song loads. `AlarmTimerScheduler`
  wakes the engine at the countdown's end with an exact alarm (`USE_EXACT_ALARM`), because
  with audio offload the CPU may sleep. The 2.5 s fade runs in 50 ms volume steps under
  a wake lock that releases itself after a few seconds.
- **App volume** (SEMANTICS §13, `AppVolume`): `SET_VOLUME(percent, save)` and
  `SET_VOLUME_BOOST(on)` session commands; the engine sets the output volume to
  gain × fade. ExoPlayer's volume stops at 1, so `ExoOutput` adds the gain above 1
  with a `LoudnessEnhancer` on the player's audio session, created only while needed.
- **Normalization** (SEMANTICS §14): the engine gets a `LevelSource` port. An unmeasured
  song is loaded paused and started once measured (`AudioOutput.play`); `SongLevels`
  answers within 3 s, keeps late results, and the engine asks it to measure
  `PlayQueue.upcoming()` ahead. Output volume = normalization × app volume × fade.
  Decoding costs CPU once per song, at background priority.
- **Listens** (SEMANTICS §15): the engine adds up playing time per pass (its scheduler
  clock) and calls `onListened` once a pass reaches half the song or 4 min; `ExoOutput`
  reports repeat-one loops (`onTrackLooped`). The service records it in `PlayCounts`
  with the wall clock; the next sync uploads `plays/<me>.json`.
- **Widget** (UI.md §5): its buttons are broadcasts to `PlayerWidget`, which opens a
  short-lived MediaController and sends `WIDGET_BUTTON`. A controller, not an intent
  that starts the service, so a Play that finds nothing to resume never leaves a
  foreground service without a notification. The service saves `lastPlayed`
  (settings.json) on each song change and pause, and on Play with nothing loaded
  waits for the catalog (5 s at most), replays that source from that song, and seeks.
- Audio offload is enabled where the phone supports it. Audio focus and "headphones
  unplugged" are handled by ExoPlayer.

### 3.5 Scanning
- `ScanService.scan()` runs at app start and when `MediaObserver` fires. The
  observer is registered only while the app is in the foreground and debounced
  by 2 s.
- The scan query reads only the needed columns. Files whose size and mtime
  match `FileIndex` are not touched. New or changed files go to
  `Fingerprinter`, one at a time, at background priority.
- Results: a file whose songId is marked is linked as that song's local file;
  otherwise it becomes a candidate (shown in **New**).

### 3.6 Battery and CPU rules (all code must follow them)
- Nothing runs in the background except playback and WorkManager sync jobs.
  The only wake lock of our own is the sleep timer's fade (a few seconds, with a
  timeout). Media3 handles playback's.
- Lists use RecyclerView + DiffUtil. Search filters precomputed normalized strings.
- Artwork is not loaded in v1. If added later: small sizes only, through a
  cache with a memory cap.
- I/O is streaming, never whole audio files in memory.
- UI ticks (progress bar, timer countdown) run only while visible.

### 3.7 Permissions
`READ_MEDIA_AUDIO` (`READ_EXTERNAL_STORAGE` up to Android 12), `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`, `USE_EXACT_ALARM`
(`SCHEDULE_EXACT_ALARM` up to Android 12); from milestone 5: `INTERNET`,
`ACCESS_NETWORK_STATE`. Media notifications don't need `POST_NOTIFICATIONS`.

## 4. PC (Python server + web page)

### 4.1 Layout

```
desktop/
  start_setmusicplayer.pyw     launcher (Startup folder shortcut, or `python start_setmusicplayer.pyw --open`)
  requirements.txt             fastapi, uvicorn, httpx, google-auth, google-auth-oauthlib, mutagen, python-multipart, pillow
  setmusicplayer/
    core/                      same modules as §2
    launcher.py                single-instance check, logging, uvicorn on 127.0.0.1, --open
    data/
      paths.py                 %APPDATA%\SetMusicPlayer and the default music folder
      files.py                 atomic JSON writes, OutboxFile
      device.py                device.json (id, name = host name)
      settings.py              settings.json (play mode, timer, sync switch, volume settings) and config.json (port, musicFolder)
      levels.py                levels.json: each song's measured peak and loudness (SEMANTICS §14)
      tags.py                  mutagen → title/artist/duration, sample rate
      drive.py                 DriveRest (httpx), port of DriveRest.kt
      auth.py                  OAuth loopback flow (Desktop client), token.json
    library/
      store.py                 LibraryStore: commands → ops → outbox → state → view (all mutations on the event loop)
      file_index.py            files/index.json: path → songId, size, mtime
      music_folder.py          the music folder: listing, safe names, atomic copies in
      watcher.py               FolderWatcher: rescans the music folder every 30 s; its lock guards the folder
      importer.py              dropped uploads → (already present? just mark) else copy into the music folder → mark
      catalog.py               view + file index → what the page shows (songs, New, playlists ranked by listens, playable files)
      covers.py                embedded covers → 600 px JPEGs in covers/ (empty file = none), port of Covers.kt
      play_counts.py           plays.json: this PC's listen stats + other devices' (port of PlayCounts.kt)
      youtube.py               PC only: a YouTube link → yt-dlp → the native AAC m4a, tagged (thumbnail as cover), fingerprinted, duplicate check, kept in New
    sync/
      drive.py                 the Drive interface the engine needs (port of Drive.kt)
      state.py                 sync.json
      engine.py                SyncEngine (same steps as SyncEngine.kt, play counts included)
      audio.py                 AudioSync (same steps as AudioSync.kt)
      controller.py            sync switch, sign-in, 30 s loop + 3 s debounced push, visible errors
    server/
      container.py             builds and starts every part above
      app.py                   FastAPI app factory, local-only guard, static web page
      api.py                   REST endpoints (§4.3) and /audio/{songId} with HTTP Range
      events.py                Server-Sent Events: "library", "sync", "downloads"
      player.py                the play queue (core PlayQueue) and the saved play mode
  web/
    index.html  style.css  generated/ (tokens.css, icons.js from design/)
    js/ main.js  api.js  store.js  router.js  player.js  media.js  timer.js  search.js  files.js  strings.js  ui.js
        covers.js  sound.js  volume.js  normalizer.js  levels.js  levelsWorker.js  listens.js
    js/views/ common.js  playlists.js  playlist.js  dynamicEditor.js  allSongs.js  new.js  nowPlaying.js  settings.js
```

### 4.2 Process model
- One Python process. uvicorn runs on `127.0.0.1:<port>` only (`config.json`,
  default 8765).
- One asyncio event loop. Every library mutation happens on it. Blocking work
  (fingerprinting, tag reading, Drive transfers) goes through `asyncio.to_thread`.
  The watcher's lock is shared with the importer and AudioSync, so a scan never
  sees a file whose index entry isn't written yet.
- **Single instance:** if the port is already taken by SetMusicPlayer (checked
  with `GET /api/ping`), the launcher exits quietly.
- Logs go to `%APPDATA%\SetMusicPlayer\logs\app.log`, rotating at 1 MB × 3.
- The launcher never opens a browser at Windows startup. Run by hand with
  `--open`, it opens `http://localhost:<port>`.
- **Local only:** requests must use the host `127.0.0.1` or `localhost`, and
  every request that changes something must carry the header
  `X-SetMusicPlayer: 1`. Other web sites can't send that header without a
  CORS preflight, which is never allowed, and DNS rebinding fails the host check.

### 4.3 HTTP API (the web page's only access to data)

| Method & path | Purpose |
|---|---|
| `GET /api/ping` | liveness and instance check |
| `GET /api/library` | effective library: songs (with `cover`, the file's version), All songs, New, playlists (evaluated song ids, broken flag, formula, `usedBy`, `dependents`), scan progress, music folder |
| `GET /api/events` | SSE stream: `library`, `sync` events → the page refetches |
| `POST /api/commands` | `{"type": "addSongs", ...}`, one endpoint mapping 1:1 to core commands; errors are core's `CommandError` (409) |
| `POST /api/upload` | multipart `files` (drag & drop, "Add songs") → import and mark |
| `GET /api/queue`, `POST /api/queue` `{list, start}` or `{expr, start}` | current queue (with the `upcoming` song); play a list, or a combination that isn't saved (core `PlayQueue`) |
| `POST /api/queue/next`, `/previous`, `/ended`, `PUT /api/queue/mode` | queue steps and play mode |
| `GET /audio/{songId}` | audio stream (Range support) |
| `GET /cover/{songId}?v=` | the embedded cover as a JPEG (cached for good: `v` changes with the file), or 404 |
| `GET /api/levels`, `PUT /api/levels/{songId}`, `GET /api/levels/{songId}/source` | measured levels (the page measures); the file's sample rate to decode at |
| `GET /api/sync`, `POST /api/sync/on`, `/off`, `/now`, `/signin` | sync switch, Google sign-in, status and last error |
| `POST /api/player/listened` `{songId}` | the page heard a song long enough: one listen (SEMANTICS §15), stamped with the server's clock |
| `GET /api/downloads`, `POST /api/downloads` `{url}`, `POST /api/downloads/{id}/ok`, `DELETE /api/downloads/{id}` | YouTube downloads (PC only): list, start, keep (OK), delete a wrong one |
| `GET/PUT /api/settings` | play mode, last timer minutes, music folder, app volume, volume boost, volume slider, normalization, playlist order root (`playlistSizeRoot`, 1–5 in steps of 0.5) |

There is one command endpoint instead of one route per action. Adding a
command to core makes it available to the page with no new route.

### 4.4 Web page
- Plain ES modules, no framework, no build. `store.js` keeps the last
  `/api/library` response and notifies views. `router.js` is a hash router
  (`#/playlists`, `#/playlist/<id>`, …).
- `player.js` drives a single `<audio>` element. The server decides the queue
  (core `PlayQueue`); the page asks for the next or previous song. "Previous"
  more than 5 s into a song restarts it.
- `listens.js` (SEMANTICS §15) adds up the time the `<audio>` element is
  actually playing (`performance.now()` between `playing` and
  `pause`/`waiting`/`ended`) and tells the server once a pass reaches half the
  song or 4 min. `player.js` starts a new pass when a song loads, when
  *Previous* restarts it, and when repeat-one loops (the element seeks back to
  0 on its own; the page's own seeks are told apart).
- The New tab has a YouTube link field (PC only). Each download shows a card:
  progress, then the song plays once and you pick **OK** (keep it in New) or
  **Delete** (a wrong link). If the audio is already on the PC (same songId,
  FORMAT §1.1) nothing is kept and the card names the song it matches.
  - Quality: only YouTube's own AAC m4a stream is downloaded and nothing is
    re-encoded (ffmpeg only re-wraps it). Re-encoding the better Opus stream
    to m4a would look like higher quality without being better. The
    "drc" (loudness-squashed) copies are skipped. A video with no m4a audio
    is refused with a message.
  - The kept file is `owner: "user"` (FORMAT §7) in the music folder, named
    "Artist - Title.m4a" with those tags written in. The video's thumbnail is
    its cover: the biggest one that downloads, black bars trimmed, cropped to
    the centered square, embedded as a JPEG (the songId doesn't change: it
    hashes only the audio data). "user", not "app", so
    AudioSync never deletes it while it isn't in the library yet.
  - yt-dlp needs a JavaScript runtime and ffmpeg for YouTube; the pip packages
    `deno` and `imageio-ffmpeg` bring them, so nothing else is installed.
- `covers.js` shows a song's cover over its tile's icon (rows, mini player, Now
  playing); without one the icon stays.
- `sound.js` sets the output volume, normalization × app volume × timer fade
  (SEMANTICS §13). `audio.volume` stops at 1, so after the first click or key
  press the `<audio>` element plays through a Web Audio `GainNode`; it is
  connected only once the `AudioContext` runs, so music never goes silent. The
  gain formulas are in `volume.js` (pure).
- `normalizer.js` (SEMANTICS §14): a song is fetched, decoded with an
  `OfflineAudioContext` at the file's own sample rate (no resampling) and
  measured in a worker (`levels.js`, a port of `LevelMeter.kt`), one song at a
  time; the result goes to `levels.json`. Playback waits for a measurement at
  most 3 s; the queue's `upcoming` song is measured ahead.
- `media.js` mirrors the player into the Media Session API: keyboard media
  keys and the Windows media overlay show the current song and play, pause,
  skip and seek through the same `player.js` functions as the page's buttons.
- `timer.js` and `search.js` are direct ports of core `timer.py` and
  `search.py`. `tests/test_web_spec.py` runs `spec/testcases/timer.json` and
  `search.json` against them (with node). The fade uses `audio.volume`.
- Reordering uses native HTML5 drag & drop on the row's handle and sends a
  `moveSong` command.
- The page derives no library rules itself: what can be deleted (`usedBy`) and
  which playlists can't be used in a formula (`dependents`) come from the server.

## 5. Shared test cases

```
spec/testcases/
  random.json       SplitMix64, nextInt, generated ids
  fingerprint.json  synthetic files (described as byte segments) → payload range + songId
  clock.json        now/observe sequences
  codec.json        round trips and rejected inputs
  merge.json        op sets → canonical state (every order, split-and-merge, repetition)
  view.json         All songs order, playlist list, counted members
  expr.json         evaluation results and broken flags
  positions.json    keyBetween results and errors
  commands.json     state + command → ops or error
  queue.json        play modes step by step
  timer.json        sleep timer event sequences
  search.json       normalization and matching
  plays.json        listen update, weights, playlist order, plays file decoding
```

Each area is one JSON file holding a `cases` array (see `spec/testcases/README.md`).
Runners:
- Kotlin: `android/core/src/test/.../SpecTest.kt`, run with `./gradlew :core:test`.
- Python: `desktop/tests/test_spec.py`, run with `python -m pytest`.

Random generators (playlist ids, shuffle) take an injected source. Tests use
SplitMix64 (SEMANTICS §11), so both platforms produce identical sequences.

## 6. How to extend (checklists)

- **New operation type:** FORMAT §6 → SEMANTICS (effect + command) → test
  cases → `core.model` + `core.merge` + `core.commands` on both platforms →
  UI. Older apps reject unknown ops (FORMAT rules), so a new op type needs a
  format version bump (SYNC §7).
- **New set operator:** FORMAT §4.1 + SEMANTICS §4 → `expr` test cases → `core.expr` ×2
  → operator list in the dynamic editor (phone and web).
- **New screen:** Android fragment + ViewModel reading `LibraryView`; web
  `views/*.js` reading `store.js`. No business logic in either.
- **New setting:** add a field to `settings.json` or `config.json` with a
  default (old files still load).

## 7. Conventions
- Kotlin: official style, no `!!` outside tests.
- Python 3.11+, type hints everywhere, `ruff` for lint/format, `pytest`.
- JS: ES2020 modules, no globals, JSDoc types on public functions.
- Commit per milestone step. `core` changes always come with test cases.
