// Counting listens (SEMANTICS §15): a song counts once it has actually played
// for half its length, or 4 minutes, whichever is shorter; at most once per
// pass. Pure: the player tells it when playback runs and when a pass ends.

export const MAX_LISTEN_MS = 240000;

/** How long a song must play to count (4 min if its length is unknown). @param {number} durationMs */
export const listenThresholdMs = (durationMs) =>
  durationMs > 0 ? Math.min(durationMs / 2, MAX_LISTEN_MS) : MAX_LISTEN_MS;

export class ListenCounter {
  /** @param {(songId: string) => void} onListen */
  constructor(onListen) {
    this.onListen = onListen;
    this.song = null;
    this.thresholdMs = MAX_LISTEN_MS;
    this.playedMs = 0;
    /** When the current run of playing started (monotonic ms), or null. */
    this.since = null;
    this.counted = false;
  }

  /** A new pass of `song` (the previous one ends). @param {string} song @param {number} durationMs @param {number} t */
  begin(song, durationMs, t) {
    this.end(t);
    this.song = song;
    this.thresholdMs = listenThresholdMs(durationMs);
  }

  /** Playback runs from `t`. */
  playing(t) {
    if (this.song !== null && this.since === null) this.since = t;
  }

  /** Playback paused (or stalled) at `t`: the time so far counts, and is checked. */
  paused(t) {
    if (this.since !== null) {
      this.playedMs += t - this.since;
      this.since = null;
    }
    if (this.song !== null && !this.counted && this.playedMs >= this.thresholdMs) {
      this.counted = true;
      this.onListen(this.song);
    }
  }

  /** The pass ends at `t` (another song, a restart, a loop, or playback stopped). */
  end(t) {
    this.paused(t);
    this.song = null;
    this.playedMs = 0;
    this.since = null;
    this.counted = false;
  }
}
