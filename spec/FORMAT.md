# Data format (format version 1)

This file defines **what is stored**: identifiers, clocks, the library state,
operations, and the files on Google Drive and on each device. **How** the data
is interpreted (merging, playlist evaluation, ordering) is in
[`SEMANTICS.md`](SEMANTICS.md). **When and how** it moves between devices is
in [`SYNC.md`](SYNC.md).

Both implementations (Kotlin on Android, Python on PC) must follow this spec
exactly. The shared test cases in `spec/testcases/` are the executable version.

General rules:
- All files are UTF-8 JSON. Object key order has no meaning.
- Every top-level file has `"format": 1`. A reader that finds a higher number
  must not write anything to that store (see SYNC.md §7).
- Unknown fields inside a song's `meta` are preserved on rewrite; other unknown
  fields are ignored. An unknown set operator in an expression is preserved and
  makes that playlist "broken" (SEMANTICS §4).
- A new **op type**, **register** or **record field** that older apps would
  drop requires a format version bump (SYNC §7). An op of unknown type is an
  `UnsupportedFormat` error, never silently skipped.

---

## 1. Identifiers

| Name | Format | Example | Notes |
|---|---|---|---|
| `songId` | 32 lowercase hex chars | `"9f2c…e1"` | Content fingerprint, §1.1 |
| `playlistId` | 26 chars, Crockford base32, lowercase | `"01hz3k…"` | Random 128-bit |
| `deviceId` | 10 chars `[a-z0-9]` | `"k3p9x0a2mz"` | Random, created on first run |
| `"all"` | literal | `"all"` | Reserved id of the built-in **All songs** playlist |

### 1.1 Song fingerprint
The fingerprint covers the **audio payload only, not the tags**. Two copies
of the same audio with different tags (title, artist, cover…) get the **same
id**. This lets a song added on the PC match a file already on the phone even
if one of the copies had its tags edited.

```
payload = audio data range of the file (table below)
input   = u64_big_endian(len(payload)) ‖ first 256 KiB of payload ‖ last 256 KiB of payload
          (if len(payload) ≤ 512 KiB: u64_big_endian(len(payload)) ‖ whole payload)
songId  = lowercase_hex(SHA-256(input))[0:32]
```

| Container (detected by content, not extension) | Payload |
|---|---|
| FLAC (`fLaC`) | everything after the last metadata block, minus trailing tags (below) |
| WAV (`RIFF…WAVE`) | content of the first `data` chunk (chunks are 2-byte aligned) |
| MP4 / M4A (`ftyp` at byte 4) | content of the largest `mdat` box (first one on ties; 64-bit and to-end-of-file sizes supported) |
| Anything else (MP3, ADTS AAC, Ogg, Opus…) | the file minus trailing tags |

- **Leading tags:** every ID3v2 tag at the start is skipped before the container
  is detected. Header `ID3`, 4-byte syncsafe size; +10 bytes if the footer flag
  (0x10) is set.
- **Trailing tags:** repeatedly strip an ID3v1 tag (`TAG`, last 128 bytes) or an
  APEv2 tag (footer `APETAGEX` in the last 32 bytes; size from the footer, +32 if
  the "header present" flag bit 31 is set).
- **Parse errors** (truncated or inconsistent headers, a syncsafe byte ≥ 0x80, no
  `data`/`mdat`) and **empty payloads** fall back to the whole file. A file
  without any tags is therefore hashed whole.

- Only box/tag headers and the two 256 KiB windows are read, with random access.
  The cost is the same as before: about 0.5 MiB read per file.
- The fingerprint is computed once per file and cached (§7.2).
- Re-encoded audio (different bitrate or format) is different data and gets a
  different id. Detecting that would need acoustic fingerprinting, which is out of scope.
- Changing this algorithm changes ids, so it requires a format version bump (SYNC §7).

## 2. Clock (HLC)

Every change carries a **hybrid logical clock** timestamp: a string that sorts
correctly with plain string comparison.

```
hlc = <millis: 13 decimal digits, zero-padded> "-" <counter: 4 hex digits> "-" <deviceId>
e.g. "1765400000000-0000-k3p9x0a2mz"
```

- `millis` is wall-clock milliseconds since the Unix epoch.
- `counter` breaks ties within the same millisecond.
- `deviceId` makes every clock unique.
- The rules for generating and advancing clocks are in SEMANTICS.md §1.

