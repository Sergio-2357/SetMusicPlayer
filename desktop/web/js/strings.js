// The page's texts, the same wording as the phone (android/.../res/values/strings.xml).

export const S = {
  tabPlaylists: "Playlists",
  tabAllSongs: "All songs",
  tabNew: "New",
  search: "Search",
  back: "Back",
  more: "More options",
  cancel: "Cancel",
  create: "Create",
  save: "Save",
  delete: "Delete",
  ok: "OK",
  noResults: "Nothing matches your search.",
  newPlaylist: "New playlist",
  playlistNameHint: "Playlist name",
  rename: "Rename",
  renamePlaylist: "Rename playlist",
  songCount: (n) => (n === 1 ? "1 song" : `${n} songs`),
  playlistBroken: "Can't be calculated",
  emptyPlaylists: "No playlists yet. Click + to create one.",
  deletePlaylistTitle: "Delete playlist?",
  deletePlaylistMessage: (name) => `Delete "${name}"? The songs stay in your library.`,
  inUseTitle: (name) => `Can't delete "${name}"`,
  inUseMessage: (names) => `These playlists are built from it: ${names}. Change or delete them first.`,
  addSongs: "Add songs",
  removeFromPlaylist: "Remove from playlist",
  emptyPlaylist: 'This playlist is empty. Click "Add songs".',
  emptyDynamic: "No songs match this playlist's sets.",
  playlistGone: "This playlist was deleted.",
  addToPlaylist: "Add to playlist…",
  addToLibrary: "Add to All songs",
  deleteFromLibrary: "Delete from library…",
  deleteSongTitle: "Delete from library?",
  deleteSongMessage: (title) =>
    `Delete "${title}" from your library? It will be removed from all playlists on all devices. Files you put in the music folder yourself are kept.`,
  emptyAllSongs: "No songs yet. Add some from the New tab, or drop audio files here.",
  emptyNew: "No new audio files in the music folder.",
  newLabel: "new",
  addedToLibrary: (title) => `Added "${title}" to All songs`,
  addedToPlaylist: (name) => `Added to "${name}"`,
  folderTitle: "Can't open the music folder",
  folderMessage: (path) => `${path} can't be reached. Check that the drive is connected, or choose another folder in Settings.`,
  openSettings: "Open settings",
  scanProgress: (done, total) => `Checking new files… ${done} / ${total}`,
  pickSongsTitle: "Add songs",
  pickPlaylistTitle: "Add to playlist",
  addCount: (n) => `Add (${n})`,
  noStaticPlaylists: "No playlists yet.",
  play: "Play",
  pause: "Pause",
  next: "Next",
  previous: "Previous",
  nowPlaying: "Now playing",
  modes: { in_order: "In order", shuffle: "Shuffle", repeat_one: "Repeat one" },
  nothingToPlay: "None of these songs is on this PC yet.",
  sleepTimer: "Sleep timer",
  stopsIn: (t) => `Stops in ${t}`,
  stopsInPaused: (t) => `Stops in ${t} (paused)`,
  minutes: "Minutes",
  timerStart: "Start",
  timerCancel: "Cancel timer",
  timerChange: "Change",
  timerClose: "Close",
  timerExplanation: "Music fades out and stops after this many minutes of playing. The countdown waits while music is paused.",
  timerPreset: (n) => `${n} min`,
  kindStatic: "Normal playlist",
  kindDynamic: "Dynamic playlist (made from other playlists)",
  newDynamic: "New dynamic playlist",
  editDynamic: "Edit dynamic playlist",
  editSets: "Edit sets",
  materializeMenu: "Make normal playlist",
  materializeTitle: "Make it a normal playlist?",
  materializeMessage: (name) =>
    `"${name}" will keep the songs it has now, and you can add, remove and reorder them. Changes to the playlists it was built from will no longer affect it. This can't be undone.`,
  materializeConfirm: "Make normal",
  materializeInUseTitle: (name) => `Can't change "${name}"`,
  playCombination: "Play a combination",
  playCombinationMenu: "Play a combination (not saved)",
  combine: "Combine",
  ops: {
    union: "Union",
    intersection: "Intersection",
    difference: "Difference",
    symmetric_difference: "Symmetric difference",
  },
  opsHelp: {
    union: "Songs in any of the playlists.",
    intersection: "Only songs that are in all of the playlists.",
    difference: "Songs of the first playlist that are in none of the others.",
    symmetric_difference: "Songs in one playlist but not both (with more playlists: in an odd number of them).",
  },
  operands: "Playlists",
  addPlaylist: "Add playlist",
  remove: "Remove",
  operandKeep: "Songs come from this one",
  operandRemove: "Its songs are taken out",
  pickOperandTitle: "Use playlist",
  deletedPlaylist: "(deleted playlist)",
  formula: (op, names) => `${op} of ${names}`,
  emptyOperands: "Add at least two playlists.",
  brokenDetail:
    "This playlist can't be calculated: a playlist it uses was deleted, or playlists use each other in a loop. Click ⋮ → Edit sets.",
  errBlankName: "The name can't be empty.",
  errNotFound: "That playlist no longer exists.",
  errTooFewArgs: "Pick at least two playlists.",
  errCycle: (name) => `"${name}" is already built from this playlist, so it can't be used here.`,
  errUnknownRef: "A playlist you picked was deleted.",
  errGeneric: (code) => `Couldn't do that (${code}).`,
  settings: "Settings",
  syncTitle: "Google Drive sync",
  syncDetail: "Keep songs and playlists the same on your phone and PC. Turning it on asks you to sign in with Google.",
  syncSigningIn: "Signing in… Finish in the browser tab that opened.",
  syncRunning: "Syncing…",
  syncIdle: "Synced",
  syncNever: "Signed in. First sync pending.",
  syncLast: (t) => `Last sync: ${t}`,
  syncFailed: "Sync failed, will retry",
  syncNeedsSignIn: "Sign in again",
  syncNeedsSignInDetail: "Google needs you to confirm access to Drive.",
  syncNeedsUpdate: "Update SetMusicPlayer on this device to keep syncing",
  syncSignIn: "Sign in with Google",
  syncNow: "Sync now",
  syncTurnOff: "Turn off sync",
  syncTurnOffConfirm: "Stop syncing on this PC and sign out? Your songs, playlists and files on this PC and in Drive stay.",
  syncSignInFailed: "Google sign-in failed",
  syncExplanation:
    "Your songs and playlists are kept in a folder named SetMusicPlayer in your Google Drive. Syncing runs in the background while SetMusicPlayer runs on this PC, and works offline: changes are sent the next time there is a connection.",
  appVolume: "App volume",
  percent: (n) => `${n}%`,
  volumeSliderTitle: "Volume slider",
  volumeSliderDetail:
    "Shows a volume slider on the player screen that works on top of the computer's volume, for fine control at low volume. While off, the app plays at full volume.",
  volumeBoostTitle: "Volume up to 200%",
  volumeBoostDetail:
    "Lets the app volume slider on the player screen go up to 200% for quiet songs. Above 100% the sound may distort and use a little more battery.",
  playlistOrderTitle: "Playlist order",
  playlistOrderValue: (k) =>
    k === 1 ? "Divide by the number of songs (average per song)"
      : k === 2 ? "Divide by the square root of the number of songs"
        : k === 3 ? "Divide by the cube root of the number of songs"
          : `Divide by the ${k}th root of the number of songs`,
  playlistOrderDetail:
    "Playlists are sorted by their songs' listens. Their total is divided by this root of the playlist's number of songs: 1 favors small playlists; the higher it goes (up to 5), the closer to the plain total, so big playlists move up.",
  normalizationTitle: "Volume normalization",
  normalizationDetail:
    "Plays every song at the same volume. Same loudness makes songs sound equally loud; same peak raises each song's loudest moment to the maximum (most songs barely change). Each song is read once, the first time it plays, so it may take a moment to start.",
  normalizations: { off: "Off", loudness: "Same loudness", peak: "Same peak" },
  ytLabel: "YouTube link",
  ytHint: "Paste a YouTube link",
  ytDownload: "Download",
  ytDownloading: "Downloading…",
  ytChecking: "Checking the file…",
  ytQuality: (codec, kbps) => [codec?.startsWith("mp4a") ? "AAC" : codec, kbps ? `${kbps} kbps` : ""].filter(Boolean).join(" · "),
  ytReview: "Playing now. Is it the song you wanted?",
  ytOk: "OK",
  ytDelete: "Delete",
  ytDeleted: "Download deleted",
  ytDuplicateTitle: "Already here",
  ytDuplicate: (title, artist, where) =>
    `This is the same audio as "${title}"${artist ? ` by ${artist}` : ""}, already ${where === "library" ? "in your library" : "in New"}. It wasn't stored twice.`,
  ytPlayIt: "Play it",
  ytFailed: "Download failed",
  musicFolder: "Music folder",
  musicFolderDetail: "Only audio in this folder (and its subfolders) counts. Files you drop on this page are copied here.",
  musicFolderSaved: "Music folder changed",
  dropHint: "Drop audio files to add them to your library",
  uploading: (n) => `Adding ${n === 1 ? "1 file" : `${n} files`}…`,
  uploaded: (added, already, skipped) =>
    [
      added ? `Added ${added === 1 ? "1 song" : `${added} songs`}` : "",
      already ? `${already} already in your library` : "",
      skipped ? `${skipped} not audio` : "",
    ].filter(Boolean).join(" · ") || "Nothing added",
  uploadFailed: "Couldn't add the files.",
  connectionLost: "SetMusicPlayer isn't running on this PC.",
};

