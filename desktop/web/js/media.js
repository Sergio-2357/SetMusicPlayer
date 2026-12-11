// The system's media controls (Media Session API): keyboard media keys, the
// Windows media overlay and the browser's own controls show the current song
// and drive the same player as the page's buttons.

import * as player from "./player.js";
import * as store from "./store.js";

const APP_NAME = "SetMusicPlayer";

/** Starts mirroring the player into the system's media controls. */
export function start() {
  const session = navigator.mediaSession;
  if (!session) return;

  const handlers = {
    play: () => player.resume(),
    pause: () => player.pause(),
    stop: () => player.pause(),
    previoustrack: () => player.previous(),
    nexttrack: () => player.next(),
    seekto: (details) => player.seek(details.seekTime),
  };
  for (const [action, handler] of Object.entries(handlers)) {
    try {
      session.setActionHandler(action, handler);
    } catch {
      // This browser doesn't know the action: its key just does nothing.
    }
  }

  let shown = "";
  const update = () => {
    const id = player.currentSong();
    const song = id ? store.song(id) : null;
    const key = song ? `${id}\n${song.title}\n${song.artist}` : "";
    if (key !== shown) {
      shown = key;
      session.metadata = song
        ? new MediaMetadata({ title: song.title, artist: song.artist, album: APP_NAME })
        : null;
    }
    session.playbackState = !id ? "none" : player.state.playing ? "playing" : "paused";
  };
  player.subscribe(update);
  store.subscribe(update);
  update();

  player.onProgress(() => {
    const { at, length } = player.position();
    if (!session.setPositionState || !Number.isFinite(length) || length <= 0) return;
    try {
      session.setPositionState({ duration: length, position: Math.min(at, length), playbackRate: 1 });
    } catch {
      // A position the browser refuses (mid-switch); the next update fixes it.
    }
  });
}
