# SetMusicPlayer

A playlist-centred music player for Android (main app) and PC (local web app),
synced through Google Drive. Its distinguishing feature is **dynamic
playlists** built with set operations (union, intersection, difference,
symmetric difference).

- Plan: [`docs/PLAN.md`](docs/PLAN.md)
- Starting the PC part in a new chat: [`docs/PC_WARMUP_PROMPT.md`](docs/PC_WARMUP_PROMPT.md)
- Architecture: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- Specs: [`spec/`](spec) (data format, semantics, sync), with shared test cases in `spec/testcases/`

## Install

Both versions are ready to try: see [`docs/INSTALL.md`](docs/INSTALL.md).
Android: the APK in [`dist/`](dist). PC (Windows, Python 3.11+): install the
requirements in `desktop/`, then run `python start_setmusicplayer.pyw --open`.

## Status

- **Milestone 1 (done):** the shared core logic in Kotlin (`android/core`) and Python
  (`desktop/setmusicplayer/core`), both passing the same test cases.
- **Milestone 2 (done):** the Android app finds audio files, lists them under
  *New*, and lets you add them to *All songs* and to playlists; playlists can be
  created, renamed, deleted and reordered; every list has a search bar.
  Screenshots: [`docs/screenshots/android`](docs/screenshots/android).
- **Milestone 3 (done):** playback in the background with notification and
  lock-screen controls; In order / Shuffle / Repeat one; sleep timer with a
  2.5 s fade-out whose countdown waits while music is paused.
- **Milestone 4 (done):** dynamic playlists. Pick an operation (union,
  intersection, difference, symmetric difference) and the playlists to combine,
  *All songs* included; a dynamic playlist can use other dynamic ones. Playlists
  used by a dynamic one can't be deleted, and loops are refused.
- **Milestone 5 (done, not yet tried with a real Drive account):** Google Drive
  sync on Android. Songs and playlists sync through a `SetMusicPlayer` folder in
  your Drive; audio is uploaded once and downloaded on other devices, reusing
  a copy already on the device. Setup: [`docs/SETUP.md`](docs/SETUP.md).
- **Milestone 6 (done, sync not yet tried with a real Drive account):** the PC
  version. A local server (127.0.0.1 only, one instance) with a web page laid
  out like the phone app: the same tabs, playlists and dynamic playlists, search,
  drag & drop reordering, play modes and sleep timer; keyboard media keys and
  the Windows media controls work too. Songs come from one music
  folder; dropping files on the page copies them there. Google Drive sync is the
  same as on Android (switch in Settings, off by default).
- **Milestone 7 (PC part done):** start with Windows from the Startup folder,
  PC install steps, and the PC's Google client in `docs/SETUP.md`. Changes the
  phone app may need for full compatibility:
  [`docs/MOBILE_CHANGES.md`](docs/MOBILE_CHANGES.md).

- **Extras (after milestone 7):** cover art on Android (the picture embedded in
  each song's file); making a dynamic playlist normal; playing a combination without saving it; an optional app volume slider (up to 200% with a setting); volume normalization; a home-screen widget (Android only); playlists ordered by how much (and how
  recently) they were listened to. The PC has all of them but the widget and the
  listen order (notes: [`docs/PC_CHANGES.md`](docs/PC_CHANGES.md)). PC only:
  download a song from a YouTube link in the New tab (native AAC, never
  re-encoded, the thumbnail as its cover; tells you when you already have the
  same audio).

## Running the tests

```bash
cd android && ./gradlew :core:test :app:testDebugUnitTest
```

The app tests include a walkthrough of the screens (Robolectric) that saves
screenshots to `android/app/build/outputs/roborazzi/`.

Build the app (needs the Android SDK; `ANDROID_HOME` or `android/local.properties`):

```bash
cd android && ./gradlew :app:assembleDebug
```

```bash
cd desktop && python -m pytest && ruff check .
```
