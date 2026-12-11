# Notes for the PC app (from the Android work)

Changes made on Android that the PC must mirror. Remove an entry once it is done.

## 1. Observe the clocks of a merged snapshot (SEMANTICS §1)

`LibraryStore.mergeSnapshot` on Android now calls `clock.observe` on every clock
in the incoming snapshot before merging it: each register's `c` (song `meta`,
`marked`, `title`; playlist `name`, `deleted`, `expr`; member `in`, `pos`), plus
`unmarkedAt` and `createdAt`. Without this, a device that catches up only
through a snapshot (its old op files compacted away) and whose wall clock is
behind can stamp new edits earlier than edits it has already seen, so they lose.

- Do the same in `desktop/setmusicplayer/library/store.py` → `merge_snapshot`.
- Test (Android: `LibraryStoreTest`, "edits made after merging a snapshot come
  after its clocks"): with a frozen wall clock, merge a snapshot holding a
  playlist stamped far in the future, create a playlist, and check that its
  clock is not earlier than the snapshot's.

## 2. `device.json` `nextSeq` is no longer written (optional)

FORMAT §7 dropped `nextSeq` (`sync.json`'s `lastSeq` replaced it). The PC may
keep writing it, but should not require it when reading.
