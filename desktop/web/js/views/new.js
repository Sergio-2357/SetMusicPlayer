// The New tab (UI.md §3): unmarked audio files in the music folder.

import { send } from "../api.js";
import * as player from "../player.js";
import * as router from "../router.js";
import * as store from "../store.js";
import { S } from "../strings.js";
import { actions, h, iconButton, pill, searchableList, snackbar, textButton, toolbar } from "../ui.js";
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
  const yt = youtube();
  root.append(toolbar(S.tabNew), list.search, yt.form, yt.jobs, notice, list.list);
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
    yt.update();
  };
  update();
  return { update };
}

/** Downloads from YouTube (PC only): a link field and one card per download. */
function youtube() {
  const input = h("input", { class: "field", type: "url", placeholder: S.ytHint, "aria-label": S.ytLabel });
  const start = async () => {
    const url = input.value.trim();
    if (!url) return;
    const r = await send("POST", "/api/downloads", { url });
    if (!r.ok) return snackbar(r.data?.detail?.message ?? S.ytFailed);
    input.value = "";
    store.refreshDownloads();
  };
  input.addEventListener("keydown", (e) => e.key === "Enter" && start());
  const form = h("div", { class: "yt-form" }, input, pill(S.ytDownload, start));
  const jobs = h("div", { class: "yt-jobs" });
  const played = new Set();

  const ok = (job) => send("POST", `/api/downloads/${job.id}/ok`).then(() => store.refreshDownloads());
  const remove = async (job) => {
    if (player.currentSong() === job.song) player.pause();
    const r = await send("DELETE", `/api/downloads/${job.id}`);
    if (!r.ok) return snackbar(r.data?.detail?.message ?? S.ytFailed);
    snackbar(S.ytDeleted);
    store.refreshDownloads();
  };
  const card = (job) => {
    const name = [job.title, job.artist].filter(Boolean).join(" · ") || job.url;
    const quality = S.ytQuality(job.codec, job.bitrateKbps);
    const body = {
      downloading: () => [h("p", { text: `${S.ytDownloading} ${Math.round(job.progress * 100)}%` })],
      checking: () => [h("p", { text: S.ytChecking })],
      review: () => [h("p", { text: `${quality ? `${quality}. ` : ""}${S.ytReview}` }),
        actions(textButton(S.ytDelete, () => remove(job), "danger"), textButton(S.ytOk, () => ok(job)))],
      duplicate: () => {
        const d = job.duplicateOf;
        return [h("p", { text: S.ytDuplicate(d.title, d.artist, d.where) }),
          actions(textButton(S.ytPlayIt, () => player.playList(d.where === "library" ? "all" : "new", d.song)),
            textButton(S.ytOk, () => ok(job)))];
      },
      failed: () => [h("p", { text: job.error }), actions(textButton(S.ok, () => ok(job)))],
    }[job.state]();
    const title = job.state === "duplicate" ? S.ytDuplicateTitle : job.state === "failed" ? S.ytFailed : name;
    return h("div", { class: `notice-card yt-job ${job.state}`, "data-job": job.id }, h("h2", { text: title }), ...body);
  };
  const update = () => {
    jobs.replaceChildren(...store.downloads.map(card));
    for (const job of store.downloads) {
      // A finished download plays once, so you can hear it is the right song.
      if (job.state === "review" && job.song && !played.has(job.id) && store.song(job.song)) {
        played.add(job.id);
        player.playList("new", job.song);
      }
    }
  };
  return { form, jobs, update };
}
