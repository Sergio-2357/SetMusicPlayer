# SetMusicPlayer — Plan

A playlist-centred music player for **Android** (main app) and **PC** (local web
app), synchronised through **Google Drive**. Its distinguishing feature is
**dynamic playlists** built with set operations.

Status: plan agreed, no code yet.

---

## 1. Guiding principles

- **Light on CPU, RAM and battery** (target: an older Xiaomi phone on HyperOS).
  App/file size is not a concern.
- **Only the requested features.** Anything extra is proposed first, never added silently.
- **Structured for future growth:** pure logic separated from platform code,
  a written data spec, and shared test cases for both implementations.

## 2. Technology

| Part | Choice | Reason |
|---|---|---|
| Android UI | Kotlin + classic View system (RecyclerView, ViewBinding) | Lower CPU/RAM and faster start than Compose on old devices |
| Playback | AndroidX Media3 (ExoPlayer + MediaSessionService) | Efficient decoding, background play, lock-screen/headset controls |
| Battery | Media3 **audio offload** when the device supports it | Decoding on the audio DSP lets the CPU sleep with the screen off |
| Storage (phone & PC) | Small JSON files, state held in memory | A few hundred KB of data; no database needed |
| Drive (phone) | Google Identity `AuthorizationClient` + Drive REST v3 via OkHttp | Lighter than the official Java client |
| PC server | Python 3.11+, FastAPI + uvicorn, `google-auth-oauthlib` | Simple, structured, runs from the Startup folder |
| PC UI | Plain HTML + JS ES modules, browser `<audio>` | No build step, no Node |
| Android target | minSdk 33 (Android 13), targetSdk latest | Older HyperOS devices run Android 13/14 (to be confirmed by user) |

## 3. Repository layout

```
/spec/                 Data format + operation semantics (source of truth)
  testcases/*.json     Shared input → expected output vectors
/android/
  core/                Pure Kotlin (no Android): model, set algebra, op log, reducer, search
  app/                 Android: scanner, store, sync, playback, UI
/desktop/
  setmusicplayer/      Python package
    core/              Mirror of android/core, tested against the same vectors
    store/ scanner/ drive/ sync/ server/
  web/                 index.html + ES modules
  start_setmusicplayer.pyw   Startup-folder launcher (no console window)
/docs/                 PLAN.md, SETUP.md (Google Cloud, Xiaomi settings, PC install)
```

## 4. Concepts and data model

### 4.1 Detected audio vs. marked songs
- The app **detects** every audio file it can access. Detected files are
  **candidates**, not songs.
- The user **marks** a candidate to make it a **song**. Only marked songs:
  - belong to the library ("All songs"),
  - can be in playlists,
  - are uploaded to Drive and synced.
- Candidates are **device-local** and never synced.
- **"Delete entirely" = unmark** (with a confirmation dialog): the song leaves
  All songs and every playlist on every device, and its Drive copy is deleted.
- Adding a candidate to a playlist marks it automatically (a playlist can only
  contain songs).

### 4.2 Song identity
`songId` = SHA-256 of (file size + first 256 KB + last 256 KB), computed once
per file and cached by (path, size, modified-time). It is the same on every device and
deduplicates the same song downloaded twice, at a fraction of the cost of
hashing whole files on first scan.

### 4.3 Entities
- **Song** (synced): `id`, `title`, `artist`, `durationMs`, `ext`,
  `originalName`, `markedAt`, `driveFileId`.
- **Local file map** (per device, not synced): `songId → local path/URI`.
- **Playlist** (synced): `id`, `name`, `kind`:
  - `static`: ordered list of song ids (new songs appended).
  - `dynamic`: an expression.
- **All songs**: a built-in, read-only playlist = all marked songs, newest marked first.

### 4.4 Dynamic playlist expressions
Stored as a tree, e.g.

```json
{"op": "difference", "args": [{"ref": "all"}, {"ref": "pl_sad"}]}
```

- Operators: `union` (n-ary), `intersection` (n-ary), `difference`
  (A − B − C…), `symmetric_difference` (binary).
- Operands: playlist references (`all`, static or dynamic playlists).
- **UI:** one operator plus a list of operand playlists. Nesting is done by
  referencing another dynamic playlist. The tree format allows richer editing later.
- Cycles are rejected when saving.
- **Result order** (for "In order" play): union = first operand's order, then
  new songs from the next operands; intersection/difference = first operand's order;
  symmetric difference = A-only songs in A order, then B-only in B order.
- A playlist used by a dynamic playlist **cannot be deleted**; the dialog lists
  which dynamic playlists use it.

## 5. Features

### 5.1 Song detection (Android)
- Source: Android media database (MediaStore), all accessible volumes, Downloads included.
- Automatically excluded: ringtones, notifications, alarms, call/voice recordings,
  WhatsApp/Telegram voice notes.
