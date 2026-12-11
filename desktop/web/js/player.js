// Drives the page's one <audio> element (ARCHITECTURE §4.4). Which song comes
// next is decided by the server's queue (core PlayQueue); the sleep timer is
// the SEMANTICS §8 state machine in timer.js.

import { get, send } from "./api.js";
import { ListenCounter } from "./listens.js";
import * as normalizer from "./normalizer.js";
import * as sound from "./sound.js";
import * as store from "./store.js";
import { FADING, PAUSE, RESTORE_VOLUME, RUNNING, SleepTimer, START_FADE } from "./timer.js";

const PREVIOUS_RESTARTS_AFTER_S = 5;
const FADE_STEP_MS = 50;

const audio = /** @type {HTMLAudioElement} */ (document.getElementById("audio"));
const timer = new SleepTimer();
const listeners = new Set();
const progressListeners = new Set();
const now = () => performance.now();

/** What the screens show. */
export const state = {
  /** @type {{list: string, mode: string, song: string} | null} */
  queue: null,
  mode: "in_order",
  /** The user wants music (stays true while the next song loads). */
  playing: false,
  /** Message for the snackbar after a failure, consumed by main.js. */
  error: "",
};

let switching = false;
let timerHandle = 0;
/** Counts song loads, so a measurement that finishes late can't start an old song. */
let loads = 0;
/** When the page itself last moved the position (a loop is a seek nobody asked for). */
let ownSeekAt = -Infinity;

// Listens (SEMANTICS §15): playing time per pass; the server records them.
const listens = new ListenCounter((songId) => send("POST", "/api/player/listened", { songId }));

/** A new pass of the current song starts now. */
function newPass() {
  const song = currentSong();
  if (!song) return;
  const t = now();
  listens.begin(song, store.song(song)?.durationMs ?? 0, t);
  if (!audio.paused) listens.playing(t);
}

function moveTo(seconds) {
  ownSeekAt = now();
  audio.currentTime = seconds;
}

/** @param {() => void} fn */
export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

/** Called often (position changes); keep it cheap. @param {() => void} fn */
export function onProgress(fn) {
  progressListeners.add(fn);
  return () => progressListeners.delete(fn);
}

function notify() {
  for (const fn of listeners) fn();
}

export const currentSong = () => state.queue?.song ?? null;
export const position = () => ({ at: audio.currentTime || 0, length: audio.duration || 0 });

// --- the queue --------------------------------------------------------------------------------

/** Restores the queue after a reload (paused). */
export async function restore() {
  const r = await get("/api/queue");
  state.mode = r.mode;
  if (r.queue) load(r.queue, false);
  notify();
}

/**
 * Plays a list ("all", "new" or a playlist id), optionally from a song.
 * @returns {Promise<boolean>} false if nothing in it can be played
 */
export async function playList(list, start = null) {
  const r = await send("POST", "/api/queue", { list, start });
  if (!r.ok) return false;
  load(r.data.queue, true);
  return true;
}

/**
 * Plays a combination that isn't saved (SEMANTICS §4): it only becomes the queue.
 * @param {object} expr FORMAT §4.1 JSON
 * @returns {Promise<boolean>} false if nothing in it can be played
 */
export async function playExpression(expr) {
  const r = await send("POST", "/api/queue", { expr });
  if (!r.ok) return false;
  load(r.data.queue, true);
  return true;
}

async function step(name) {
  const r = await send("POST", `/api/queue/${name}`);
  if (r.ok && r.data.queue) load(r.data.queue, state.playing || name !== "ended");
}

export const next = () => step("next");

/** Restarts the song if more than 5 s of it played, otherwise goes back one. */
export function previous() {
  if (audio.currentTime > PREVIOUS_RESTARTS_AFTER_S) {
    moveTo(0);
    newPass();
  } else {
    step("previous");
  }
}

export async function setMode(mode) {
  const r = await send("PUT", "/api/queue/mode", { mode });
  if (!r.ok) return;
  state.mode = r.data.mode;
  if (state.queue) state.queue = r.data.queue;
  audio.loop = state.mode === "repeat_one";
  notify();
}