## 3. Registers

A **register** is a value tagged with the clock of the change that set it:

```json
{"v": <value>, "c": "<hlc>"}
```

On merge, the register with the greater `c` wins (SEMANTICS.md §2).

## 4. Library state

The full synced state. The same schema is used for Drive snapshots (§5.3) and
the local state cache (§6.2).

```json
{
  "format": 1,
  "songs": {
    "<songId>": {
      "meta":       {"v": {"title": "…", "artist": "…", "durationMs": 215000,
                           "ext": "mp3", "originalName": "Song.mp3"},
                     "c": "<hlc>"},
      "marked":     {"v": true, "c": "<hlc>"},
      "unmarkedAt": "<hlc>",
      "title": {"v": "Intro 1", "c": "<hlc>"}
    }
  },
  "playlists": {
    "<playlistId>": {
      "kind":      "static" | "dynamic",
      "createdAt": "<hlc>",
      "name":      {"v": "Chill", "c": "<hlc>"},
      "deleted":   {"v": false, "c": "<hlc>"},
      "expr":      {"v": <Expr> | null, "c": "<hlc>"},
      "members": {
        "<songId>": {
          "in":  {"v": true, "c": "<hlc>"},
          "pos": {"v": "a0V", "c": "<hlc>"}
        }
      }
    }
  }
}
```

Field notes:
- A field that is not known yet is **omitted**. Records can be created lazily by
  ops that arrive before the op that creates them (SEMANTICS §2). Empty
  `members` are omitted too.
- `songs` contains every song that was **ever** marked; unmarked ones stay as
  tombstones (`marked.v = false`). Tombstones are what stop a deleted song from
  coming back from another device.
- `meta` is read from the file's tags when the song is first marked. `title`
  falls back to the file name without its extension; `artist` may be `""`.
- `unmarkedAt` is the greatest clock of any unmark of this song (SEMANTICS.md §3).
- `title` (optional) is a title set in the app (`song.rename`, SEMANTICS §12); it
  overrides `meta.title` wherever the song is shown. It and `song.rename` were added
  to format 1 before any library had been synced, so no version bump was needed.
- `kind` and `createdAt` never change after creation.
- `expr` is used only when `kind = "dynamic"`; `members` only when `kind = "static"`.
- `members` keeps removed entries (`in.v = false`) as tombstones.
- `pos` is a fractional-index key (SEMANTICS.md §5).
- A playlist contains a song at most once; it is a set.

### 4.1 Expression (`Expr`)

```json
{"ref": "<playlistId>" | "all"}
{"op": "union" | "intersection" | "difference" | "symmetric_difference",
 "args": [<Expr>, <Expr>, ...]}
```

- Every operator takes at least 2 `args`.
- `difference` means `args[0] − args[1] − args[2] …`.
- `symmetric_difference` is a left fold over `args`.

Example: "All songs except Sad and Workout":

```json
{"op": "difference", "args": [{"ref": "all"}, {"ref": "01hz…sad"}, {"ref": "01hz…wrk"}]}
```

## 5. Google Drive layout

All files live under one folder in the user's My Drive. They are created by
the app, which is required by the `drive.file` permission scope.

```
SetMusicPlayer/
  format.json                      {"format": 1}
  devices/<deviceId>.json          {"format":1, "name":"Phone", "platform":"android", "lastSync":"<hlc>"}
  ops/<deviceId>-<seq>.json        one batch of operations (§5.2), immutable
  snapshots/<deviceId>.json        that device's full state (§5.3), overwritten by its owner only
  songs/<songId>.<ext>             audio of marked songs, immutable
  plays/<deviceId>.json            that device's listen counts (§5.4), overwritten by its owner only
```

**Ownership rule:** a device creates or overwrites only files with its own
`deviceId` in the name. `songs/` and `format.json` are the exceptions:
`songs/` files are immutable and named by content, so concurrent creation is
harmless, and duplicates are cleaned up (SYNC.md §4). Because of this rule, two
devices can never overwrite each other's work.

Each `songs/` file also carries Drive `appProperties`: `{"songId": "<songId>"}`.

### 5.1 Sequence numbers
`seq` is a per-device counter starting at 1, written as 8 digits
(`k3p9x0a2mz-00000042.json`). A file with a given name is written once and never
modified.

### 5.2 Operation batch file

```json
{
  "format": 1,
  "device": "k3p9x0a2mz",
  "seq": 42,
  "ops": [ <Op>, ... ]
}
```

