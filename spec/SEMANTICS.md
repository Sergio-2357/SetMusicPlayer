# Semantics

How the data in [`FORMAT.md`](FORMAT.md) is interpreted. This is the logic that
lives in `core` on both platforms. It is pure: no files, no network, no UI.

---

## 1. Clocks

Each device keeps `lastHlc`, persisted in `device.json` so it survives
restarts and a system clock that jumps backwards.

**Generate a clock for a new local op:**
```
m = max(wallClockMillis(), lastHlc.millis)
counter = (m == lastHlc.millis) ? lastHlc.counter + 1 : 0
lastHlc = (m, counter, myDeviceId)
```

**Observe a remote clock `r`** (on every merged op or snapshot):
if `(r.millis, r.counter) > (lastHlc.millis, lastHlc.counter)`, then
`lastHlc = (r.millis, r.counter, myDeviceId)`.
This guarantees that a new local change always sorts after every change this
device has already seen. Without it, a phone with a clock that runs a few minutes
behind could have its edits lose to older edits from the PC.

## 2. Merging

The library state is a **conflict-free replicated data type**: merging gives
the same result whatever the order, however often things are merged, and
whatever is grouped together.

- **Register merge:** keep the register with the greater clock `c`. Two
  registers with equal clocks come from the same op and are identical.
- **`unmarkedAt` merge:** the maximum (`null` < any clock).
- **Map merge** (`songs`, `playlists`, `members`): union of keys, then merge field by field.
- **Applying an op** is the same as merging a tiny state that contains only
  that op's registers (FORMAT.md §6).
- **Merging a snapshot** merges its full state.
- **Lazy creation:** an op may refer to a song or playlist this device has not
  seen created yet, because files from different devices arrive in any order.
  The entity is then created with only the fields that op sets.
  `kind`/`createdAt` are filled when `playlist.create` arrives. An entity is
  only **visible** once it is complete (§3).

Required test property (in `spec/testcases/merge/`): for every listed op set,
every permutation applied to an empty state gives byte-identical canonical JSON.

## 3. Visibility (the effective library)

- A **song is marked** iff `marked.v == true`. *All songs* = the marked songs.
- A **playlist is visible** iff `kind` is known (created) and `deleted.v == false`.
- A **membership counts** iff all of the following hold:
  - the playlist is visible and static,
  - `member.in.v == true`,
  - the song is marked,
  - `unmarkedAt == null` or `member.in.c > unmarkedAt`.

The last rule means unmarking a song removes it from **every** playlist,
including additions made concurrently on another device before the unmark.
Re-marking it later does **not** restore the old memberships.

## 4. Playlist evaluation

`eval(ref)` returns an **ordered list of distinct song ids**:

| Reference | Result |
|---|---|
| `all` | marked songs, sorted by `marked.c` descending (newest first), then `songId` |
| static playlist | counted members, sorted by (`pos.v`, `songId`) ascending |
| dynamic playlist | `eval(expr)` |
| missing, deleted, or cyclic | empty list and a **broken** flag on the referring playlist |

Operators, where `A = args[0]` and so on:

| Operator | Result | Order |
|---|---|---|
| `union` | songs in any arg | A's order, then songs of each next arg not yet included |
| `intersection` | songs in every arg | A's order |
| `difference` | songs of A in no other arg | A's order |
| `symmetric_difference` | songs in exactly one of A, B; folded left for more args | A-only in A's order, then B-only in B's order |

- Results are memoized per playlist and cleared on every state change.
- Cycles can only appear through concurrent edits, because the editor rejects
  them. They are detected by a depth-first search with an "in progress" set.

## 5. Positions (manual order)

Static playlists are ordered by **fractional index keys**: strings over the
base-62 alphabet `0-9A-Za-z`, compared byte by byte. The algorithm is
`keyBetween(a, b)` (with `null` meaning open-ended), as specified and
popularised by the `fractional-indexing` approach (integer-part prefix plus
fraction). The first key is `"a0"`.

| Action | Key |
|---|---|
| Append | `keyBetween(lastKey, null)` |
| Move song between X and Y | `keyBetween(X.pos, Y.pos)`; if X.pos == Y.pos, Y is replaced by the next member with a greater key |
| Add several songs | consecutive keys after the current last |

Concurrent inserts can produce equal keys. Order then falls back to `songId`,
which is deterministic. Concurrent moves of the same song: the later clock
wins. Key generation has its own test vectors (`spec/testcases/positions/`).