function load(queue, autoplay) {
  const changed = !state.queue || state.queue.song !== queue.song;
  const token = ++loads;
  state.queue = queue;
  state.mode = queue.mode;
  audio.loop = queue.mode === "repeat_one";
  const wait = autoplay && normalizer.mustWait(queue.song);
  const restart = changed || audio.ended || autoplay;
  if (changed || audio.ended) {
    switching = autoplay;
    audio.src = `/audio/${queue.song}`;
  } else if (autoplay) {
    moveTo(0); // the same song again: from the start
  }
  if (restart) newPass();
  sound.setNormalization(normalizer.gainNow(queue.song));
  if (autoplay) {
    state.playing = true;
    if (wait) {
      // Normalization (SEMANTICS §14): measure first, 3 s at most, then start at its gain.
      switching = true;
      audio.pause();
      normalizer.measureForPlay(queue.song).then(() => {
        if (token !== loads || !state.playing) return;
        sound.setNormalization(normalizer.gainNow(queue.song));
        start();
      });
    } else {
      start();
    }
  }
  if (!autoplay) normalizer.measureAhead(queue.song); // restored paused: ready when played
  if (queue.upcoming) normalizer.measureAhead(queue.upcoming);
  notify();
}

function start() {
  audio.play().catch(() => {});
  onUserPlaying();
}

/** Normalization was turned on or off: the current song follows at once if measured. */
export function normalizationChanged() {
  sound.setNormalization(normalizer.gainNow(currentSong()));
  if (state.queue?.upcoming) normalizer.measureAhead(state.queue.upcoming);
}

// --- play / pause -----------------------------------------------------------------------------

export function toggle() {
  if (!state.queue) return;
  if (state.playing) pause();
  else resume();
}

export function resume() {
  if (!state.queue) return;
  state.playing = true;
  audio.play().catch(() => {});
  onUserPlaying();
  notify();
}

export function pause() {
  state.playing = false;
  audio.pause();
  applyEffects(timer.onPaused(now()));
  notify();
}

/** @param {number} seconds */
export function seek(seconds) {
  if (Number.isFinite(seconds)) moveTo(seconds);
}

function onUserPlaying() {
  applyEffects(timer.onPlaying(now()));
}

audio.addEventListener("playing", () => {
  switching = false;
  listens.playing(now());
  notify();
});
audio.addEventListener("waiting", () => listens.paused(now()));
audio.addEventListener("seeking", () => {
  // Repeat one: the element loops by seeking to 0 on its own; that starts a new pass.
  if (audio.loop && audio.currentTime < 1 && now() - ownSeekAt > 1000) newPass();
});
audio.addEventListener("pause", () => {
  listens.paused(now());
  // Paused from outside the page's buttons (e.g. the system's media controls).
  if (switching || audio.ended || !state.playing) return;
  state.playing = false;
  applyEffects(timer.onPaused(now()));
  notify();
});
audio.addEventListener("play", () => {
  if (state.playing) return;
  state.playing = true;
  onUserPlaying();
  notify();
});
audio.addEventListener("ended", () => {
  listens.end(now());
  step("ended");
});
audio.addEventListener("error", () => {
  if (!state.queue || !audio.getAttribute("src")) return;
  listens.end(now());
  switching = false;
  state.playing = false;
  applyEffects(timer.onPaused(now()));
  state.error = "This song's file can't be played.";
  notify();
});
for (const e of ["timeupdate", "durationchange", "seeked", "loadedmetadata"]) {
  audio.addEventListener(e, () => {
    for (const fn of progressListeners) fn();
  });
}

// --- sleep timer ------------------------------------------------------------------------------

/** @param {number} minutes */
export function setTimer(minutes) {
  applyEffects(timer.set(minutes, now(), state.playing));
  notify();
}

export function cancelTimer() {
  applyEffects(timer.cancel(now()));
  notify();
}

/** @returns {{remainingMs: number, paused: boolean} | null} */
export function timerStatus() {
  const remaining = timer.remainingMs(now());
  if (remaining === null) return null;
  return { remainingMs: remaining, paused: timer.state !== RUNNING && timer.state !== FADING };
}

function applyEffects(effects) {
  for (const effect of effects) {
    if (effect === PAUSE) {
      state.playing = false;
      audio.pause();
    } else if (effect === RESTORE_VOLUME) {
      sound.setFade(1);
    } else if (effect === START_FADE) {
      sound.setFade(timer.volume(now()));
    }
  }
  scheduleTimer();
  if (effects.length) notify();
}

/** Wakes up at the countdown's end, and every 50 ms during the fade. */
function scheduleTimer() {
  clearTimeout(timerHandle);
  const deadline = timer.nextDeadline();
  if (deadline === null) return;
  const wait = timer.state === FADING ? FADE_STEP_MS : Math.max(0, deadline - now());
  timerHandle = setTimeout(() => {
    const t = now();
    const effects = timer.tick(t);
    if (timer.state === FADING) sound.setFade(timer.volume(t));
    applyEffects(effects);
  }, Math.min(wait, 60000));
}
