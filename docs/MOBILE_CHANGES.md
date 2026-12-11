# Notes for the Android app (from the PC work)

Where the Android code and `spec/` disagree, the PC does what the Android code
does; open items go here until they are settled.

Open: none. Settled:

1. Downloaded file names: FORMAT §7 now describes the code
   (`<artist> - <title>.<ext>`). No code change.
2. Merging a snapshot now observes every clock in it (SEMANTICS §1), on Android
   and on the PC.
3. No Drive check before an audio upload: SYNC §4 now describes the code (the
   `driveSongs` cache plus the duplicate cleanup). No code change.
4. Local file fields: FORMAT §7 / §7.1 now list `syncEnabled`, `lastSyncAt`,
   `lastSeq` and `deviceWrittenAt`. Android no longer writes `device.json`'s
   `nextSeq`.
5. A playlist's listen weight is divided by √(number of songs) (SEMANTICS §15):
   done on Android in 0.12.1 (`core/Plays.kt`, `SpecTest` checks
   `playlistWeights`).
6. The *Playlist order* setting, $k$ from 1 to 10 (`playlistSizeRoot`,
   SEMANTICS §15): done on Android in 0.12.2 (`Plays.sizeDivisor`, `rank(..., root)`,
   `SettingsFile`, a slider under *Volume normalization*; `SpecTest` reads `root`).
7. $k$ from 1 to 5 in steps of 0.5: done on Android in 0.12.3 (`Plays.clampSizeRoot`,
   `root` a `Double`, the slider's `stepSize` 0.5; `SettingsTest` checks the rounding).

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