### 5.3 Snapshot file
The library state (§4) plus:

```json
{
  "format": 1,
  "device": "k3p9x0a2mz",
  "covers": {"k3p9x0a2mz": 42, "pc0000abcd": 17},
  "songs": {…},
  "playlists": {…}
}
```

`covers[d] = n` means the snapshot already includes every operation in
`ops/d-00000001 … ops/d-n`.

### 5.4 Play counts file

Not part of the library: no op, snapshot or state field refers to it, and a
device that doesn't know it ignores the folder. Rules in SEMANTICS §15.

```json
{"format": 1, "device": "k3p9x0a2mz",
 "songs": {"<songId>": {"n": 12, "s": 3482113, "at": 1767900000000}}}
```

- `n`: listens on that device (≥ 1); `s`: decayed score in millionths
  (integer ≥ 0); `at`: last listen, Unix ms.
- `songs` is written with keys in code-point order. A reader skips an entry
  with a missing field or `n` ≤ 0, and rejects the file if `format` is
  missing or newer than it knows (it keeps that device's previous counts).
- The `plays/` folder is created by the first device that needs it.

## 6. Operations

Every change to the library is an operation. Operations are the only way
state changes, on every device. Every op has `t` (type) and `c` (HLC).

| `t` | Fields | Effect (details in SEMANTICS.md §3) |
|---|---|---|
| `song.mark` | `song`, `meta` | marked := true; meta := meta |
| `song.unmark` | `song` | marked := false; unmarkedAt := max(unmarkedAt, c) |
| `song.rename` | `song`, `title` | title := title (a register that overrides `meta.title`; SEMANTICS §12) |
| `playlist.create` | `pl`, `kind`, `name`, `expr?` | creates the playlist |
| `playlist.rename` | `pl`, `name` | name := name |
| `playlist.delete` | `pl` | deleted := true |
| `playlist.setExpression` | `pl`, `expr` | expr := expr (dynamic only) |
| `playlist.addSong` | `pl`, `song`, `pos` | member.in := true; member.pos := pos |
| `playlist.removeSong` | `pl`, `song` | member.in := false |
| `playlist.moveSong` | `pl`, `song`, `pos` | member.pos := pos |

Example:

```json
{"t": "playlist.addSong", "c": "1765400000000-0000-k3p9x0a2mz",
 "pl": "01hz3k5m7q9s1t3v5w7x9y0a2b", "song": "9f2c…e1", "pos": "a0V"}
```

Adding a candidate to a playlist emits two ops, `song.mark` then
`playlist.addSong`, each with its own clock (increasing).

## 7. Device-local files

These files are never synced. They live in the app's private storage: Android
`filesDir/`, PC `%APPDATA%\SetMusicPlayer\`. They are always written
atomically (write `*.tmp`, fsync, rename), except the outbox, which is
append-only.

```
device.json            {"format":1, "deviceId":"…", "name":"Phone", "lastHlc":"<hlc>"}
library/state.json     cached library state (§4) — fast startup, rebuilt if lost
library/outbox.jsonl   one Op per line, applied locally but not yet uploaded
sync/sync.json         see §7.1
files/index.json       see §7.2
settings.json          {"format":1, "playMode":"in_order", "lastTimerMinutes":30,
                        "syncEnabled":false, "lastSyncAt":0, "appVolume":100,
                        "volumeBoost":false, "volumeSlider":false,
                        "normalization":"off", "playlistSizeRoot":2, "lastPlayed":{…}}
levels.json            {"format":1, "songs":{"<songId>":{"peak":0.98, "loudness":-9.3}}}
plays.json             {"format":1, "version":7, "uploaded":6, "mine":{…}, "others":[…]}
```

PC only:

```
config.json            {"format":1, "port":8765, "musicFolder":"C:\\Users\\…\\Music\\SetMusicPlayer"}
token.json             Google OAuth refresh token (never put inside a synced folder)
client_secret.json     the Desktop OAuth client downloaded from Google Cloud (docs/SETUP.md)
logs/app.log           rotating log (no console under pythonw)
```

PC: audio lives only in the **music folder** (`musicFolder`, configurable;
default `Music\SetMusicPlayer` in the user's folder). Only audio in it, subfolders
included, counts: unmarked files are candidates, marked ones are played from there.
Files dropped on the page and songs downloaded from Drive are written into it
(`owner: "app"`) as `<artist> - <title>.<ext>`, or the dropped file's own name.

- `settings.json`: `syncEnabled` is the Settings switch (Drive sync is off until
  the user turns it on); `lastSyncAt` is the time of the last successful sync
  (Unix ms, `0` = never). `appVolume` is the app volume slider in percent
  (SEMANTICS §13; default 100) and `volumeBoost` the *Volume up to 200%* switch
  (default off; while off, `appVolume` is at most 100). `volumeSlider` is the
  *Volume slider* switch (default off: the slider is hidden and counts as 100 %).
  `normalization` is `off`, `loudness` or `peak` (SEMANTICS §14).
  `playlistSizeRoot` is the playlist order's $k$ (SEMANTICS §15): a number
  from 1 to 5 in steps of 0.5, default 2. A reader rounds any other number to
  the nearest half (halves up: $\lfloor 2x + \tfrac12 \rfloor / 2$) and
  then into 1–5 (an older 6–10 becomes 5); a value that isn't a number is 2.
- `levels.json`: each measured song's sample peak (full scale = 1) and integrated
  loudness in LUFS (SEMANTICS §14; `loudness` left out for silence). A cache:
  losing it only means songs are measured again.
- `plays.json`: this device's listen counts (`mine`, the `songs` object of
  §5.4) and the last copy read of every other device's `plays/` file
  (`others`, whole §5.4 files). `version` goes up with each listen; `uploaded`
  is the version last written to Drive, so `version > uploaded` means an upload
  is due. Turning sync off clears `others` and sets `uploaded` to 0. Losing it
  loses this device's counts not yet uploaded.
- `settings.json` (Android only): `lastPlayed` is the song playing or played
  last, for the home-screen widget (UI.md §5): `{"songId", "title", "artist",
  "list" | "expr", "positionMs"}`. `list` is the playlist id (or `all` / `new`)
  it was played from; `expr` instead holds an unsaved combination as FORMAT
  §4.1 JSON text. Absent until something has played.
- `device.json`: older Android builds also wrote `nextSeq`; it is ignored
  (`sync.json`'s `lastSeq` replaced it).

Android: app-owned audio (downloaded from Drive) is stored through MediaStore in
`Music/SetMusicPlayer/<artist> - <title>.<ext>` (just the title if there is no
artist; MediaStore picks a free name on a clash). Android's Google sign-in
manages the Drive authorization itself, so there is no token file.

### 7.1 `sync/sync.json`

```json
{
  "format": 1,
  "driveFolders": {"root": "<fileId>", "ops": "<fileId>", "snapshots": "<fileId>",
                   "songs": "<fileId>", "devices": "<fileId>", "plays": "<fileId>"},
  "changesPageToken": "…",
  "applied": {"k3p9x0a2mz": 42, "pc0000abcd": 17},
  "ownSnapshotSeq": 40,
  "lastSeq": 43,
  "driveSongs": {"<songId>": "<fileId>"},
  "deviceWrittenAt": 1765400000000,
  "playsListed": true
}
```

- `lastSeq` is the last batch seq this device reserved (FORMAT §5.1). It is
  saved **before** the batch is uploaded, so a seq is never reused.

- `applied[d]` is the highest seq of device `d` whose ops are merged locally.
- `driveSongs` caches which songs already have audio on Drive.
- `driveFolders.plays` is added the first time play counts are synced
  (SYNC §3 step 3). `playsListed` (default false) becomes true once every
  file in `plays/` has been read; after that the changes feed brings updates.
- `deviceWrittenAt` is when `devices/<deviceId>.json` was last written (Unix ms);
  it is rewritten at most once an hour.

### 7.2 `files/index.json`
Links local files to fingerprints. It is also the fingerprint cache.

```json
{
  "format": 1,
  "files": {
    "<local key>": {
      "size": 5321456, "mtime": 1765400000, "songId": "9f2c…e1",
      "title": "…", "artist": "…", "durationMs": 215000,
      "addedAt": 1765400000, "owner": "user" | "app"
    }
  }
}
```

- The local key is the MediaStore content URI on Android and the absolute path on PC.
- If `size` or `mtime` changed, the file is fingerprinted again.
- `owner: "app"` marks copies the app downloaded or received by drop. Only those
  may be deleted by the app (SYNC.md §4).
- Candidates are the entries whose `songId` is not currently marked.
