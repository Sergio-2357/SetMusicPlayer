// Rows, pickers and actions shared by several screens.

import { command } from "../api.js";
import { attachCover } from "../covers.js";
import * as player from "../player.js";
import * as router from "../router.js";
import * as store from "../store.js";
import { commandError, duration, S } from "../strings.js";
import { actions, confirm, empty, h, iconButton, modal, pill, promptName, row, searchableList, showMenu, snackbar } from "../ui.js";

/** "Artist · 3:25" (or just the duration). */
export function songSubtitle(song) {
  const time = song.durationMs ? duration(song.durationMs) : "";
  return [song.artist, time].filter(Boolean).join(" · ");
}

/** A song row; the playing song is shown in the accent color. */
export function songRow(song, { onClick, trailing = [], isNew = false } = {}) {
  const r = row({
    title: song.title,
    subtitle: songSubtitle(song),
    isNew,
    accent: player.currentSong() === song.id,
    dim: !song.hasFile,
    onClick,
    trailing,
  });
  r.dataset.id = song.id;
  attachCover(r.querySelector(".tile"), song);
  return r;
}

/** Name of a playlist ref for messages. */
export function refName(ref) {
  if (ref === "all") return S.tabAllSongs;
  return store.playlist(ref)?.name ?? S.deletedPlaylist;
}

/** Runs a command; shows its error and returns null if it was refused. */
export async function run(cmd) {
  const r = await command(cmd);
  if (r.ok) return r.data;
  snackbar(commandError(r.data, refName));
  return null;
}

/** Plays a list from a song, or says that nothing in it is on this PC. */
export async function play(list, start = null) {
  if (!(await player.playList(list, start))) snackbar(S.nothingToPlay);
}

/** "N songs", or why a dynamic playlist can't be calculated. */
export const playlistSubtitle = (p) => S.songCount(p.songs.length);

/** Icon of a playlist row. */
export const playlistTile = (p) => (p.broken ? "warning" : p.kind === "dynamic" ? "set" : "playlist");

// --- song actions -----------------------------------------------------------------------------

/** "Delete from library…": always asks first (UI.md). */
export async function deleteSong(song) {
  const ok = await confirm({ title: S.deleteSongTitle, message: S.deleteSongMessage(song.title), confirmText: S.delete });
  if (ok) await run({ type: "unmarkSong", song: song.id });
}

/** The ⋮ menu of a song in All songs. */
export function songMenu(song) {
  return iconButton("moreVert", S.more, (e) => showMenu(e.currentTarget, [
    { label: S.addToPlaylist, action: () => pickPlaylistFor(song) },
    { label: S.deleteFromLibrary, action: () => deleteSong(song) },
  ]));
}

/** Adds songs to a playlist (marking New files); says so in a snackbar. */
export async function addToPlaylist(playlistId, songIds) {
  const res = await run({ type: "addSongs", playlist: playlistId, songs: songIds.map((song) => ({ song })) });
  if (res) snackbar(S.addedToPlaylist(store.playlist(playlistId)?.name ?? ""));
  return res;
}

/** Creates a normal playlist after asking its name; resolves with its id. */
export async function createStaticPlaylist() {
  const name = await promptName({ title: S.newPlaylist, confirmText: S.create });
  if (name === null) return null;
  const res = await run({ type: "createStaticPlaylist", name });
  if (res) await store.refreshLibrary();
  return res?.playlist ?? null;
}

// --- playlist actions -------------------------------------------------------------------------

export async function renamePlaylist(p) {
  const name = await promptName({ title: S.renamePlaylist, value: p.name });
  if (name !== null && name !== p.name) await run({ type: "renamePlaylist", playlist: p.id, name });
}

/** Asks first; if dynamic playlists use it, says which ones and deletes nothing. */
export async function deletePlaylist(p) {
  if (p.usedBy.length) {
    await confirm({ title: S.inUseTitle(p.name), message: S.inUseMessage(p.usedBy.map(refName).join(", ")), cancel: false });
    return false;
  }
  if (!(await confirm({ title: S.deletePlaylistTitle, message: S.deletePlaylistMessage(p.name), confirmText: S.delete }))) return false;
  const r = await command({ type: "deletePlaylist", playlist: p.id });
  if (r.ok) return true;
  if (r.data?.error === "in_use") {
    await confirm({ title: S.inUseTitle(p.name), message: S.inUseMessage(r.data.detail.playlists.map(refName).join(", ")), cancel: false });
  } else {
    snackbar(commandError(r.data, refName));
  }
  return false;
}

/**
 * Turns a dynamic playlist into a normal one (SEMANTICS §6), after asking.
 * Refused, like Delete, while other dynamic playlists are built from it.
 * @returns {Promise<string | null>} the new normal playlist's id
 */
