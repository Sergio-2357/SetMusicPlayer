# SetMusicPlayer

A playlist-centred music player for Android (main app) and PC (local web app),
synced through Google Drive. Its distinguishing feature is **dynamic
playlists** built with set operations (union, intersection, difference,
symmetric difference).

- Plan: [`docs/PLAN.md`](docs/PLAN.md)
- Architecture: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- Specs: [`spec/`](spec) (data format, semantics, sync), with shared test cases in `spec/testcases/`

## Status

Milestone 1 is done: the shared core logic in Kotlin (`android/core`) and Python
(`desktop/setmusicplayer/core`), both passing the same test cases.

## Running the tests

```bash
cd android && ./gradlew :core:test
```

```bash
cd desktop && python -m pytest
```
