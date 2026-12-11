// Now playing (UI.md §3): song, progress, controls, play mode and sleep timer.

import { get, send } from "../api.js";
import * as player from "../player.js";
import * as router from "../router.js";
import * as store from "../store.js";
import { duration, S } from "../strings.js";
import { actions, h, icon, iconButton, modal, textButton, toolbar } from "../ui.js";

const MODES = [
  { mode: "in_order", icon: "repeat" },
  { mode: "shuffle", icon: "shuffle" },
  { mode: "repeat_one", icon: "repeatOne" },
];
const PRESETS = [15, 30, 45, 60, 90];

export function mountNowPlaying(root) {
  const title = h("div", { class: "np-title" });
  const artist = h("div", { class: "np-artist" });
  const slider = h("input", { type: "range", class: "seek", min: "0", max: "0", step: "0.1", value: "0", "aria-label": "Position" });
  const at = h("span"), length = h("span");
  let dragging = false;
  slider.addEventListener("input", () => {
    dragging = true;
    at.textContent = duration(slider.valueAsNumber * 1000);
    paintSlider();
  });
  slider.addEventListener("change", () => {
    dragging = false;
    player.seek(slider.valueAsNumber);
  });
  const playButton = h("button", { class: "play-button", onclick: player.toggle });
  const modes = h("div", { class: "modes" });
  const timerButton = h("button", { class: "timer-button", onclick: () => timerDialog() });

  root.append(
    toolbar(S.nowPlaying, { back: () => router.back() }),
    h("div", { class: "now-playing" },
      h("div", { class: "artwork" }, icon("song")),
      title, artist,
      h("div", { class: "seek-box" }, slider, h("div", { class: "times" }, at, length)),
      h("div", { class: "controls" },
        iconButton("skipPrevious", S.previous, player.previous, "big"),
        playButton,
        iconButton("skipNext", S.next, player.next, "big")),
      modes,
      timerButton));

  function paintSlider() {
    const max = Number(slider.max) || 0;
    slider.style.setProperty("--fill", max ? `${(100 * slider.valueAsNumber) / max}%` : "0%");
  }

  function progress() {
    if (dragging) return;
    const p = player.position();
    slider.max = String(p.length || 0);
    slider.value = String(p.at);
    at.textContent = duration(p.at * 1000);
    length.textContent = duration(p.length * 1000);
    paintSlider();
  }

  function drawTimer() {
    const t = player.timerStatus();
    timerButton.classList.toggle("on", !!t);
    timerButton.replaceChildren(icon("timer"),
      !t ? S.sleepTimer : t.paused ? S.stopsInPaused(duration(t.remainingMs)) : S.stopsIn(duration(t.remainingMs)));
  }

  const update = () => {
    const song = store.song(player.currentSong() ?? "");
    title.textContent = song?.title ?? "";
    artist.textContent = song?.artist ?? "";
    playButton.replaceChildren(icon(player.state.playing ? "pause" : "play"));
    playButton.setAttribute("aria-label", player.state.playing ? S.pause : S.play);
    modes.replaceChildren(...MODES.map((m) => h("button", {
      class: `mode${player.state.mode === m.mode ? " on" : ""}`,
      onclick: () => player.setMode(m.mode),
    }, icon(m.icon), S.modes[m.mode])));
    drawTimer();
    progress();
  };
  const stopProgress = player.onProgress(progress);
  const ticker = setInterval(drawTimer, 500); // the countdown runs only while visible
  update();
  return { update, destroy: () => {
    stopProgress();
    clearInterval(ticker);
  } };
}

/** With no timer: presets and a minutes field. While one runs: Cancel timer · Change · Close. */
async function timerDialog() {
  if (player.timerStatus()) {
    const choice = await modal((close) => [
      h("h2", { text: S.sleepTimer }),
      actions(textButton(S.timerCancel, () => close("cancel")), textButton(S.timerChange, () => close("change")),
        textButton(S.timerClose, () => close(null))),
    ]);
    if (choice === "cancel") player.cancelTimer();
    if (choice !== "change") return;
  }
  const last = (await get("/api/settings")).lastTimerMinutes;
  const minutes = await modal((close) => {
    const field = h("input", { class: "field", type: "number", min: "1", max: "1440", value: String(last), "aria-label": S.minutes });
    const start = () => {
      const n = Math.round(field.valueAsNumber);
      if (n >= 1 && n <= 1440) close(n);
    };
    field.addEventListener("keydown", (e) => e.key === "Enter" && start());
    const presets = h("div", { class: "presets" }, ...PRESETS.map((n) => h("button", {
      class: `chip${n === last ? " on" : ""}`, text: S.timerPreset(n), onclick: () => close(n),
    })));
    return [
      h("h2", { text: S.sleepTimer }),
      h("p", { class: "message", text: S.timerExplanation }),
      presets,
      h("label", { class: "field-box" }, h("span", { class: "field-label", text: S.minutes }), field),
      actions(textButton(S.cancel, () => close(null)), textButton(S.timerStart, start)),
    ];
  });
  if (typeof minutes !== "number") return;
  player.setTimer(minutes);
  await send("PUT", "/api/settings", { lastTimerMinutes: minutes });
}