export async function materializePlaylist(p) {
  const inUse = (ids) =>
    confirm({ title: S.materializeInUseTitle(p.name), message: S.inUseMessage(ids.map(refName).join(", ")), cancel: false });
  if (p.usedBy.length) {
    await inUse(p.usedBy);
    return null;
  }
  const ok = await confirm({ title: S.materializeTitle, message: S.materializeMessage(p.name), confirmText: S.materializeConfirm });
  if (!ok) return null;
  const r = await command({ type: "materializePlaylist", playlist: p.id });
  if (r.ok) {
    await store.refreshLibrary(); // so the new playlist can be shown right away
    return r.data.playlist;
  }
  if (r.data?.error === "in_use") await inUse(r.data.detail.playlists);
  else snackbar(commandError(r.data, refName));
  return null;
}

/**
 * The menu items of a playlist: Rename, Delete, and for dynamic ones Edit sets
 * and Make normal playlist.
 */
export function playlistMenuItems(p, { afterDelete = null, afterMaterialize = null } = {}) {
  const items = [{ label: S.rename, action: () => renamePlaylist(p) }];
  if (p.kind === "dynamic") {
    items.push({ label: S.editSets, action: () => router.go(`dynamic/${p.id}`) });
    items.push({ label: S.materializeMenu, action: async () => {
      const id = await materializePlaylist(p);
      if (id) afterMaterialize?.(id);
    } });
  }
  items.push({ label: S.delete, action: async () => (await deletePlaylist(p)) && afterDelete?.() });
  return items;
}

// --- pickers (bottom sheets on the phone, centered cards here) --------------------------------

function pickerCard(title, list, footer = null) {
  return [h("h2", { text: title }), list.search, h("div", { class: "picker-list" }, list.list), footer];
}

/** "Add to playlist": normal playlists, with "New playlist" on top. */
export function pickPlaylistFor(song) {
  return modal((close) => {
    const list = searchableList({
      emptyText: () => S.noStaticPlaylists,
      render: (p) => row({ tile: "playlist", title: p.name, subtitle: playlistSubtitle(p), onClick: async () => {
        close();
        await addToPlaylist(p.id, [song.id]);
      } }),
    });
    list.update(store.library.playlists.filter((p) => p.kind === "static"));
    const create = row({ tile: "add", title: S.newPlaylist, onClick: async () => {
      close();
      const id = await createStaticPlaylist();
      if (id) await addToPlaylist(id, [song.id]);
    } });
    return [h("h2", { text: S.pickPlaylistTitle }), list.search, h("div", { class: "picker-list" }, create, list.list)];
  }, "picker");
}

/** "Add songs": All songs, then New files; songs already in the playlist are left out. */
export function pickSongsFor(playlist) {
  return modal((close) => {
    const chosen = new Set();
    const addButton = pill(S.addCount(0), async () => {
      close();
      if (chosen.size) await addToPlaylist(playlist.id, [...chosen]);
    }, { kind: "primary wide" });
    addButton.disabled = true;
    const list = searchableList({
      emptyText: () => S.emptyAllSongs,
      render: (s) => {
        const r = row({ title: s.title, subtitle: songSubtitle(s), isNew: s.isNew, checked: chosen.has(s.id), onClick: () => {
          if (chosen.has(s.id)) chosen.delete(s.id);
          else chosen.add(s.id);
          r.querySelector(".check").classList.toggle("on", chosen.has(s.id));
          addButton.textContent = S.addCount(chosen.size);
          addButton.disabled = chosen.size === 0;
        } });
        return r;
      },
    });
    const inside = new Set(playlist.songs);
    list.update([...store.songsOf("all"), ...store.songsOf("new")].filter((s) => !inside.has(s.id)));
    return pickerCard(S.pickSongsTitle, list, actions(addButton));
  }, "picker");
}

/** "Use playlist": All songs and the playlists that can be combined into `editing`. */
export function pickOperand(editingId, taken) {
  return modal((close) => {
    const editing = editingId ? store.playlist(editingId) : null;
    const loops = new Set(editing?.dependents ?? []);
    const options = [
      { id: "all", name: S.tabAllSongs, kind: "all", songs: store.library.allSongs, search: "all songs" },
      ...store.library.playlists,
    ].filter((p) => p.id !== editingId && !taken.includes(p.id) && !loops.has(p.id));
    const list = searchableList({
      emptyText: () => S.noStaticPlaylists,
      render: (p) => row({ tile: p.kind === "all" ? "allSongs" : playlistTile(p), title: p.name, subtitle: S.songCount(p.songs.length), onClick: () => close(p.id) }),
    });
    list.update(options);
    return pickerCard(S.pickOperandTitle, list);
  }, "picker");
}

export { empty };
