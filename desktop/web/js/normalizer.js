// Volume normalization (SEMANTICS §14): each song's levels are measured once
// and kept in levels.json on this PC. The page decodes the song (at its own
// sample rate, so the samples are the file's) and measures it in a worker.
// Measuring runs one song at a time, like Android's single worker.

import { get, send } from "./api.js";
import { MAX_MEASURE_WAIT_MS, normalizationGain } from "./volume.js";
import { settings } from "./sound.js";

/** @type {Map<string, {peak: number, loudness?: number | null}>} */
const known = new Map();
/** Songs that couldn't be read this session (not saved: the file may come back). */
const unreadable = new Set();
/** Songs being measured → the promise of their levels (null if unreadable). */
const pending = new Map();
let queue = Promise.resolve();
let worker = null;
let nextJob = 0;

export async function load() {
  const r = await get("/api/levels");
  for (const [id, levels] of Object.entries(r.songs ?? {})) known.set(id, levels);
}

export const enabled = () => settings.normalization !== "off";

/** The gain to play `songId` at right now: 1 when off or not measured yet. */
export function gainNow(songId) {
  return songId ? normalizationGain(settings.normalization, known.get(songId)) : 1;
}

/** True when playback should wait for this song to be measured first. */
export function mustWait(songId) {
  return enabled() && !!songId && !known.has(songId) && !unreadable.has(songId);
}

/**
 * Measures the song if needed. Resolves within 3 s whatever happens (then the
 * song plays at gain 1 this time); a later result is still kept for next time.
 */
export function measureForPlay(songId) {
  return Promise.race([measure(songId), new Promise((r) => setTimeout(r, MAX_MEASURE_WAIT_MS))]);
}

/** Measures the song that plays next, so it usually starts without waiting. */
export function measureAhead(songId) {
  if (mustWait(songId)) measure(songId);
}

function measure(songId) {
  if (known.has(songId)) return Promise.resolve(known.get(songId));
  if (unreadable.has(songId)) return Promise.resolve(null);
  if (!pending.has(songId)) {
    const job = queue.then(() => read(songId)).then(
      async (levels) => {
        known.set(songId, levels);
        // Kept for next time; if saving fails it is just measured again later.
        await send("PUT", `/api/levels/${encodeURIComponent(songId)}`, levels).catch(() => {});
        return levels;
      },
      () => {
        unreadable.add(songId);
        return null;
      },
    ).finally(() => pending.delete(songId));
    queue = job.catch(() => {});
    pending.set(songId, job);
  }
  return pending.get(songId);
}

async function read(songId) {
  const id = encodeURIComponent(songId);
  const [source, response] = await Promise.all([get(`/api/levels/${id}/source`), fetch(`/audio/${id}`)]);
  if (!response.ok) throw new Error(`audio ${response.status}`);
  const bytes = await response.arrayBuffer();
  // Decoding at the file's own rate keeps the samples as they are (no resampling).
  const rate = source.sampleRate || 48000;
  const decoded = await new OfflineAudioContext(1, 1, rate).decodeAudioData(bytes);
  const channels = [];
  for (let c = 0; c < decoded.numberOfChannels; c++) channels.push(decoded.getChannelData(c).slice());
  return inWorker(channels, decoded.sampleRate);
}

function inWorker(channels, sampleRate) {
  worker ??= new Worker(new URL("./levelsWorker.js", import.meta.url), { type: "module" });
  const id = ++nextJob;
  return new Promise((resolve, reject) => {
    const onMessage = (e) => {
      if (e.data.id !== id) return;
      worker.removeEventListener("message", onMessage);
      if (e.data.error) reject(new Error(e.data.error));
      else resolve(e.data.levels);
    };
    worker.addEventListener("message", onMessage);
    worker.postMessage({ id, channels, sampleRate }, channels.map((c) => c.buffer));
  });
}
