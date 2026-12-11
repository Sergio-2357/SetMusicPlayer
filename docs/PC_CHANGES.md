# Notes for the PC app (from the Android work)

Changes made on Android that the PC must mirror. Remove an entry once it is done.

Nothing is open. Done on the PC:

1. Merging a snapshot observes every clock in it (`LibraryStore.merge_snapshot`).
2. `device.json`'s `nextSeq` is no longer written or required.
3. Cover art: `GET /cover/{songId}` and the page's song rows, mini player and
   Now playing.
4. *Make normal playlist* in a dynamic playlist's menu.
5. *Play a combination (not saved)* in the Playlists toolbar menu.
6. App volume slider and *Volume up to 200%*.
7. Home-screen widget: Android only, nothing to do.
8. *Volume slider* switch and volume normalization (`levels.json`).
9. Listen counts and the playlist order (Android 0.12.0, SEMANTICS §15):
   `plays.json`, the `plays/` step of the sync, playlists ranked by listens, and
   the page counting playing time per pass (`POST /api/player/listened`).
10. *Playlist order* value line says *cube root* for k = 3 (Android 0.12.2).

How the PC does them: [`ARCHITECTURE.md`](ARCHITECTURE.md) §4.
