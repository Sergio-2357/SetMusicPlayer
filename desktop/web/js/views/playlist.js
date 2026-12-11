// A playlist (UI.md §3): songs in playlist order, drag to reorder (normal
// playlists, not while searching); dynamic ones show their formula.

import * as router from "../router.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { dragHandle, empty, enableReorder, h, iconButton, pill, searchableList, showMenu, toolbar } from "../ui.js";
import { pickSongsFor, play, playlistMenuItems, refName, run, songRow } from "./common.js";

/** "Difference of All songs, Road trip". */
function formula(expr) {
  if (!expr?.op) return "";
  const names = (expr.args ?? []).map((a) => (a.ref ? refName(a.ref) : "…")).join(", ");
  return S.formula(S.ops[expr.op] ?? expr.op, names);
}

export function mountPlaylist(root, id) {
  const title = h("h1");
  const head = h("header", { class: "toolbar" },
    iconButton("back", S.back, () => router.back()),
    title,
    iconButton("moreVert", S.more, (e) => {
      const p = store.playlist(id);
      if (p) showMenu(e.currentTarget, playlistMenuItems(p, { afterDelete: () => router.back(), afterMaterialize: (id) => router.replace(`playlist/${id}`) }));
    }));
  const info = h("div");
  const buttons = h("div", { class: "buttons" });
  const list = searchableList({
    emptyText: () => (store.playlist(id)?.kind === "dynamic" ? S.emptyDynamic : S.emptyPlaylist),
    render: (s) => {
      const p = store.playlist(id);
      const trailing = [];
      if (p?.kind === "static") {
        trailing.push(iconButton("moreVert", S.more, (e) => showMenu(e.currentTarget, [
          { label: S.removeFromPlaylist, action: () => run({ type: "removeSong", playlist: id, song: s.id }) },
        ])));
        if (!list.query) trailing.push(dragHandle());
      }
      return songRow(s, { onClick: () => play(id, s.id), trailing });
    },
  });
  enableReorder(list.list, (song, toIndex) => run({ type: "moveSong", playlist: id, song, toIndex }));
  const screen = [head, list.search, info, buttons, list.list];
  root.append(...screen);

  let kind = null;
  let gone = false;
  const update = () => {
    const p = store.playlist(id);
    if (!p) {
      // Deleted, or not known yet (just made here or by sync): shown once it is.
      gone = true;
      title.textContent = "";
      root.replaceChildren(toolbar("", { back: () => router.back() }), empty(S.playlistGone));
      return;
    }
    if (gone) {
      gone = false;
      root.replaceChildren(...screen);
    }
    title.textContent = p.name;
    info.replaceChildren(
      p.kind !== "dynamic" ? "" :
        p.broken ? h("p", { class: "formula warning", text: S.brokenDetail }) : h("p", { class: "formula", text: formula(p.expr) }),
    );
    if (kind !== p.kind) {
      kind = p.kind;
      buttons.replaceChildren(
        pill(S.play, () => play(id), { iconName: "play" }),
        p.kind === "static" ? pill(S.addSongs, () => pickSongsFor(store.playlist(id)), { kind: "tonal", iconName: "add" }) : "",
      );
    }
    list.update(store.songsOf(id));
  };
  update();
  return { update };
}
