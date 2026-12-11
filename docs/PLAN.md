# SetMusicPlayer — Plan

A playlist-centred music player for **Android** (main app) and **PC** (local web
app), synchronised through **Google Drive**. Its distinguishing feature is
**dynamic playlists** built with set operations.

Status: milestones 1–5 done (Android app and shared core); milestone 6 (PC) next.
Detailed specs: [`spec/FORMAT.md`](../spec/FORMAT.md),
[`spec/SEMANTICS.md`](../spec/SEMANTICS.md), [`spec/SYNC.md`](../spec/SYNC.md),
[`docs/ARCHITECTURE.md`](ARCHITECTURE.md).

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
| Android target | minSdk 29 (Android 10), targetSdk 36 | Every HyperOS phone runs Android 13 or newer; 29 leaves margin |

## 3. Repository layout

```
/spec/          FORMAT.md, SEMANTICS.md, SYNC.md + testcases/ (source of truth)
/android/       :core (pure Kotlin) + :app (Android)
/desktop/       setmusicplayer/ (Python package) + web/ + start_setmusicplayer.pyw
/docs/          PLAN.md, ARCHITECTURE.md, SETUP.md
```

Details: [`ARCHITECTURE.md`](ARCHITECTURE.md).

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
`songId` = SHA-256 over the **audio data only, ignoring tags**: payload size +
first 256 KB + last 256 KB of the payload. It is computed once per file and cached by
(path, size, modified-time). The same audio has the same id on every device,
even if its tags differ. This is how duplicates are avoided: a song added on the PC
that already exists on the phone (e.g. exported from the old player, unmarked)
**reuses the phone's file** instead of downloading a second copy. Rules:
[`spec/FORMAT.md`](../spec/FORMAT.md) §1.1 and [`spec/SYNC.md`](../spec/SYNC.md) §4.

### 4.3 Entities
- **Song** (synced): `id`, `title`, `artist`, `durationMs`, `ext`,
  `originalName`, marked flag (unmarked songs stay as tombstones).
  Exact schema: [`spec/FORMAT.md`](../spec/FORMAT.md) §4.
- **Local file map** (per device, not synced): `songId → local path/URI`.
- **Playlist** (synced): `id`, `name`, `kind`:
  - `static`: ordered set of song ids (no duplicates; new songs go to the end;
    **manual reordering** by drag & drop on phone and PC).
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
- Drive folder `SetMusicPlayer/`: `songs/` (audio of marked songs), `ops/`
  (immutable batches of changes, one file per batch, named by device),
  `snapshots/` (one per device, for compaction). See [`spec/FORMAT.md`](../spec/FORMAT.md) §5.
- **Conflict-free design:** devices never write the same file. Each field and each
  playlist membership is a last-writer-wins register stamped with a hybrid logical
  clock, so offline edits on phone and PC merge in any order. See
  [`spec/SEMANTICS.md`](../spec/SEMANTICS.md) §2 and [`spec/SYNC.md`](../spec/SYNC.md).
- **Operations:** `song.mark`, `song.unmark`, `song.rename`, `playlist.create`,
  `playlist.rename`, `playlist.delete`, `playlist.addSong`,
  `playlist.removeSong`, `playlist.moveSong`, `playlist.setExpression`. Unmark invalidates
  memberships added before it.
- **Phone triggers:** app open/foreground, a few seconds after a local
  change, and one periodic WorkManager job. Nothing runs while idle. Any
  network (Wi-Fi or mobile data) is used.
- **Phone downloads:** songs marked elsewhere (e.g. PC) download to
  `Music/SetMusicPlayer/`. If such a song is later unmarked, the app removes
  the copy it downloaded. Files the user downloaded are never deleted.
- **Drive space:** audio is stored at its original size, never re-encoded
  (library ~8.4 GB, Drive account 15 GB). Revisit only if space runs short.
