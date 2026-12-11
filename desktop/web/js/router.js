// Hash routes: #/playlists, #/all, #/new, #/playlist/<id>, #/dynamic/new,
// #/dynamic/<id>, #/combination (play a combination without saving it),
// #/settings, #/playing.

/** @typedef {{name: string, id: string | null, tab: string}} Route */

const TAB_OF = { playlists: "playlists", all: "all", new: "new" };

/** @returns {Route} */
export function current() {
  const [name = "playlists", id = null] = location.hash.replace(/^#\/?/, "").split("/");
  const known = ["playlists", "all", "new", "playlist", "dynamic", "combination", "settings", "playing"];
  const n = known.includes(name) ? name : "playlists";
  return { name: n, id: id ? decodeURIComponent(id) : null, tab: TAB_OF[n] ?? "playlists" };
}

let depth = 0; // screens opened inside the page that "back" can return from

/** Opens a screen. @param {string} path e.g. "playlist/abc" */
export function go(path) {
  depth++;
  location.hash = `#/${path}`;
}

/** Shows another screen in place of this one (same depth). @param {string} path */
export function replace(path) {
  location.replace(`#/${path}`);
}

/** Switches tab (tabs are not stacked). @param {string} path */
export function tab(path) {
  depth = 0;
  location.replace(`#/${path}`);
}

/** Back to the screen the user came from, or to `fallback` after a reload. */
export function back(fallback = "playlists") {
  if (depth > 0) {
    depth--;
    history.back();
  } else {
    location.replace(`#/${fallback}`);
  }
}

/** @param {(r: Route) => void} fn */
export function onChange(fn) {
  addEventListener("hashchange", () => fn(current()));
}
