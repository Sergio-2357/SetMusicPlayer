// The last /api/library and /api/sync answers; views subscribe to changes.

import { get, listen } from "./api.js";

/** @type {any} */
export let library = null;
/** @type {{state: string, lastSyncAt: number, error: string}} */
export let syncStatus = { state: "off", lastSyncAt: 0, error: "" };

const listeners = new Set();

/** @param {() => void} fn @returns {() => void} unsubscribe */
export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

function notify() {
  for (const fn of listeners) fn();
}

export async function refreshLibrary() {
  library = await get("/api/library");
  notify();
}

export async function refreshSync() {
  syncStatus = await get("/api/sync");
  notify();
}

/** Loads everything, then follows the server's events. */
export async function start() {
  await Promise.all([refreshLibrary(), refreshSync()]);
  listen((event) => {
    if (event === "library" || event === "reconnected") refreshLibrary();
    if (event === "sync" || event === "reconnected") refreshSync();
  });
}

/** @param {string} id */
export const song = (id) => library?.songs[id];

/** @param {string} id */
export const playlist = (id) => library?.playlists.find((p) => p.id === id);

/** Songs of a list: "all", "new" or a playlist id. */
export function songsOf(listId) {
  if (!library) return [];
  const ids = listId === "all" ? library.allSongs : listId === "new" ? library.newSongs : playlist(listId)?.songs ?? [];
  return ids.map((id) => library.songs[id]).filter(Boolean);
}
