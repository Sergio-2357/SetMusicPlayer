// Runs spec/testcases/timer.json and search.json against the page's JS ports
// (web/js), and checks the volume gains and the loudness meter (SEMANTICS §13, §14).
// Prints one JSON line: {"failures": [...], "count": n}. Started by test_web_spec.py.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { SleepTimer } from "../web/js/timer.js";
import { matches, normalize, queryWords } from "../web/js/search.js";
import { measureLevels } from "../web/js/levels.js";
import { appGain, normalizationGain } from "../web/js/volume.js";

const spec = (name) =>
  JSON.parse(readFileSync(fileURLToPath(new URL(`../../spec/testcases/${name}`, import.meta.url)), "utf8"));

const failures = [];
let count = 0;
const check = (ok, what) => {
  count += 1;
  if (!ok) failures.push(what);
};
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

for (const c of spec("timer.json").cases) {
  const timer = new SleepTimer();
  for (const ev of c.events) {
    const now = ev.at;
    let effects;
    if (ev.event === "set") effects = timer.set(ev.minutes, now, ev.playing);
    else if (ev.event === "cancel") effects = timer.cancel(now);
    else if (ev.event === "playing") effects = timer.onPlaying(now);
    else if (ev.event === "paused") effects = timer.onPaused(now);
    else effects = timer.tick(now);
    const exp = ev.expect;
    const got = {
      state: timer.state,
      remainingMs: timer.remainingMs(now),
      volume: timer.volume(now),
      effects,
    };
    const ok =
      got.state === exp.state &&
      got.remainingMs === exp.remainingMs &&
      Math.abs(got.volume - exp.volume) < 1e-6 &&
      same(got.effects, exp.effects);
    check(ok, `timer "${c.name}" at ${now} ${ev.event}: got ${JSON.stringify(got)}`);
  }
}

const search = spec("search.json");
for (const c of search.normalize) {
  const got = normalize(c.input);
  check(got === c.expected, `normalize ${JSON.stringify(c.input)}: got ${JSON.stringify(got)}`);
}
for (const c of search.matches) {
  const got = matches(queryWords(c.query), normalize(c.text));
  check(got === c.expected, `matches ${JSON.stringify(c.query)} in ${JSON.stringify(c.text)}: got ${got}`);
}

// --- app volume and normalization (SEMANTICS §13, §14) ---------------------------------------
const near = (a, b, eps = 1e-9) => Math.abs(a - b) <= eps;
check(appGain(0) === 0 && appGain(50) === 0.25 && appGain(100) === 1, "app gain is squared up to 100%");
check(near(appGain(150), 1.5) && appGain(200) === 2 && appGain(250) === 2, "app gain is linear above 100%");
check(normalizationGain("off", { peak: 0.1, loudness: -30 }) === 1, "normalization off");
check(near(normalizationGain("loudness", { peak: 0.1, loudness: -20 }), 10 ** (6 / 20)), "same loudness: −20 → −14 LUFS");
check(near(normalizationGain("loudness", { peak: 0.9, loudness: -20 }), 1 / 0.9), "same loudness stops at the peak");
check(near(normalizationGain("loudness", { peak: 0.01, loudness: -50 }), 10 ** (12 / 20)), "at most +12 dB");
check(near(normalizationGain("loudness", { peak: 1, loudness: -8 }), 10 ** (-6 / 20)), "loud songs are turned down");
check(normalizationGain("loudness", { peak: 0.5, loudness: null }) === 1, "no loudness (silence): 1");
check(near(normalizationGain("peak", { peak: 0.5, loudness: -20 }), 2), "same peak: 1/peak");
check(normalizationGain("peak", { peak: 0 }) === 1 && normalizationGain("loudness", null) === 1, "unmeasured or silent: 1");

// EBU R128 reference: a 997 Hz stereo sine at −23 dBFS measures −23 LUFS (Android: LevelMeterTest).
for (const rate of [44100, 48000]) {
  const amplitude = 10 ** (-23 / 20);
  const x = new Float32Array(rate * 20);
  for (let n = 0; n < x.length; n++) x[n] = amplitude * Math.sin((2 * Math.PI * 997 * n) / rate);
  const levels = measureLevels([x, x], rate);
  check(Math.abs(levels.loudness + 23) <= 0.1, `sine at ${rate} Hz measures ${levels.loudness} LUFS`);
  check(Math.abs(levels.peak - amplitude) <= 1e-3, `sine peak at ${rate} Hz: ${levels.peak}`);
}
const silence = measureLevels([new Float32Array(48000 * 5), new Float32Array(48000 * 5)], 48000);
check(silence.loudness === null && silence.peak === 0, "silence has no loudness and peak 0");

console.log(JSON.stringify({ failures, count }));
