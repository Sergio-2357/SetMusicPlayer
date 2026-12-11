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
    drive/   DriveRest (Drive v3 REST over HttpURLConnection, streamed transfers)
    auth/    GoogleAuth (AuthorizationClient → access token)
  library/
    LibraryStore         owns LibraryState; executes commands; StateFlow<LibraryView>
    FileIndex            files/index.json: local files ↔ songIds (fingerprint cache)
    ScanService          scans MediaStore, fingerprints new files one at a time on a
                         low-priority thread
    Catalog              LibraryView + file index → what screens list (songs, New, playlists)
  sync/
    Drive                the port to Drive (DriveRest; FakeDrive in tests)
    SyncEngine           SYNC.md §2–5: bootstrap, push, pull, compaction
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
  (`SessionContract.Extras`). The controller stays connected while the app is in
  the background, and each time the app comes back it asks the service for the
  current state (`GET_STATE`), so a song change made while away always shows.
- `PlaybackEngine` holds everything except decoding, and is tested on the JVM with
  fakes:
  - the queue (core `PlayQueue`, so phone and PC play in the same order);
  - the play mode (saved in `settings.json`);
  - the sleep timer (core `SleepTimer`).
- ExoPlayer only ever holds the **current song**. When it ends, the engine loads
  the next one. Repeat-one uses ExoPlayer's own loop, so it has no gap. `QueuePlayer` (a
  `ForwardingPlayer`) routes next/previous from the notification to the engine.
- App-only session commands (`SessionContract`): `PLAY_LIST(list, start)`, `SET_MODE`,
  `SET_TIMER`, `CANCEL_TIMER`. Only this app's own controller may send them. The mode and
  the timer reach the screens as session extras whenever they change. The screens
  count down locally, so the service sends nothing every second.
- **Sleep timer:** "playing" means the user wants music and nothing (a call, another
  app) holds it back. It stays true while the next song loads. `AlarmTimerScheduler`
  wakes the engine at the countdown's end with an exact alarm (`USE_EXACT_ALARM`), because
  with audio offload the CPU may sleep. The 2.5 s fade runs in 50 ms volume steps under
  a wake lock that releases itself after a few seconds.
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
  start_setmusicplayer.pyw     launcher for the Startup folder
  requirements.txt             fastapi, uvicorn, httpx, google-auth, google-auth-oauthlib, mutagen
  setmusicplayer/
    core/                      same modules as §2
    data/
      files.py                 JsonFileStore, OutboxFile
      tags.py                  mutagen → title/artist/duration
      drive.py                 DriveApi (httpx)
      auth.py                  OAuth loopback flow, token.json
    library/
      store.py                 LibraryStore (all mutations on the event loop)
      file_index.py            files/index.json
      watcher.py               FolderWatcher: rescans watchFolder every 30 s
      importer.py              dropped uploads → (already present? just mark) else audio/<songId>.<ext> → mark
    sync/
      engine.py                SyncEngine (same steps as Android)
      scheduler.py             30 s pull loop + 3 s debounced push
    server/
      app.py                   FastAPI app factory, startup/shutdown of background tasks
      api.py                   REST endpoints (§4.3)
      events.py                Server-Sent Events: "library changed", "sync status"
      audio.py                 /audio/{songId} streaming with HTTP Range
  web/
    index.html  style.css
    js/ api.js  store.js  router.js  player.js  timer.js  search.js
    js/views/ playlists.js  playlist.js  dynamicEditor.js  allSongs.js  new.js  settings.js
```

### 4.2 Process model
- One Python process. uvicorn runs on `127.0.0.1:<port>` only.
- One asyncio event loop. Blocking work (fingerprinting, tag reading, Drive
  transfers) goes through `asyncio.to_thread`.
- **Single instance:** if the port is already taken by SetMusicPlayer (checked
  with `GET /api/ping`), the launcher exits quietly.
- Logs go to `%APPDATA%\SetMusicPlayer\logs\app.log`, rotating at 1 MB × 3.
- The launcher never opens a browser at Windows startup. Run by hand with
  `--open`, it opens `http://localhost:<port>`.

### 4.3 HTTP API (the web page's only access to data)

| Method & path | Purpose |
|---|---|
| `GET /api/ping` | liveness and instance check |
| `GET /api/library` | effective library: songs, playlists (with evaluated song ids and broken flags), candidates |
| `GET /api/events` | SSE stream: `library`, `sync` events → the page refetches |
| `POST /api/commands` | `{"type": "addSongs", ...}`, one endpoint mapping 1:1 to core commands |
| `POST /api/upload` | multipart drag & drop → import and mark |
| `GET /api/queue?playlist=&mode=&start=&seed=` | queue built by core `QueueBuilder` |
| `GET /audio/{songId}` | audio stream (Range support) |
| `GET /api/auth/status`, `POST /api/auth/login`, `POST /api/auth/logout` | Google sign-in |
| `GET/PUT /api/settings` | play mode, last timer minutes, watch folder |

There is one command endpoint instead of one route per action. Adding a
command to core makes it available to the page with no new route.

### 4.4 Web page
- Plain ES modules, no framework, no build. `store.js` keeps the last
  `/api/library` response and notifies views. `router.js` is a hash router
  (`#/playlists`, `#/playlist/<id>`, …).
- `player.js` drives a single `<audio>` element from a queue fetched from the
  server. When the mode changes, it asks for a new queue starting at the current song.
- `timer.js` implements SEMANTICS §8 directly (about 60 lines). The fade uses
  `audio.volume`.
- Reordering uses native HTML5 drag & drop and sends a `moveSong` command.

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
  UI. Older apps ignore unknown ops, but if ignoring would corrupt meaning,
  bump the format version (SYNC §7).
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
