# Sync protocol

How devices exchange the data in [`FORMAT.md`](FORMAT.md) through Google
Drive. The same algorithm runs on Android and PC; only the triggers differ (§6).

Design goals:
- **Never lose an edit.** Edits are written locally first and merged without
  conflicts (SEMANTICS.md §2).
- **Never overwrite another device's file** (FORMAT.md §5, ownership rule).
- **Cheap when nothing changed:** one request to Drive's change feed.

---

## 1. Local write path (every user action)

1. The command creates its ops (SEMANTICS.md §6).
2. The ops are appended to `library/outbox.jsonl` and fsynced. **This is the
   point of durability.**
3. The ops are applied to the in-memory state, and the UI updates.
4. `library/state.json` is rewritten, debounced: about 2 s after the last
   change, and when the app goes to the background or closes.
5. A sync push is scheduled (§6).

**On startup:** load `state.json`, then re-apply every op in the outbox.
Applying an op twice is harmless.

## 2. Bootstrap (first sign-in on a device)

1. Find or create `SetMusicPlayer/` and its subfolders, plus `format.json`.
   Record the folder ids in `sync.json`.
2. Check `format.json` (§7).
3. Write `devices/<deviceId>.json`.
4. Download every file in `snapshots/` and merge each one. Set
   `applied[d] = max(covers[d])` over all snapshots.
5. List `ops/`; download and merge every batch with `seq > applied[device]`.
6. Store a fresh `changesPageToken`.
7. Continue with a normal sync (§3). Songs that were marked on this device
   before sign-in are pushed like any other local change.

## 3. Normal sync

A sync runs these steps in order. Only one sync runs at a time; a request
that arrives during a sync marks it "run again".

1. **Push ops.** If the outbox is not empty:
   1. take all outbox ops;
   2. upload them as `ops/<me>-<nextSeq>.json`;
   3. on success, increment `nextSeq`, set `applied[me]`, and remove exactly
      those ops from the outbox.

   If the upload fails, nothing changes and the next sync retries. If the
   upload succeeded but the response was lost, a retry may upload the same ops
   again under a new seq, which is harmless (idempotent).
2. **Pull.** Call `changes.list(changesPageToken)`.
   1. For new or changed files in `ops/` with `seq > applied[device]`,
      download and merge them in seq order per device. A missing seq (a gap)
      triggers a listing of `ops/` for that device.
   2. For changed `snapshots/` of other devices, merge them. This is how a device
      catches up after old op files were deleted.
   3. Update `driveSongs` from changes in `songs/`.
   4. For changed `plays/` files of other devices, read them and replace that
      device's counts (FORMAT §5.4).
   5. Save the new page token.
3. **Play counts** (SEMANTICS §15). Find or create `plays/` (saved as
   `driveFolders.plays`). If `playsListed` is false, read every other
   device's file in it, then set it. If a listen happened since the last
   upload, write `plays/<me>.json` (create or overwrite) and record the
   uploaded version.
4. **Audio** (§4).
5. **Compaction** (§5).
6. Update `devices/<me>.json` → `lastSync`, at most once an hour.

## 4. Audio transfer

Run after the state is up to date. Each item is retried on later syncs if it
fails.

**Reuse before download (no duplicates).** A song marked on another device
may already exist on this device as an unmarked file, e.g. a file exported
from an old player that is still on the phone. Because ids are content-based
(FORMAT §1.1), that file has the same `songId`, so it simply becomes the song's
local file and nothing is downloaded. To guarantee this:

1. **Scan barrier:** downloads run only when the local scan is complete:
   every file found by the scanner has been fingerprinted. While fingerprints
   are still pending (e.g. the first scan of a large library), downloads wait
   for the next sync.
2. **Link first:** when a song becomes marked (locally or by a merged op), the
   file index is checked for a file with that `songId`. If one exists, it is the
   song's local file (keeping `owner: "user"`).
3. **Prefer the user's copy:** if a song has both a `user` file and an `app`
   copy (e.g. the old file was found after a download), the `app` copy is deleted.
4. **Drops on the PC:** a dropped file whose `songId` already has a local file
   is marked without copying it again.

| Situation | Action |
|---|---|
| Song marked, not on Drive, local file exists | **upload** `songs/<songId>.<ext>` with `appProperties.songId` |
| Song marked, no local file (after the scan barrier), on Drive | **download**: Android via MediaStore into `Music/SetMusicPlayer/`, PC into the music folder (FORMAT §7); index with `owner: "app"` |
| Song unmarked, on Drive | **delete** the Drive file |
| Song unmarked, local file with `owner: "app"` | **delete** the local copy |
| Song unmarked, local file with `owner: "user"` | keep it; it becomes a candidate again |
| Two Drive files with the same `songId` | keep the one with the oldest `createdTime`, delete the others |

- Transfers run one at a time with streaming I/O (no whole file in RAM), over
  any network.
- Before uploading, the device checks only its `driveSongs` cache (FORMAT §7.1),
  which the change feed keeps current; there is no extra Drive query per upload.
  If two devices upload the same song at the same time, the duplicate is
  removed later by the rule above (at worst one extra upload).

## 5. Compaction

The `ops/` folder would otherwise grow forever. Each device compacts **only
its own files**:

1. When the device has uploaded ≥ 200 op batches since its last snapshot, it
   writes `snapshots/<me>.json` with its full merged state and `covers = applied`.
2. It then deletes its own `ops/<me>-<seq>` files with
   `seq ≤ covers[me]` that are older than 30 days.

**Why this is safe:**
- A device that has been offline for more than 30 days still gets everything:
  it merges the snapshots (§3, step 2.2) and then the remaining ops.
- Its own unsent changes are still in its local outbox.
- Merging is idempotent, so overlaps do no harm.

## 6. Triggers

| | Android | PC |
|---|---|---|
| Push | 3 s after the last local change (WorkManager one-off with network constraint, debounced) | 3 s after the last local change |
| Pull | app start, app back to foreground, after each push, periodic WorkManager job every 6 h with network constraint | every 30 s while the server runs |
| Audio | as part of every sync | as part of every sync |
| Play counts | as part of every sync (a listen doesn't start one) | as part of every sync |

There is no foreground service for sync and no polling while the phone is
idle. When a sync fails, WorkManager's exponential backoff handles retries on
Android; the PC retries on the next 30 s tick.

## 7. Format versioning

- If `format.json` on Drive has `format` > the app's supported version, the app
  stops syncing and shows "Update SetMusicPlayer on this device to keep syncing".
  Local use continues.
- The same rule applies to any op batch or snapshot with a higher `format`:
  the file is skipped and the warning shown.
- A future format change ships with a migration in `core/migrations` and
  bumps `format.json` only once every device has been updated. Each device
  reports its supported version in `devices/<id>.json`.

## 8. Authorization

- **Scope:** `https://www.googleapis.com/auth/drive.file`. Both OAuth clients
  (Android and Desktop) are in the **same** Google Cloud project, so each sees
  the files the other created. This is verified at the start of milestone 5.
  Fallback: `drive` scope.
- **Android:** Google Identity `AuthorizationClient`. The access token is
  requested whenever a sync needs one, and Play services caches it.
- **PC:** installed-app OAuth flow with a loopback redirect, started from
  the web page ("Sign in with Google" opens the browser). The refresh token is
  stored in `token.json`.
- The Cloud project must be set to **In production**, otherwise refresh
  tokens expire after 7 days (see `docs/SETUP.md`).
