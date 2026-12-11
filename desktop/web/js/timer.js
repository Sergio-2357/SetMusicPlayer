// Sleep timer (SEMANTICS §8), a direct port of core/timer.py. Pure: the caller
// passes the time and carries out the returned effects.

export const FADE_MS = 2500;
export const IDLE = "idle", RUNNING = "running", FROZEN = "frozen", FADING = "fading";
export const START_FADE = "start_fade", PAUSE = "pause", RESTORE_VOLUME = "restore_volume";

export class SleepTimer {
  constructor() {
    this.state = IDLE;
    this.remaining = 0;
    this.since = 0;
    this.fadeStarted = 0;
  }

  /** @returns {string[]} effects */
  set(minutes, now, playing) {
    if (minutes < 1) throw new RangeError("minutes must be >= 1");
    const effects = this.state === FADING ? [RESTORE_VOLUME] : [];
    this.remaining = minutes * 60000;
    if (playing) {
      this.state = RUNNING;
      this.since = now;
    } else {
      this.state = FROZEN;
    }
    return effects;
  }

  cancel(now) {
    const effects = this.state === FADING ? [RESTORE_VOLUME] : [];
    this.state = IDLE;
    return effects;
  }

  onPlaying(now) {
    if (this.state === FROZEN) {
      this.state = RUNNING;
      this.since = now;
    } else if (this.state === FADING) {
      this.state = IDLE;
      return [RESTORE_VOLUME];
    }
    return [];
  }

  onPaused(now) {
    if (this.state === RUNNING) {
      this.remaining = Math.max(0, this.remaining - (now - this.since));
      this.state = FROZEN;
    } else if (this.state === FADING) {
      this.state = IDLE;
      return [RESTORE_VOLUME];
    }
    return [];
  }

  tick(now) {
    if (this.state === RUNNING && now >= this.since + this.remaining) {
      this.state = FADING;
      this.fadeStarted = now;
      return [START_FADE];
    }
    if (this.state === FADING && now >= this.fadeStarted + FADE_MS) {
      this.state = IDLE;
      return [PAUSE, RESTORE_VOLUME];
    }
    return [];
  }

  /** @returns {number|null} */
  remainingMs(now) {
    if (this.state === RUNNING) return Math.max(0, this.remaining - (now - this.since));
    if (this.state === FROZEN) return this.remaining;
    if (this.state === FADING) return 0;
    return null;
  }

  volume(now) {
    if (this.state !== FADING) return 1;
    return Math.max(0, Math.min(1, 1 - (now - this.fadeStarted) / FADE_MS));
  }

  /** When `tick` must next be called. @returns {number|null} */
  nextDeadline() {
    if (this.state === RUNNING) return this.since + this.remaining;
    if (this.state === FADING) return this.fadeStarted + FADE_MS;
    return null;
  }
}
