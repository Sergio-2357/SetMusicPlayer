// Measures a song's levels off the page's main thread (levels.js).
import { measureLevels } from "./levels.js";

self.onmessage = (e) => {
  const { id, channels, sampleRate } = e.data;
  try {
    self.postMessage({ id, levels: measureLevels(channels, sampleRate) });
  } catch (err) {
    self.postMessage({ id, error: String(err) });
  }
};
