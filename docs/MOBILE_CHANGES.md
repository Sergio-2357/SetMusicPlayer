# Notes for the Android app (from the PC work)

The PC's sync is a line-by-line port of the Android code
(`android/app/src/main/kotlin/app/setmusicplayer/sync/`), so the two stay
compatible. Where the Android code and `spec/` disagree, **the PC does what the
Android code does**. Those spots are listed here. Each needs a decision: change
the spec text, or change both apps. Nothing here breaks sync today.

Status: open items only. Remove an entry once it is settled.

## 1. Downloaded file names (doc only)

- **Spec** (FORMAT §7): Android stores downloads as
  `Music/SetMusicPlayer/<title> - <songId[0:8]>.<ext>`.
- **Code** (`AudioSync.fileName`): `<artist> - <title>.<ext>`, with
  MediaStore picking a free name on a clash.
- **PC:** same as the code (`<artist> - <title>.<ext>`, ` (1)` on a clash).
- **Suggested:** fix the FORMAT §7 sentence. Android needs no change.

## 2. Merging a snapshot doesn't advance the clock

- **Spec** (SEMANTICS §1): "Observe a remote clock … on every merged op or
  snapshot."
- **Code** (`LibraryStore.mergeSnapshot`): merges the state but calls no
  `clock.observe`.
- **PC:** the same (no observe), so both behave alike.
- **Effect:** once old op files are compacted away, a device that catches up
  only through a snapshot can create edits stamped *earlier* than edits it has
  already seen, if its wall clock is behind. Those edits then lose to older
  ones. This is rare: it needs a clock behind by more than the gap between the
  edits.
- **Suggested:** in `mergeSnapshot`, observe the greatest clock in the merged
  snapshot. This is local only (no format change). Do it on both apps
  together.

## 3. No Drive check before an audio upload

- **Spec** (SYNC §4): "Before uploading, the device checks Drive for an existing
  file with that `songId`."
- **Code** (`AudioSync.run`): relies only on the `driveSongs` cache, which the
  change feed keeps current. A race (two devices uploading the same song at once)
  is cleaned up afterwards: the newer copy is deleted when it shows up in the
  feed.
- **PC:** the same.
- **Effect:** at worst one extra upload of a song, deleted again on the next sync.
- **Suggested:** drop that sentence from SYNC §4, or add the check on both
  apps. One `files.list` with `appProperties has { key='songId' and value='…' }`
  per upload.

## 4. Local file fields missing from FORMAT §7 (doc only)

Both apps write these fields, but the spec doesn't list them:

- `settings.json`: `syncEnabled`, `lastSyncAt`.
- `sync/sync.json`: `lastSeq` (the last reserved batch seq) and `deviceWrittenAt`.
- `device.json`: `nextSeq` is written but no longer used; `sync.json`'s `lastSeq`
  replaced it.

**Suggested:** add them to FORMAT §7 / §7.1. No code change.

## PC-only differences (by design, nothing for Android to do)

- The PC's audio lives in one **music folder** (FORMAT §7). Dropped files are
  copied into it with `owner: "app"`, like downloads.
- `devices/<id>.json` on the PC has `"platform": "pc"` and the computer's name.
