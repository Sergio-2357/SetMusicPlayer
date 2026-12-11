// How loud a song is (SEMANTICS §14): the sample peak and the integrated
// loudness of ITU-R BS.1770 / EBU R128. A direct port of Android's
// LevelMeter.kt; pure, so tests/web_spec.mjs checks it with a −23 dBFS sine.

const BLOCK_STEPS = 4;
const ABSOLUTE_GATE = -70;
const RELATIVE_GATE = 10;

/** BS.1770 K-weighting for any sample rate (the constants of libebur128). */
function shelf(rate) {
  const f0 = 1681.974450955533;
  const gainDb = 3.999843853973347;
  const q = 0.7071752369554196;
  const k = Math.tan((Math.PI * f0) / rate);
  const vh = 10 ** (gainDb / 20);
  const vb = vh ** 0.4996667741545416;
  const a0 = 1 + k / q + k * k;
  return [(vh + (vb * k) / q + k * k) / a0, (2 * (k * k - vh)) / a0, (vh - (vb * k) / q + k * k) / a0,
    (2 * (k * k - 1)) / a0, (1 - k / q + k * k) / a0];
}

function highPass(rate) {
  const f0 = 38.13547087602444;
  const q = 0.5003270373238773;
  const k = Math.tan((Math.PI * f0) / rate);
  const a0 = 1 + k / q + k * k;
  return [1, -2, 1, (2 * (k * k - 1)) / a0, (1 - k / q + k * k) / a0];
}

const loudness = (meanSquare) => -0.691 + 10 * Math.log10(meanSquare);
const mean = (xs) => xs.reduce((a, b) => a + b, 0) / xs.length;

/**
 * Measures decoded audio.
 * @param {Float32Array[]} channels one array of samples (−1..1) per channel, all the same length
 * @param {number} sampleRate
 * @returns {{peak: number, loudness: number | null}} loudness in LUFS, null for silence
 */
export function measureLevels(channels, sampleRate) {
  const frames = channels.length ? channels[0].length : 0;
  const stepFrames = Math.max(1, Math.floor(sampleRate / 10)); // 100 ms
  const stepCount = Math.floor(frames / stepFrames); // a partial last step is dropped
  const steps = new Float64Array(stepCount);
  const s = shelf(sampleRate);
  const hp = highPass(sampleRate);
  let peak = 0;
  for (const x of channels) {
    // Two biquads in a row (direct form I), as in LevelMeter.kt.
    let ax1 = 0, ax2 = 0, ay1 = 0, ay2 = 0, bx1 = 0, bx2 = 0, by1 = 0, by2 = 0;
    for (let i = 0; i < frames; i++) {
      const v = x[i];
      const m = v < 0 ? -v : v;
      if (m > peak) peak = m;
      const a = s[0] * v + s[1] * ax1 + s[2] * ax2 - s[3] * ay1 - s[4] * ay2;
      ax2 = ax1; ax1 = v; ay2 = ay1; ay1 = a;
      const b = hp[0] * a + hp[1] * bx1 + hp[2] * bx2 - hp[3] * by1 - hp[4] * by2;
      bx2 = bx1; bx1 = a; by2 = by1; by1 = b;
      const step = (i / stepFrames) | 0;
      if (step < stepCount) steps[step] += b * b;
    }
  }
  for (let i = 0; i < stepCount; i++) steps[i] /= stepFrames;
  const blocks = [];
  for (let start = 0; start + BLOCK_STEPS <= stepCount; start++) {
    let z = 0;
    for (let j = start; j < start + BLOCK_STEPS; j++) z += steps[j];
    blocks.push(z / BLOCK_STEPS);
  }
  const audible = blocks.filter((z) => loudness(z) > ABSOLUTE_GATE);
  if (!audible.length) return { peak, loudness: null };
  const gate = loudness(mean(audible)) - RELATIVE_GATE;
  const gated = audible.filter((z) => loudness(z) > gate);
  return { peak, loudness: loudness(mean(gated)) };
}
