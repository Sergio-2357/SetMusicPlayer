// Gains for the app volume (SEMANTICS §13) and volume normalization (§14).
// Pure functions (tests/web_spec.mjs runs them), ports of Android's
// AppVolume.kt and Normalization.kt.

export const DEFAULT_APP_VOLUME = 100;
export const MAX_APP_VOLUME = 100;
/** The slider's top while *Volume up to 200%* is on. */
export const MAX_APP_VOLUME_BOOSTED = 200;

export const NORMALIZATIONS = ["off", "loudness", "peak"];
export const TARGET_LUFS = -14;
/** +12 dB at most, so near-silent songs are not blown up. */
export const MAX_NORMALIZATION_GAIN = 10 ** (12 / 20);

/** Playback waits this long at most for a song to be measured (§14). */
export const MAX_MEASURE_WAIT_MS = 3000;

export const maxAppVolume = (boost) => (boost ? MAX_APP_VOLUME_BOOSTED : MAX_APP_VOLUME);

/**
 * The gain of a slider value: squared up to 100 %, so the low end gets most of
 * the slider; linear above, to 2× (+6 dB) at 200 %.
 * @param {number} percent
 */
export function appGain(percent) {
  const p = Math.min(Math.max(percent, 0), MAX_APP_VOLUME_BOOSTED) / 100;
  return p <= 1 ? p * p : p;
}

/**
 * The normalization gain of a song (1 when off, when the song is silent, or,
 * for same loudness, when it has no loudness).
 * @param {string} mode "off" | "loudness" | "peak"
 * @param {{peak: number, loudness?: number | null} | null | undefined} levels
 */
export function normalizationGain(mode, levels) {
  if (mode === "off" || !levels || !(levels.peak > 0)) return 1;
  const headroom = 1 / levels.peak;
  let gain;
  if (mode === "loudness") {
    gain = levels.loudness == null ? 1 : Math.min(10 ** ((TARGET_LUFS - levels.loudness) / 20), headroom);
  } else if (mode === "peak") {
    gain = headroom;
  } else {
    return 1;
  }
  return Math.min(gain, MAX_NORMALIZATION_GAIN);
}
