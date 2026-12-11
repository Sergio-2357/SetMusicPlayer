// Starts the page: the screen for the current route, the mini player, the
// bottom navigation, drag & drop of audio files, and the server's events.

import { attachCover } from "./covers.js";
import { addFiles } from "./files.js";
import * as media from "./media.js";
import * as normalizer from "./normalizer.js";
import * as player from "./player.js";
import * as router from "./router.js";
import * as sound from "./sound.js";
import * as store from "./store.js";
import { S } from "./strings.js";
import { h, icon, iconButton, snackbar } from "./ui.js";
import { mountAllSongs } from "./views/allSongs.js";
import { mountDynamicEditor } from "./views/dynamicEditor.js";
import { mountNew } from "./views/new.js";
import { mountNowPlaying } from "./views/nowPlaying.js";
import { mountPlaylist } from "./views/playlist.js";
import { mountPlaylists } from "./views/playlists.js";
import { mountSettings } from "./views/settings.js";

const VIEWS = {
  playlists: mountPlaylists,
  all: mountAllSongs,
  new: mountNew,
  playlist: mountPlaylist,
  dynamic: mountDynamicEditor,
  combination: (root) => mountDynamicEditor(root, null, { playOnly: true }),
  settings: mountSettings,
  playing: mountNowPlaying,
};

const screen = document.getElementById("screen");
/** @type {{update?: () => void, destroy?: () => void} | null} */
let view = null;

function show(route) {
  view?.destroy?.();
  screen.replaceChildren();
  screen.scrollTop = 0;
  view = VIEWS[route.name](screen, route.id);
  drawTabs(route);
  drawMiniPlayer();
}

// --- bottom navigation ------------------------------------------------------------------------

const TABS = [
  { route: "playlists", label: S.tabPlaylists, icon: "playlist" },
  { route: "all", label: S.tabAllSongs, icon: "allSongs" },
  { route: "new", label: S.tabNew, icon: "newSongs" },
];

function drawTabs(route) {
  const nav = document.getElementById("tabs");
  nav.replaceChildren(...TABS.map((t) =>
    h("button", { class: `tab${route.tab === t.route ? " active" : ""}`, onclick: () => router.tab(t.route) },
      h("span", { class: "tab-icon" }, icon(t.icon)), h("span", { class: "tab-label", text: t.label }))));
}

// --- mini player ------------------------------------------------------------------------------

const mini = document.getElementById("mini-player");
const miniBar = h("div", { class: "mini-progress" }, h("div", { class: "mini-progress-fill" }));

function drawMiniPlayer() {
  const id = player.currentSong();
  const song = id ? store.song(id) : null;
  mini.hidden = !id || router.current().name === "playing";
  if (mini.hidden) return;
  mini.replaceChildren(
    miniBar,
    h("div", { class: "mini-body", role: "button", tabindex: "0", onclick: () => router.go("playing") },
      miniTile(song),
      h("div", { class: "lines" },
        h("div", { class: "title", text: song?.title ?? "" }),
        h("div", { class: "subtitle", text: song?.artist ?? "" })),
      iconButton(player.state.playing ? "pause" : "play", player.state.playing ? S.pause : S.play, player.toggle),
      iconButton("skipNext", S.next, player.next)));
  drawMiniProgress();
}

function miniTile(song) {
  const tile = h("div", { class: "tile accent" }, icon("song"));
  attachCover(tile, song, { lazy: false });
  return tile;
}

function drawMiniProgress() {
  const { at, length } = player.position();
  miniBar.firstChild.style.width = length ? `${(100 * at) / length}%` : "0";
}

// --- drag & drop of audio files ---------------------------------------------------------------

function setUpDrop() {
  const hint = document.getElementById("drop-hint");
  hint.append(h("div", { class: "drop-card" }, icon("add"), h("div", { text: S.dropHint })));
  let depth = 0;
  const hasFiles = (e) => [...(e.dataTransfer?.types ?? [])].includes("Files");
  addEventListener("dragenter", (e) => {
    if (!hasFiles(e)) return;
    depth++;
    hint.hidden = false;
  });
  addEventListener("dragleave", (e) => {
    if (!hasFiles(e)) return;
    depth = Math.max(0, depth - 1);
    if (!depth) hint.hidden = true;
  });
  addEventListener("dragover", (e) => hasFiles(e) && e.preventDefault());
  addEventListener("drop", (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth = 0;
    hint.hidden = true;
    addFiles([...e.dataTransfer.files]);
  });
}

// --- start ------------------------------------------------------------------------------------

async function main() {
  setUpDrop();
  store.subscribe(() => {
    view?.update?.();
    drawMiniPlayer();
  });
  player.subscribe(() => {
    if (player.state.error) {
      snackbar(player.state.error);
      player.state.error = "";
    }
    view?.update?.();
    drawMiniPlayer();
  });
  player.onProgress(drawMiniProgress);
  router.onChange(show);
  media.start();
  try {
    await store.start();
    await Promise.all([sound.load(), normalizer.load()]);
    await player.restore();
  } catch {
    screen.replaceChildren(h("div", { class: "empty", text: S.connectionLost }));
    return;
  }
  show(router.current());
}

main();