/** Text for a failed command (SEMANTICS §6 errors). */
export function commandError(data, nameOf) {
  const code = data?.error ?? "unknown";
  const d = data?.detail ?? {};
  if (code === "blank_name") return S.errBlankName;
  if (code === "not_found") return S.errNotFound;
  if (code === "invalid_expression") {
    if (d.reason === "too_few_args") return S.errTooFewArgs;
    if (d.reason === "cycle") return S.errCycle(nameOf(d.ref));
    if (d.reason === "unknown_ref" || d.reason === "self_ref") return S.errUnknownRef;
  }
  return S.errGeneric(code);
}

/** "m:ss" or "h:mm:ss". */
export function duration(ms) {
  const total = Math.max(0, Math.round(ms / 1000));
  const h = Math.floor(total / 3600), m = Math.floor((total % 3600) / 60), s = total % 60;
  const ss = String(s).padStart(2, "0");
  return h ? `${h}:${String(m).padStart(2, "0")}:${ss}` : `${m}:${ss}`;
}

/** "just now", "5 minutes ago", … */
export function ago(ms, now = Date.now()) {
  const min = Math.floor((now - ms) / 60000);
  if (min < 1) return "just now";
  if (min < 60) return min === 1 ? "1 minute ago" : `${min} minutes ago`;
  const h = Math.floor(min / 60);
  if (h < 24) return h === 1 ? "1 hour ago" : `${h} hours ago`;
  return new Date(ms).toLocaleString();
}