- To verify early in step 5: `drive.file` access shared between the Android and
  desktop OAuth clients of the same Cloud project. Fallback: full `drive` scope
  (works for personal use, shows an "unverified app" notice once).

### 5.6 PC
- `start_setmusicplayer.pyw` in the Windows Startup folder. It runs one
  instance with no window and serves on `127.0.0.1:<port>` only.
- Data in `%APPDATA%\SetMusicPlayer` (logs, token, sync state).
- **Music folder** (default: `Music\SetMusicPlayer`, configurable), checked every ~30 s.
  Only audio in it counts: new files appear in the PC's own New list as
  candidates. Anything else must be moved there, or dropped on the page.
- **Drag & drop / "Add songs" button** on the page: files are copied into the
  PC library folder and marked immediately.
- Marked songs from other devices are downloaded into the music folder.
- Sync: poll Drive's change feed about every 30 s (no battery concern).
- The web page has the same playlists, dynamic playlists, search, play modes and sleep timer.

## 6. Code structure

See [`ARCHITECTURE.md`](ARCHITECTURE.md): layers (core → data → services → ui),
module lists for Android and PC, data flow, playback, HTTP API, shared test cases,
and extension checklists.

## 7. Milestones

1. `/spec` + `android/core` + `desktop/core` with shared test vectors.
2. Android: scanning, New list, marking, static playlists, All songs, search.
3. Android: playback service, modes, sleep timer.
4. Android: dynamic playlists (editor, evaluation, delete protection).
5. Android: Drive sign-in and sync.
6. PC: server, music folder, drag & drop, sync, web UI, sleep timer.
7. Startup launcher and `docs/SETUP.md` (Google Cloud project with OAuth in
   "In production" mode so tokens don't expire every 7 days; Xiaomi
   battery "No restrictions" and Autostart; PC install).

## 8. TODO after milestone 7 (requested extras)

- **Cover art (Android done; PC: docs/PC_CHANGES.md).** Show the image embedded
  in audio files (e.g. the ID3 `APIC` picture in .mp3). Covers sync through the
  audio files themselves, which go to Drive byte for byte; there is no separate
  cover file on Drive (decided: option A). Known gap: if two devices each have
  their own copy of a song and only one copy has a cover, only that device shows it.
- **Materialize a dynamic playlist (Android done; PC: docs/PC_CHANGES.md).** Turn a dynamic playlist into a normal one
  holding the songs it has right now (a snapshot; later changes to its sources
  no longer affect it).
- **Temporary playlist (Android done; PC: docs/PC_CHANGES.md).** Play a set combination (e.g. the union of two
  playlists) without saving a dynamic playlist: it exists only as the current
  play queue and is gone when something else is played.
- **App volume (Android done; PC: docs/PC_CHANGES.md).** A separate volume slider in the
  app that multiplies the phone's own volume, for fine control at low volumes
  (where each phone volume step is a big jump). Applied as the player's volume;
  the sleep timer's fade must multiply with it, not replace it. A setting lets it
  go up to 200% (SEMANTICS §13). Hidden unless turned on in Settings.
- **Volume normalization (Android done; PC: docs/PC_CHANGES.md).** A setting:
  off, same loudness or same peak. Each song is measured once (SEMANTICS §14).
- **Home-screen widget (Android done; Android only).** 4 × 2: the song playing
  or played last with its cover, previous / play-pause / next, like Xiaomi's own
  music player widget. Play resumes the last song after the app was closed (UI.md §5).
- **Playlists ordered by listens (Android done; PC: docs/PC_CHANGES.md).** Each
  listen updates a per-song counter and an exponentially decayed score (half-life
  30 days); the Playlists tab sorts by the sum over each playlist's songs, then by
  name. Shared through `plays/<deviceId>.json` on Drive, outside the library
  format (SEMANTICS §15).

## 9. Not included (possible later, only on request)

Editing song metadata, queue/"play
next", equaliser, lyrics, iOS.
