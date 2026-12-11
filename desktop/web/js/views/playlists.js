// The Playlists tab (UI.md §3).

import * as router from "../router.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { choose, h, icon, iconButton, row, searchableList, showMenu, toolbar } from "../ui.js";
import { createStaticPlaylist, playlistMenuItems, playlistSubtitle, playlistTile } from "./common.js";

export function mountPlaylists(root) {
  const list = searchableList({
    emptyText: () => S.emptyPlaylists,
    render: (p) => {
      const r = row({
        tile: playlistTile(p),
        title: p.name,
        subtitle: playlistSubtitle(p),
        warning: p.broken,
        onClick: () => router.go(`playlist/${p.id}`),
        trailing: [iconButton("moreVert", S.more, (e) => showMenu(e.currentTarget, playlistMenuItems(p)))],
      });
      return r;
    },
  });
  const fab = h("button", { class: "fab", title: S.newPlaylist, "aria-label": S.newPlaylist, onclick: async () => {
    const kind = await choose(S.newPlaylist, [
      { label: S.kindStatic, value: "static" },
      { label: S.kindDynamic, value: "dynamic" },
    ]);
    if (kind === "static") {
      const id = await createStaticPlaylist();
      if (id) router.go(`playlist/${id}`);
    } else if (kind === "dynamic") {
      router.go("dynamic/new");
    }
  } }, icon("add"));
  root.append(
    toolbar(S.tabPlaylists, { menu: () => [
      { label: S.playCombinationMenu, action: () => router.go("combination") },
      { label: S.settings, action: () => router.go("settings") },
    ] }),
    list.search,
    list.list,
    fab,
  );
  const update = () => list.update(store.library.playlists);
  update();
  return { update };
}
