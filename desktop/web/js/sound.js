// The output volume (SEMANTICS §13): normalization × app volume × sleep-timer
// fade. `audio.volume` stops at 1, so once the page has had a click or key
// press the `<audio>` element plays through a Web Audio GainNode, which can
// also go above 1 (the 200% setting, normalization of quiet songs).
// Also keeps this PC's volume settings (settings.json, never synced).

import { get, send } from "./api.js";
import { appGain, DEFAULT_APP_VOLUME, maxAppVolume } from "./volume.js";

const audio = /** @type {HTMLAudioElement} */ (document.getElementById("audio"));

/** This PC's volume settings, as /api/settings gives them. */
export const settings = {
  appVolume: DEFAULT_APP_VOLUME,
  volumeBoost: false,
  volumeSlider: false,
  normalization: "off",
};

/** The slider's value while it is dragged (not saved yet), else null. */
let liveVolume = null;
let normalizationFactor = 1;
let fadeFactor = 1;

/** @type {AudioContext | null} */
let context = null;
/** @type {GainNode | null} */
let gainNode = null;

const listeners = new Set();

/** @param {() => void} fn */
export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

/** The app volume in effect: 100 % while the slider setting is off. */
export function appVolume() {
  if (!settings.volumeSlider) return DEFAULT_APP_VOLUME;
  return liveVolume ?? settings.appVolume;
}

export const maxVolume = () => maxAppVolume(settings.volumeBoost);

function apply() {
  const total = normalizationFactor * appGain(appVolume()) * fadeFactor;
  if (gainNode && context) {
    audio.volume = 1;
    gainNode.gain.value = total;
  } else {
    audio.volume = Math.min(Math.max(total, 0), 1);
  }
}

/** The song's normalization gain (§14); 1 when off or not measured. */
export function setNormalization(factor) {
  normalizationFactor = factor;
  apply();
}

/** The sleep timer's fade factor (§8): 1 except while fading. */
export function setFade(factor) {
  fadeFactor = factor;
  apply();
}

/** While the slider is dragged: the volume changes live, nothing is saved. */
export function previewVolume(percent) {
  liveVolume = percent;
  apply();
}

/** When the slider is released: saves the value. */
export async function saveVolume(percent) {
  liveVolume = null;
  await update({ appVolume: percent });
}

/** Saves setting changes (the server clamps, e.g. turning the 200% switch off). */
export async function update(changes) {
  Object.assign(settings, changes);
  apply();
  notify();
  const r = await send("PUT", "/api/settings", changes);
  if (r.ok) adopt(r.data);
}

export async function load() {
  adopt(await get("/api/settings"));
}

function adopt(s) {
  for (const key of Object.keys(settings)) if (key in s) settings[key] = s[key];
  apply();
  notify();
}

function notify() {
  for (const fn of listeners) fn();
}

/**
 * Routes the `<audio>` element through the GainNode. Browsers only start an
 * AudioContext after a click or key press, so this runs on the first one. The
 * element is connected only once the context runs: a context that never starts
 * would silence the music, so until then `audio.volume` does the work (up to 1).
 */
export function connect() {
  if (context) {
    if (context.state === "suspended") context.resume().catch(() => {});
    return;
  }
  let ctx;
  try {
    ctx = new AudioContext();
  } catch {
    return;
  }
  context = ctx;
  const attach = () => {
    if (gainNode || ctx.state !== "running") return;
    try {
      const source = ctx.createMediaElementSource(audio);
      const gain = ctx.createGain();
      source.connect(gain).connect(ctx.destination);
      gainNode = gain;
      apply();
    } catch {
      // Stay on audio.volume.
    }
  };
  ctx.addEventListener("statechange", attach);
  ctx.resume().then(attach, () => {});
  attach();
}

for (const event of ["pointerdown", "keydown"]) addEventListener(event, connect, { capture: true });
audio.addEventListener("play", () => {
  if (context?.state === "suspended") context.resume().catch(() => {});
});
