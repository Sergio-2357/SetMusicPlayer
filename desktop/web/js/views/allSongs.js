// The All songs tab (UI.md §3), with "Add songs" to copy files in from the PC.

import { addFiles } from "../files.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { h, pill, searchableList, toolbar } from "../ui.js";
import { play, songMenu, songRow } from "./common.js";

export function mountAllSongs(root) {
  const list = searchableList({
    emptyText: () => S.emptyAllSongs,
    render: (s) => songRow(s, { onClick: () => play("all", s.id), trailing: [songMenu(s)] }),
  });
  root.append(toolbar(S.tabAllSongs), list.search, buttons(() => play("all")), list.list);
  const update = () => list.update(store.songsOf("all"));
  update();
  return { update };
}

/** "Play" and "Add songs" (a file picker; the files are copied into the music folder). */
export function buttons(onPlay) {
  const input = h("input", { type: "file", multiple: true, accept: "audio/*,.mp3,.m4a,.aac,.ogg,.oga,.opus,.flac,.wav", hidden: true,
    onchange: () => {
      addFiles([...input.files]);
      input.value = "";
    } });
  return h("div", { class: "buttons" },
    pill(S.play, onPlay, { iconName: "play" }),
    pill(S.addSongs, () => input.click(), { kind: "tonal", iconName: "add" }),
    input);
}
