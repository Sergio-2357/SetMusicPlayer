# UI design (phone and PC)

The phone app and the PC page **look and behave the same**. One design source
keeps them in step:

- [`design/tokens.json`](../design/tokens.json) holds colors, text sizes,
  spacing, corner radii, sizes and icons.
- `python3 design/generate.py` turns it into Android resources
  (`values/tokens.xml`, `drawable/ic_*.xml`) and web files
  (`desktop/web/generated/tokens.css`, `icons.js`).
- A test fails if the generated files are out of date.

Units: Android `dp`/`sp` = CSS `px`.

## 1. Look

- **Dark theme only.** It's easier on the eyes at night, when the sleep timer is used.
- **Font:** system sans-serif (Roboto on Android; `system-ui` → Segoe UI on Windows).
- **Accent** (mint) marks the active tab, primary buttons, selection checkmarks
  and the playing song.
- **Lists are the main element:** full-width rows of 64, an icon or 40 × 40
  tile on the left, two lines of text, and one trailing action.
- **Covers:** a song's tile shows the cover embedded in its file (rounded
  corners, cropped to a square), else the `song` icon. The same goes for the mini
  player's tile and the large 220 × 220 artwork on *Now playing*.

## 2. Layout (same on both)

```
┌──────────────────────────────┐
│ Title               [⋮]      │  toolbar 56 (detail screens: [←] Title [⋮])
│ ( 🔍 Search…            )    │  search field 44, pill
├──────────────────────────────┤
│ ▢  Song title                │
│    Artist · 3:25        [+]  │  rows 64
│ …                            │
│                        (＋)  │  FAB 56 where a screen creates something
├──────────────────────────────┤
│ ▢ Song · Artist      ⏸  ⏭  │  mini player 64, while a song is loaded
├──────────────────────────────┤
│ Playlists │ All songs │ New  │  bottom navigation 64, icon + label
└──────────────────────────────┘
```

- **PC:** the same column, centered, at most 760 wide, with the bottom
  navigation inside it. Nothing moves to a sidebar, so the PC page looks like the phone.
- **Dialogs and pickers:** bottom sheets on the phone, centered modal cards with the
  same content on the PC.

## 3. Screens

