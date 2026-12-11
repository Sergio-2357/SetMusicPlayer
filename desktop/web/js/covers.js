// Song covers (UI.md §1, "Covers"): the picture embedded in the song's file,
// served by /cover/<songId>. The URL carries the file's version, so the browser
// keeps each cover for good and asks again only after the file changed.
// Without a cover the tile keeps its `song` icon.

import { h } from "./ui.js";

/** Cover URLs known to load, or known to have no cover (this page's lifetime). */
const loaded = new Set();
const missing = new Set();

/** The cover's URL, or null while the song has no file on this PC. */
export function coverUrl(song) {
  if (!song || !song.hasFile || song.cover == null) return null;
  return `/cover/${encodeURIComponent(song.id)}?v=${song.cover}`;
}

/**
 * Puts `song`'s cover over the icon in `tile` (a row's tile, the mini player's,
 * or Now playing's artwork), cropped to a square with the tile's rounded corners.
 */
export function attachCover(tile, song, { lazy = true } = {}) {
  const url = coverUrl(song);
  if (!url || missing.has(url)) return;
  const img = h("img", { class: "cover", alt: "", decoding: "async", loading: lazy ? "lazy" : "eager" });
  if (loaded.has(url)) tile.classList.add("has-cover");
  img.onload = () => {
    loaded.add(url);
    tile.classList.add("has-cover");
  };
  img.onerror = () => {
    if (!loaded.has(url)) missing.add(url);
    tile.classList.remove("has-cover");
    img.remove();
  };
  img.src = url;
  tile.append(img);
}
