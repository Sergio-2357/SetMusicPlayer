# Notes for the Android app (from the PC work)

Where the Android code and `spec/` disagree, the PC does what the Android code
does; open items go here until they are settled.

Open: §5 below. The four items from the first round are settled:

1. Downloaded file names: FORMAT §7 now describes the code
   (`<artist> - <title>.<ext>`). No code change.
2. Merging a snapshot now observes every clock in it (SEMANTICS §1), on Android.
   **The PC still has to do the same:** see `docs/PC_CHANGES.md`.
3. No Drive check before an audio upload: SYNC §4 now describes the code (the
   `driveSongs` cache plus the duplicate cleanup). No code change.
4. Local file fields: FORMAT §7 / §7.1 now list `syncEnabled`, `lastSyncAt`,
   `lastSeq` and `deviceWrittenAt`. Android no longer writes `device.json`'s
   `nextSeq`.

## 5. Playlist weight divided by √(number of songs) (asked by the owner)

SEMANTICS §15 changed: a playlist's weight is now the sum of its songs'
weights (same order as before) **divided by `sqrt(number of distinct songs)`**,
and 0 for an empty playlist. Played or not, every song counts. The PC does it
already (`desktop/setmusicplayer/core/plays.py`, `playlist_weight`).

- `core/Plays.kt`: the same change in the playlist weight used by `rank`
  (`total / Math.sqrt(n.toDouble())`, after adding in songId order; 0 when
  `n == 0`).
- `SpecTest.kt`: `plays.json` has a new `rank` case, and `rank` cases may carry
  `playlistWeights` (playlist → exact weight); check them like `weights`
  (relative 1e-12).
- Until this ships, the phone and the PC can list playlists in a different order.

## PC-only differences (by design, nothing for Android to do)

- The PC's audio lives in one **music folder** (FORMAT §7). Dropped files are
  copied into it with `owner: "app"`, like downloads.
- `devices/<id>.json` on the PC has `"platform": "pc"` and the computer's name.
- Covers: the PC reads them with mutagen and shrinks them with Pillow, with the
  same rules as `Covers.kt` (600 px JPEG, quality 85, empty file = none).
- Normalization: the PC's web page measures the songs (it can decode audio; the
  server can't without extra software). It decodes at the file's own sample
  rate, so it reads the same samples as Android, and uses a port of
  `LevelMeter.kt`.
- Downloading from YouTube (the New tab) is PC only. The file lands in the
  music folder with `owner: "user"` and isn't marked, so for Android it's an
  ordinary unmarked PC file.
- App volume and normalization above 100 % need the page's Web Audio gain, which
  browsers allow only after a click or key press on the page. Until then the PC
  plays at most at 100 %.