| Screen | Content | Row action | Other actions |
|---|---|---|---|
| **Playlists** (tab) | Visible playlists, most listened first (recent listens weigh more, and a playlist's total is divided by the square root of its number of songs; SEMANTICS §15), then by name. Icon: `playlist` for normal, `set` for dynamic, `warning` tint if broken. Second line: "N songs". | tap → playlist | Toolbar `⋮`: *Play a combination (not saved)* (the set editor without a name field; its button is *Play*: the combination becomes the play queue and nothing is saved), Settings. FAB: asks *Normal playlist* (name dialog) or *Dynamic playlist* (editor); row `⋮`: Rename, Delete, and for dynamic ones *Edit sets* and *Make normal playlist* (asks first; refused, like Delete, while other dynamic playlists are built from it) |
| **All songs** (tab) | Marked songs, newest first. Second line: "Artist · m:ss". | tap → plays All songs from it; `⋮`: Add to playlist…, Delete from library… | Button "Play" |
| **New** (tab) | Unmarked audio files found on the device (PC: in the watched folder), newest first. | tap → plays it (and the other New files) to try it; `+`: Add to playlist… (marks it); `✓`: add to All songs only | Permission card if access to music isn't granted yet; scan progress line while fingerprinting |
| **Playlist** (detail) | Songs in playlist order; drag handle on the right (normal playlists, not while searching). Dynamic playlists show their formula above the list (*"Difference of All songs, Road trip"*), or, if broken, why, in the warning color. | tap → plays the playlist from it; `⋮`: Remove from playlist (normal only) | Toolbar `⋮`: Rename, Delete (and *Edit sets*); buttons "Play", "Add songs" (normal only) |
| **Dynamic playlist editor** (opens on top) | Name field; one chip per operation (Union · Intersection · Difference · Symmetric difference) with a one-line explanation; the list of playlists it combines. For Difference, the first row reads "Songs come from this one" and the others "Its songs are taken out". | `✕` removes a playlist; drag handle reorders | "Add playlist" opens the operand picker; "Save" (needs a name and at least 2 playlists) |
| **Operand picker** (sheet) | *All songs* and the playlists; leaves out the one being edited, ones already added, and ones that would make a loop; search | tap → adds it | — |
| **Now playing** (opens from the mini player) | Song title and artist, progress bar (drag to seek), previous / play-pause / next, play mode (In order · Shuffle · Repeat one), app volume slider (`volume` icon, value as "80%"; only with the *Volume slider* setting on), sleep timer button | — | Back closes it |
| **Settings** (opens on top, from the Playlists tab's toolbar `⋮`) | First setting: **Google Drive sync** switch, off by default. While on: status (*Signing in…* · *Syncing…* · *Synced* with "Last sync: 5 minutes ago" · *Sync failed, will retry* with Drive's answer · *Sign in again*). A short explanation of where data goes | tap the row or switch | Switch on → Google sign-in (goes back off if it fails); off → asks first, then signs out (keeps everything on the phone and in Drive). "Sync now", or "Sign in with Google" when Google asks again. Then the volume settings: **Volume slider** switch (off by default; shows the player's app volume slider); **Volume up to 200%** switch (only while the slider is on; off by default, with a line saying above 100% the sound may distort and use a little more battery); **Volume normalization**, showing its value (*Off* · *Same loudness* · *Same peak*) in the accent color, tap → a single-choice dialog. Then **Playlist order**: a slider from 1 to 5 in steps of 0.5 (default 2), the $k$ of SEMANTICS §15, with its meaning in the accent color (*Divide by the number of songs* · *…the square root…* · *…the cube root…* · *…the kth root…*) and a line saying 1 favors small playlists and the higher it goes, the closer to the plain total |
| **Song picker** (sheet) | All songs, then New files (with a "new" label); songs already in the playlist are left out; search | tap toggles a checkmark | "Add (N)" button |
| **Playlist picker** (sheet) | Normal playlists; search | tap → adds the song to that playlist | "New playlist" row at the top |

**Confirmations:**
- **"Delete from library"** always asks first: *"Delete "<title>" from your
  library? It will be removed from all playlists on all devices. The file on this
  phone is kept."*
- **Delete playlist:** asks first. If dynamic playlists use the playlist, it
  says which ones instead and deletes nothing.

**Sleep timer:** with no timer, the button opens a dialog with presets
(15/30/45/60/90 min) and a minutes field, set to the last value used. While a timer runs, the button
reads "Stops in 12:34" (accent), or "… (paused)" while music is paused. Tapping it
offers *Cancel timer* or *Change*.

**App volume** (SEMANTICS §13): with the *Volume slider* setting on, a slider
from 0 to 100% (200% with the boost setting on) between the play modes and the
sleep timer. It changes the
volume live while dragged and is saved when released.

**Previous** restarts the song if more than 5 s of it has played, otherwise goes to the previous song.

**The playing song** is shown in the accent color in every list.

**Search** filters the current list as you type, ignoring accents and capital
letters. Every list screen and picker has one.

**Empty states:** one centered line of secondary text, e.g. *"No playlists yet. Tap + to create one."*

## 4. Screenshots

`ScreensTest` (Robolectric, no emulator needed) walks through the phone screens and
saves screenshots to `android/app/build/outputs/roborazzi/`. A selection is kept
in [`docs/screenshots/android/`](screenshots/android) to compare with the PC page.

| File | Shows |
|---|---|
| `02_new_permission` · `03_new_songs` · `04_playlist_picker` | *New* tab: permission prompt, candidates, adding a song to playlists |
| `06_all_songs` · `09_all_songs_search` · `08_delete_confirmation` | *All songs*, its search, removing a song (asks first) |
| `10_playlists` · `10b_new_playlist_kind` · `15_playlist_menu` | *Playlists* tab, the FAB's kind choice, a row's `⋮` menu |
| `13_song_picker` · `14_playlist_detail_filled` · `16_playing_in_playlist` | adding songs, a playlist, the playing song highlighted + mini player |
| `17_now_playing` · `18_timer_dialog` · `19_timer_running` | player screen, play modes, sleep timer |
| `20_dynamic_editor` · `21_playlists_with_dynamic` · `22_dynamic_detail` · `23_delete_in_use` | dynamic playlists |
| `24_settings_sync_off` | Settings: Google Drive sync and the volume settings |
| `25_make_normal_confirm` | turning a dynamic playlist into a normal one |
| `26_play_combination` | the set editor in play-only mode (temporary playlist) |
| `27_widget` | the home-screen widget (`WidgetTest`) |
| `28_normalization_choice` | the volume normalization choice in Settings |

## 5. Home-screen widget (Android only)

A 4 × 2 widget (resizable) on the app's dark card: the cover (or the `song`
icon), title and artist of the song **playing or played last**, and a row with
previous / play-pause (accent circle) / next. Without anything played yet it
reads *Nothing played yet*. Tapping the song opens the app.

- The buttons work like the notification's. **Play with nothing loaded** (the
  app was closed since) resumes the song played last, from where it stopped, in
  the playlist (or unsaved combination) it was playing from.
- What it needs is kept in `settings.json` → `lastPlayed` (FORMAT §7), saved on
  every song change and pause.