## 6. Commands

User actions are **commands**. A command validates against the current
effective library and emits zero or more ops. Only commands create ops.

| Command | Validation | Ops |
|---|---|---|
| `markSong(file)` | not already marked | `song.mark` |
| `unmarkSong(song)` (UI asks for confirmation) | marked | `song.unmark` |
| `createStaticPlaylist(name)` | name not blank | `playlist.create` |
| `createDynamicPlaylist(name, expr)` | name not blank; expression valid (below) | `playlist.create` |
| `setExpression(pl, expr)` | dynamic; expression valid | `playlist.setExpression` |
| `renamePlaylist(pl, name)` | visible; name not blank | `playlist.rename` |
| `deletePlaylist(pl)` | visible; **no visible dynamic playlist refers to it**, otherwise error with their names | `playlist.delete` |
| `addSongs(pl, songs)` | static; songs already in it are skipped | `song.mark` for unmarked candidates, then `playlist.addSong` |
| `removeSong(pl, song)` | counted member | `playlist.removeSong` |
| `moveSong(pl, song, after?, before?)` | counted member | `playlist.moveSong` |

**Expression validity:**
- every operator has ≥ 2 args;
- every ref is `all` or a visible playlist other than itself;
- no cycle would be created.

Names do not have to be unique. The playlist list is sorted by name
(case-insensitive, accent-insensitive), then `playlistId`.

## 7. Playback queue

`buildQueue(list, mode, startSong?, random)` is pure. The random source is
injected so tests are deterministic.

- **Input:** the evaluated list at the moment playback starts. Songs without a
  local audio file yet are skipped. Later playlist edits do not change a
  running queue.
- **`in_order`:** starts at `startSong` (or the first song) and continues in
  list order, looping forever.
- **`shuffle`:** a Fisher–Yates permutation with `startSong` first if given.
  When the permutation is used up, a new one is drawn whose first song is not
  the one just played. Every song plays once per cycle.
- **`repeat_one`:** `startSong` (or the first song) forever.
- **Changing mode while playing** keeps the current song:
  - → `shuffle`: the rest is reshuffled.
  - → `in_order`: continues after the current song's list position.
  - → `repeat_one`: the current song repeats.
- **Next/previous** follow the queue. In `repeat_one`, next/previous move in list
  order and the new song then repeats.

## 8. Sleep timer

A pure state machine with an injected monotonic clock. The same rules apply on
both platforms; the PC's JavaScript implements this section directly.

| State | Meaning |
|---|---|
| `Idle` | no timer set |
| `Running(remainingMs, since)` | counting down while music plays |
| `Frozen(remainingMs)` | timer set, playback paused |
| `Fading(startedAt)` | fading out |

| Event | Transition |
|---|---|
| `set(minutes)` | → `Running` if playing, else `Frozen`; replaces any existing timer |
| `cancel` | → `Idle` (restores volume if fading) |
| `paused` | `Running` → `Frozen` with what's left |
| `playing` | `Frozen` → `Running`; `Fading` → `Idle` (restore volume: the user pressed play during the fade) |
| countdown reaches 0 | `Running` → `Fading` |
| fade ends (2500 ms) | volume decreases linearly to 0 over the fade, then pause, restore volume, → `Idle` |

## 9. Search

- `normalize(s)`: Unicode NFKD → remove combining marks → case-fold → collapse
  whitespace → trim.
- The query is normalized and split on whitespace. An item matches if **every**
  query word is a substring of the item's normalized text:
  - songs and candidates: `title + " " + artist + " " + originalName`;
  - playlists: `name`.
- Results keep the list's own order.
- Normalized texts are computed once per state change, not per keystroke.

## 10. Candidate detection

**Android** (MediaStore `Audio` collection, all volumes). Excluded:
- rows flagged `IS_RINGTONE`, `IS_NOTIFICATION`, `IS_ALARM` or `IS_RECORDING`;
- paths containing (case-insensitive) `/WhatsApp/`, `/com.whatsapp/`,
  `/Telegram/`, `/org.telegram.messenger/`, `/Recordings/`, `/Call/`,
  `/MIUI/sound_recorder/`, `/Notifications/`, `/Ringtones/`, `/Alarms/`.

**PC** (watched folder, recursive): extensions `mp3 m4a aac ogg oga opus flac wav`.

Both: candidates are sorted by `addedAt` descending (newest first).
