# Notes for the Android app (from the PC work)

Where the Android code and `spec/` disagree, the PC does what the Android code
does; open items go here until they are settled.

Open: §6 below. Settled:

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

## 6. Playlist order setting: the k-th root instead of the square root (asked by the owner)

SEMANTICS §15 changed again: a playlist's total is divided by $|p|^{1/k}$,
where $k$ is a new **setting**, `playlistSizeRoot` in `settings.json`
(FORMAT §7): a whole number from 1 to 10, default 2, so nothing changes until
someone moves it. The PC has it (`core/plays.py`: `size_divisor`,
`playlist_weight(..., root)`, `rank(..., root)`; Settings page: *Playlist
order* slider under the volume settings).

- `core/Plays.kt`: `rank` and the playlist weight take `root`; the divisor is
  `n.toDouble()` for 1, `Math.sqrt(n.toDouble())` for 2 (as now), otherwise
  `Math.pow(n.toDouble(), 1.0 / root)`.
- `SettingsFile`: read `playlistSizeRoot` (not an int → 2; clamp to 1–10) and
  write it; `Catalog` ranks with it and is rebuilt when it changes.
- Settings screen (UI.md §3): **Playlist order** slider, 1–10, steps of 1,
  under *Volume normalization*. Value line in the accent color: *Divide by the
  number of songs (average per song)* / *Divide by the square root of the
  number of songs* / *Divide by the kth root of the number of songs*; detail
  line: *Playlists are sorted by their songs' listens. Their total is divided
  by this root of the playlist's number of songs: 1 favors small playlists, 10
  is almost the plain total, so big playlists come first.*
- `SpecTest.kt`: `rank` cases may carry `root` (2 if missing); two new cases
  (`root` 1 and 10).
- The setting is per device (not synced), like the volume settings.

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
