// Runs spec/testcases/timer.json and search.json against the page's JS ports (web/js).
// Prints one JSON line: {"failures": [...], "count": n}. Started by test_web_spec.py.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { SleepTimer } from "../web/js/timer.js";
import { matches, normalize, queryWords } from "../web/js/search.js";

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

console.log(JSON.stringify({ failures, count }));
