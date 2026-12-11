// The New tab (UI.md §3): unmarked audio files in the music folder.

import * as router from "../router.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { h, iconButton, pill, searchableList, snackbar, toolbar } from "../ui.js";
import { pickPlaylistFor, play, run, songRow } from "./common.js";

export function mountNew(root) {
  const list = searchableList({
    emptyText: () => S.emptyNew,
    render: (s) => songRow(s, {
      isNew: true,
      onClick: () => play("new", s.id),
      trailing: [
        iconButton("playlistAdd", S.addToPlaylist, () => pickPlaylistFor(s)),
        iconButton("check", S.addToLibrary, async () => {
          if (await run({ type: "markSong", song: s.id })) snackbar(S.addedToLibrary(s.title));
        }),
      ],
    }),
  });
  const notice = h("div");
  root.append(toolbar(S.tabNew), list.search, notice, list.list);
  const update = () => {
    const lib = store.library;
    const scan = lib.scan;
    notice.replaceChildren(
      !scan.folderOk
        ? h("div", { class: "notice-card" },
            h("h2", { text: S.folderTitle }),
            h("p", { text: S.folderMessage(lib.musicFolder) }),
            pill(S.openSettings, () => router.go("settings")))
        : scan.running
          ? h("div", { class: "progress-line", text: S.scanProgress(scan.done, scan.total) })
          : "",
    );
    list.update(store.songsOf("new"));
  };
  update();
  return { update };
}
