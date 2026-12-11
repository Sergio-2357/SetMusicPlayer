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

If `counter` would exceed `ffff`, then `millis + 1` and `counter = 0` are used instead.

**Observe a remote clock `r`** (on every merged op, and on every clock in a
merged snapshot: each register's `c`, `unmarkedAt` and `createdAt`):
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
  registers with equal clocks come from the same op and are identical. If they
  are not (corrupt data), keep the one whose value has the greater canonical
  JSON (sorted keys, no whitespace), compared by code point, so the result stays
  deterministic.
- **`kind`/`createdAt` merge:** they never change. If two records disagree, keep
  the pair with the smaller `createdAt` (then the smaller `kind`).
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

Required test property (in `spec/testcases/merge.json`): for every listed op set,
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
| missing, deleted, or cyclic | empty list, **broken** |

Operators, where `A = args[0]` and so on:

| Operator | Result | Order |
|---|---|---|
| `union` | songs in any arg | A's order, then songs of each next arg not yet included |
| `intersection` | songs in every arg | A's order |
| `difference` | songs of A in no other arg | A's order |
| `symmetric_difference` | songs in exactly one of A, B; folded left for more args | A-only in A's order, then B-only in B's order |

- **Broken propagates:** a playlist is broken if any reference in its
  expression is broken, including through nested dynamic playlists. Its other
  operands are still evaluated normally. The UI shows a warning on broken playlists.
- **Cycles** can only appear through concurrent edits, because the editor rejects
  them. Every dynamic playlist that can reach itself is empty and broken,
  whichever playlist evaluation starts from (deterministic). Playlists that
  merely refer to one get an empty operand and are broken.
- **Unknown operators** (from a newer app version) and operators with no
  arguments evaluate to empty and broken.
- **Playing a combination without saving it:** the same evaluation applies to an
  expression that belongs to no playlist (`evaluateExpression`). It only builds a
  play queue (§7) and creates no ops; nothing is stored or synced.
- The view (§3 and this section) is computed **eagerly** from one state
  version and is immutable afterwards.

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
wins. Key generation has its own test vectors (`spec/testcases/positions.json`).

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
| `materializePlaylist(pl)` | dynamic; **no visible dynamic playlist refers to it** (`in_use`, as for delete) | `playlist.create` (static, same name, new id), then `playlist.addSong` for each song of `eval(pl)` in that order, then `playlist.delete(pl)` |
| `addSongs(pl, songs)` | static; songs already in it are skipped | `song.mark` for unmarked candidates, then `playlist.addSong` |
| `removeSong(pl, song)` | counted member | `playlist.removeSong` |
| `moveSong(pl, song, after?, before?)` | counted member | `playlist.moveSong` |

**Errors** are `{"error": code, "detail": {...}}`:

| `error` | `detail` |
|---|---|
| `already_marked`, `not_marked`, `unknown_song` | `song` |
| `blank_name` | none |
| `not_found`, `not_static`, `not_dynamic` | `playlist` |
| `not_member` | `playlist`, `song` |
| `in_use` | `playlists`: referring playlists, in playlist-list order |
| `invalid_expression` | `reason` (`unknown_operator`, `too_few_args` + `op`; `self_ref`, `unknown_ref`, `cycle` + `ref`) |

**Details:**
- Names are trimmed.
- `addSongs` marks a never-marked song with the given `meta`. A previously
  unmarked song reuses its stored `meta` if none is given; otherwise the error
  is `unknown_song`. Each op gets its own clock, so the order is
  mark₁, add₁, mark₂, add₂, …
- `materializePlaylist` turns a dynamic playlist into a normal one holding the
  songs it has right now; later changes to its operands no longer affect it. A
  broken playlist keeps the songs it shows. Each op gets its own clock.
- `moveSong(toIndex)`: `toIndex` is the position among the *other* members,
  clamped to range. Same position → no ops.
- New playlist ids come from the injected random source (§11).
- The JSON form of commands (`{"type": "addSongs", ...}`) is defined by
  `spec/testcases/commands.json`. It is also the PC HTTP API's command format.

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
- **`shuffle`:** a Fisher–Yates permutation of indices (for `i` from `n−1` down
  to 1, swap `a[i]` with `a[nextInt(i+1)]`). If `startSong` is given, it is
  swapped to the front; otherwise the first song of the permutation plays first.
  When the permutation is used up, a new one is drawn. If its first song is the one
  just played, it is swapped with the last element. Every song plays once per cycle.
  `previous` steps back within the current permutation (wrapping).
- **`repeat_one`:** `startSong` (or the first song) forever.
- **Changing mode while playing** keeps the current song:
  - → `shuffle`: the rest is reshuffled.
  - → `in_order`: continues after the current song's list position.
  - → `repeat_one`: the current song repeats.
- **Next/previous** follow the queue. In `repeat_one`, next/previous move in list
  order and the new song then repeats.
- **`upcoming`** tells, without changing anything (no random draw), which song
  plays when the current one ends on its own: the next in list order, the
  current one in `repeat_one`, the next of the permutation in `shuffle`, or
  none when the permutation is used up (the next one is not drawn yet). Used to
  prepare the next song ahead (§14).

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
| `paused` (while `Fading`) | → `Idle` (restore volume: the user paused during the fade) |
| `set` (while `Fading`) | restore volume, then as above |
| countdown reaches 0 (checked on `tick`) | `Running` → `Fading`, starting at the tick time (a late tick still fades fully) |
| fade ends (2500 ms) | volume decreases linearly to 0 over the fade, then pause, restore volume, → `Idle` |

## 9. Search

- `normalize(s)`: Unicode NFKD → remove non-spacing marks (category `Mn`) →
  locale-independent lowercase (not full case folding) → collapse runs of
  whitespace (Python `str.isspace` set) to one space → trim.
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

**PC** (the music folder, FORMAT §7, recursive): extensions `mp3 m4a aac ogg oga opus flac wav`.

Both: candidates are sorted by `addedAt` descending (newest first).

## 11. Randomness

Random choices (playlist ids, device ids, shuffle) go through a `RandomSource`
with two operations:
- `nextU64()`;
- `nextInt(bound) = ((nextU64() >>> 32) × bound) >>> 32`.

Production uses a secure generator. Tests use **SplitMix64**:

```
state += 0x9E3779B97F4A7C15
z = state
z = (z ^ (z >>> 30)) × 0xBF58476D1CE4E5B9
z = (z ^ (z >>> 27)) × 0x94D049BB133111EB
return z ^ (z >>> 31)          (all arithmetic mod 2^64)
```

- **Playlist id:** `(nextU64() << 64) | nextU64()`, written as 26 Crockford
  base32 digits, most significant first.
- **Device id:** 10 × `"abcdefghijklmnopqrstuvwxyz0123456789"[nextInt(36)]`.

## 12. Name clashes between devices

After merging another device's changes (SYNC.md §3, step 2), a device looks
for clashes **between devices** and numbers them. Nothing is deleted or merged.

- **Playlists:** visible playlists whose names are equal after trimming and
  lower-casing, created (`createdAt`) on at least two different devices.
- **Songs:** marked songs (different `songId`, so different audio) whose title
  *and* artist are equal after trimming and lower-casing, marked (`marked.c`)
  on at least two different devices. Songs with the same audio already share
  one `songId` and never clash.
- Clashes made on a single device (two "Gym" playlists on the phone) are left
  alone: the user made them on purpose.

Each member of a clashing group gets " N" appended, in order of creation /
marking clock, then id, with N counting up from 1 and skipping names already
in use: "Gym" + "Gym" → "Gym 1", "Gym 2". Playlists are renamed with
`playlist.rename`, songs with `song.rename`. Groups are processed in sorted
order of their key. The renames depend only on the merged library, so every
device that sees the clash proposes the same names, and the registers converge.

## 13. App volume

A volume slider in the app, **0–100 %** (or **0–200 %** with the *Volume up to
200%* setting on). It is shown only with the *Volume slider* setting on (off by
default); while that is off the app volume counts as 100 % ($g = 1$), and the
saved value comes back when it is turned on again. It multiplies the device's own volume, for fine control at
low volumes where each device step is a big jump. It is local to each device
(`settings.json`, FORMAT §7) and never synced.

Slider percent $s$ (an integer) gives the gain $g$:

$$
g(s) = \begin{cases} \left(\dfrac{s}{100}\right)^2 & 0 \le s \le 100 \\[4pt] \dfrac{s}{100} & 100 < s \le 200 \end{cases}
$$

The square makes the lower half of the slider fine-grained (50 % is a quarter
of the loudness); above 100 % the boost is linear, so 200 % doubles the
amplitude (about +6 dB, $2000\log_{10} g$ millibels on Android).

- **Output volume** $= n \times g \times f$, where $n$ is the song's
  normalization gain (§14, 1 when off) and $f$ is the sleep timer's fade factor
  (§8: linear from 1 to 0 while `Fading`, otherwise 1). The fade multiplies the
  app volume; it never replaces it, and restoring the volume restores $g$.
- While the slider is dragged the volume changes live; it is saved when the
  finger lifts.
- Turning the setting off clamps a saved value above 100 down to 100.

## 14. Volume normalization

A setting with three values: **off** (default), **same loudness** and **same
peak**. It plays every song at the same volume. Per device, never synced.

**Measuring.** A song's audio is decoded once and measured; the result is kept
per `songId` (`levels.json`, FORMAT §7), so the same audio is never read twice.

- **Peak** $p$: the largest sample magnitude, with full scale = 1.
- **Loudness** $L$ (LUFS): integrated loudness as in ITU-R BS.1770 / EBU R128.
  Each channel is K-weighted (a high-shelf biquad, then a high-pass biquad,
  with libebur128's coefficients for the song's sample rate). Mean squares are
  taken over 100 ms steps; a block is 4 consecutive steps (400 ms, 75 %
  overlap), its loudness $-0.691 + 10\log_{10} z$ with $z$ the block's mean
  square summed over channels (every channel weighs 1). Blocks at or below
  −70 LUFS are dropped (absolute gate); of the rest, those at or below their
  mean's loudness minus 10 LU are dropped (relative gate); $L$ is the loudness
  of the mean $z$ of what is left. A song with no block left (silence) has no
  $L$. Check: a 997 Hz sine at −23 dBFS on both channels measures −23 LUFS.

**Gain** $n$, with target $T = -14$ LUFS and a +12 dB ceiling:

$$
n_{\text{loudness}} = \min\!\left(10^{(T - L)/20},\ \frac{1}{p},\ 10^{12/20}\right)
\qquad
n_{\text{peak}} = \min\!\left(\frac{1}{p},\ 10^{12/20}\right)
$$

$n = 1$ when off, when $p = 0$, or (same loudness) when the song has no $L$.
The $1/p$ term means a quiet song is raised only as far as its peak allows, so
nothing clips. "Same peak" makes each song's loudest sample full scale; most
songs are mastered to peak near full scale already, so it changes them little.

**When.** With normalization on, a song that has not been measured is loaded
paused, measured, then started at its gain. Playback waits at most **3 s**; a
song that takes longer (or can't be read) plays at $n = 1$ this time, and its
result is kept for next time. Meanwhile the song that will play next (§7
`upcoming`) is measured ahead, so a song usually starts without waiting.
Changing the setting applies to the current song at once if it is measured,
otherwise from the next song.


## 15. Listens and playlist order

The Playlists tab lists playlists by how much their songs were listened to,
recent listens weighing more. Each device keeps, per song, only a counter and
a decayed score (never a history), and shares them in its own Drive file
(`plays/<deviceId>.json`, FORMAT §5.4). The library format is unchanged.

**A listen.** A song counts once it has played for $\min(d/2,\ 4\ \text{min})$
in total, $d$ being its length (4 min if the length is unknown). Only time
actually playing counts (pauses don't; seeking doesn't add time). It counts at
most once per pass: a pass ends when another song loads, when *Previous*
restarts the song, when repeat-one starts it again, or when playback stops.
The check runs when playback pauses or the pass ends; the listen is stamped
with the wall clock (Unix ms) at that moment.

**Update.** A song's stat is $(n, s, t)$: listens, score in millionths, time
of the last listen. With half-life $H = 30$ days $= 2\,592\,000\,000$ ms, a
listen at time $a$ gives:

- first listen: $(1,\ 10^6,\ a)$;
- otherwise, with $\Delta = \max(0,\ a - t)$:
  $\left(n + 1,\ \left\lfloor s \cdot 2^{-\Delta/H} + \tfrac12 \right\rfloor + 10^6,\ \max(a, t)\right)$.

So $s/10^6$ is the sum of $2^{-(t - a_i)/H}$ over every listen $a_i$: each
listen is worth 1 when it happens and half as much 30 days later.
(`spec/testcases/plays.json` → `record`.)

**Weight.** To compare songs without depending on "now" (devices' clocks
differ, and the order must not drift while nothing is played), a stat is
measured against the fixed epoch $E = 1\,767\,225\,600\,000$ (2026-01-01 UTC):

$$
w(n, s, t) = \frac{s}{10^6} \cdot 2^{(t - E)/H}
$$

Comparing $w$ is the same as comparing the decayed scores at any common
instant, since every score decays by the same factor. A song's weight is the
sum of $w$ over all devices' stats for it (in device-id order, so every
device adds the same floating-point numbers in the same order). `counts` is
the sum of $n$ (shown nowhere yet; kept for later use).

**Playlist order.** A playlist's weight is the sum of its songs' weights,
over the distinct songs of its evaluation (§4; a broken playlist has none),
added in `songId` order, divided by the $k$-th root of how many songs that
is, so a big playlist doesn't win only by being big:

$$
W(p) = \frac{\sum_{s \in p} w(s)}{|p|^{1/k}}, \qquad W(p) = 0 \text{ if } p \text{ has no songs}
$$

Every song of the playlist counts in $|p|$, played or not. $k$ is a setting
of each device (`playlistSizeRoot`, FORMAT §7): from 1 to 5 in steps of 0.5,
default 2 (the square root). $k = 1$ ranks by the average per song; the larger
$k$, the closer to the plain total, where big playlists come first.
The list starts in name order (`playlistOrder`)
and is then stably sorted by weight, highest first: playlists with equal
weight (for example never played) stay in name order.
(`plays.json` → `weights`, `rank`; a `rank` case may also give
`playlistWeights`, each playlist's exact $W$, and `root`, its $k$ (2 if
missing).)

All devices with the same files and the same $k$ compute the same order.
Doubles are IEEE 754; $2^x$ is `Math.pow(2.0, x)` / `math.pow(2.0, x)`. The
divisor $|p|^{1/k}$ is $|p|$ itself for $k = 1$, `Math.sqrt(n.toDouble())` /
`math.sqrt(n)` for $k = 2$ (correctly rounded), and `Math.pow(n.toDouble(),
1.0 / k)` / `math.pow(n, 1.0 / k)` otherwise. A rounding
difference in the last bit could only swap two playlists of practically
equal weight.