- On app start, a diff against known files finds new ones. While the app is open,
  a content observer catches new downloads instantly. There is no background
  service for detection.
- **New** screen: unmarked candidates, newest first, with one-tap mark and add to playlist.

### 5.2 Search
Case- and accent-insensitive substring match on title, artist and filename. Available in:
- the song picker (add songs to a playlist),
- the playlist picker (add operands to a dynamic playlist),
- the playlist list (find a playlist to play),
- the All songs and New screens.

### 5.3 Playback
- Play a whole playlist (static, dynamic or All songs).
- Modes: **Repeat one** (forever), **Shuffle** (no repeat until all played),
  **In order** (loops at the end).
- The queue is built when playback starts; playlist edits apply next time.
- Notification and lock-screen controls (required for background playback).

### 5.4 Sleep timer (phone and PC)
- Timer button opens a minutes picker. While running, it shows the remaining time
  and offers cancel.
- When time is up: about 2.5 s **fade-out**, then stop.
- The countdown **freezes while paused** and resumes on play.
- On the phone it lives in the playback service, so it survives the app
  closing and the screen being off. After it fires, the service shuts down so
  the phone can sleep.

### 5.5 Google Drive sync
- One sign-in per device. Scope `drive.file`: the app only sees files it created.
- Drive folder `SetMusicPlayer/`:
  - `songs/<songId>.<ext>`: audio of marked songs,
  - `log/<deviceId>.jsonl`: each device's **own** change log,
  - `snapshot.json`: periodic compaction.
- **Conflict-free design:** devices never write the same file. State = fold of
  all logs ordered by (hybrid logical clock, deviceId). Each field and each
  playlist membership is last-writer-wins, so offline edits on phone and PC merge.
- **Operations:** `song.mark`, `song.unmark`, `playlist.create`,
  `playlist.rename`, `playlist.delete`, `playlist.addSong`,
  `playlist.removeSong`, `playlist.setExpression`. Unmark invalidates
  memberships added before it.
- **Phone triggers:** app open/foreground, a few seconds after a local
  change, and one periodic WorkManager job. Nothing runs while idle. Audio
  transfers on Wi-Fi only; metadata on any network.
- **Phone downloads:** songs marked elsewhere (e.g. PC) download to
  `Music/SetMusicPlayer/`. If such a song is later unmarked, the app removes
  the copy it downloaded. Files the user downloaded are never deleted.
- To verify early in step 5: `drive.file` access shared between the Android and
  desktop OAuth clients of the same Cloud project. Fallback: full `drive` scope
  (works for personal use, shows an "unverified app" notice once).

### 5.6 PC
- `start_setmusicplayer.pyw` in the Windows Startup folder. It runs one
  instance with no window and serves on `127.0.0.1:<port>` only.
- Data in `%APPDATA%\SetMusicPlayer` (logs, token, audio cache).
- **Watched folder** (default: Downloads, configurable), checked every ~30 s.
  New audio appears in the PC's own New list as candidates.
- **Drag & drop / "Add songs" button** on the page: files are copied into the
  PC library folder and marked immediately.
- Marked songs from other devices are pre-downloaded into the cache.
- Sync: poll Drive's change feed about every 30 s (no battery concern).
- The web page has the same playlists, dynamic playlists, search, play modes and sleep timer.

## 6. Code structure

**android/core** (pure Kotlin, unit-tested with the shared vectors)
`model/`, `expr/` (evaluate, validate, cycle check), `oplog/` (ops, HLC,
reducer), `search/` (normalisation, matching).

**android/app**
`scanner/` (MediaStore query, exclusions, observer, hash cache) ·
`store/` (JSON persistence) · `auth/` · `sync/` (DriveClient, SyncEngine,
SyncWorker) · `playback/` (PlaybackService, QueueBuilder, SleepTimer) ·
`ui/` (New, All songs, Playlists, Playlist detail, Dynamic editor, pickers,
mini-player, timer dialog).

**desktop/setmusicplayer**: the same layering: `core/`, `store/`, `scanner/`
(folder watcher), `drive/`, `sync/`, `server/` (REST API + audio streaming),
plus `web/`.

## 7. Milestones

1. `/spec` + `android/core` + `desktop/core` with shared test vectors.
2. Android: scanning, New list, marking, static playlists, All songs, search.
3. Android: playback service, modes, sleep timer.
4. Android: dynamic playlists (editor, evaluation, delete protection).
5. Android: Drive sign-in and sync.
6. PC: server, watched folder, drag & drop, sync, web UI, sleep timer.
7. Startup launcher and `docs/SETUP.md` (Google Cloud project with OAuth in
   "In production" mode so tokens don't expire every 7 days; Xiaomi
   battery "No restrictions" and Autostart; PC install).

## 8. Not included (possible later, only on request)

Manual reordering of static playlists, editing song metadata, queue/"play
next", equaliser, lyrics, iOS.
