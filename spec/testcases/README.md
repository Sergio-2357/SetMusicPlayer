# Shared test cases

Both implementations (Kotlin `android/core`, Python `desktop/setmusicplayer/core`)
run every file in this folder. A change to `/spec` always comes with test cases here.

- Expected values are derived by hand from the spec, **except** values marked
  `"reference": true` (song ids, SplitMix64 outputs, generated playlist ids,
  shuffle orders): those were produced by the Python reference implementation
  and pin down that both languages agree bit for bit.
- Ids in test files are short (`s1`, `pA`) for readability; the codec does not
  validate id formats. Clocks are full HLC strings.
- Each file has a `cases` array; every case has a `name`.

| File | Spec | What the runner does |
|---|---|---|
| `random.json` | SEMANTICS §11 | SplitMix64 outputs, `nextInt`, generated playlist/device ids |
| `fingerprint.json` | FORMAT §1.1 | builds bytes from `segments`, checks payload range and songId |
| `clock.json` | SEMANTICS §1 | runs `now`/`observe` steps |
| `codec.json` | FORMAT §4–6 | decode → encode round trips, rejected inputs |
| `merge.json` | SEMANTICS §2 | applies ops; also every permutation, split-and-merge, and repetition must give `expected` |
| `view.json` | SEMANTICS §3–4 | All songs order, visible playlists order, counted members |
| `expr.json` | SEMANTICS §4 | evaluation results and broken flags |
| `positions.json` | SEMANTICS §5 | `keyBetween` results and errors |
| `commands.json` | SEMANTICS §6 | ops produced (or error) from a state + command |
| `queue.json` | SEMANTICS §7 | current song after each step |
| `timer.json` | SEMANTICS §8 | state, remaining time, volume and effects after each event |
| `search.json` | SEMANTICS §9 | normalization and matching |
| `plays.json` | SEMANTICS §15 | sections instead of `cases`: `record` steps, `weights` (and `counts`) of device stats, `rank` of playlists, `file` decode → encode |

## Byte segments (`fingerprint.json`)

A file is the concatenation of its segments:

- `{"ascii": "ID3"}` — ASCII bytes
- `{"hex": "0400"}` — bytes from hex
- `{"fill": 0, "count": 20}` — `count` copies of one byte
- `{"pattern": 1000, "start": 0}` — `count = pattern` bytes, byte `i` = `((start + i) * 31 + 7) mod 256`
