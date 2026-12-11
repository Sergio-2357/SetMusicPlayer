# Installing SetMusicPlayer

## Android (phone)

The ready-to-install app is [`dist/SetMusicPlayer.apk`](../dist/SetMusicPlayer.apk)
(version 0.12.1, about 5 MB, Android 10 or newer).

### 1. Download the APK on the phone

The repository is private, so the phone's browser needs to be signed in to GitHub.

1. On the phone, open the repository on github.com, switch to the branch that
   holds the build, and open the `dist` folder.
2. Tap `SetMusicPlayer.apk`, then **Download** (or **View raw**).

Alternatively, download it on the PC and copy it to the phone with a USB cable.

### 2. Install it

1. Open the downloaded file (from the browser's downloads or the *File Manager* app).
2. Android asks to allow installing apps from that source: tap **Settings**, turn
   on **Allow from this source**, go back, and tap **Install**.
3. HyperOS may scan the app first and warn that it is unknown. That is expected
   for an app that is not from the store: choose **Install anyway**.

### 3. First start

- Allow **Music and audio** access, or the *New* tab stays empty.
- Allow **Notifications**: the playback controls live in a notification.

### 4. Keep HyperOS from stopping playback

Xiaomi's battery saver can stop background apps, which cuts music and the sleep
timer. Long-press the app icon → **App info**, then:

- **Battery saver** → **No restrictions**.
- **Autostart** → on.

### 5. Google Drive sync (optional)

To keep songs and playlists in sync between devices, follow
[`SETUP.md`](SETUP.md) once, then turn it on in the app: **Playlists** tab →
**⋮** → **Settings** → **Google Drive sync**. Sync is off until you do.

### Updating

Install the newer APK over the old one; your library and playlists are kept.
Every build is signed with the same key (`android/app/signing/personal.jks`),
so updates always install. That key is in the repository on purpose: it is only
for this personal app and must never be used to publish to a store.

### Building the APK yourself

With JDK 17+ and the Android SDK installed:

```
cd android
./gradlew :app:assembleRelease
```

The APK is written to `android/app/build/outputs/apk/release/app-release.apk`.

## Desktop (PC)

The PC version is a small program that runs in the background and shows a web
page that looks like the phone app, at <http://localhost:8765>. It only accepts
connections from this PC. There is no login.

### 1. Install Python

Install **Python 3.11 or newer** from python.org. In the installer, tick
**Add python.exe to PATH**.

### 2. Get the files

Download the repository (on github.com: **Code** → **Download ZIP**, or
`git clone`) and put it somewhere permanent, for example
`C:\Users\<you>\SetMusicPlayer`. The PC program is the `desktop` folder inside it.

### 3. Install what it needs (once)

Open a terminal (**Start** → type `cmd`), go to the `desktop` folder and run:

```
cd C:\Users\<you>\SetMusicPlayer\desktop
python -m pip install -r requirements.txt
```

### 4. Start it

```
python start_setmusicplayer.pyw --open
```

It opens the page in your browser. The program keeps running in that terminal;
closing the terminal stops it. Starting it a second time does nothing but open
the page (`--open`): only one copy ever runs.

### 5. Start it with Windows (recommended)

1. Press **Win+R**, type `shell:startup`, press Enter. A folder opens.
2. Right-click in it → **New** → **Shortcut**. As the location, enter
   `pythonw "C:\Users\<you>\SetMusicPlayer\desktop\start_setmusicplayer.pyw"`
   (with your path), and name it `SetMusicPlayer`.

`pythonw` runs it without a window. From the next sign-in on it runs in the
background; open <http://localhost:8765> whenever you want music (bookmark it).
To stop it, end **pythonw.exe** in Task Manager.

The keyboard's media keys (play/pause, next, previous) and the Windows media
controls (next to the volume) control the music while the page is open in a
tab.

### Your music folder

Only songs in the **music folder** count, including its subfolders. By default
that is `C:\Users\<you>\Music\SetMusicPlayer`, created on the first start.
Change it on the page: **Playlists** → **⋮** → **Settings** → **Music folder**.

- Songs you put in the folder yourself show up under **New** within 30 seconds.
  Add them to *All songs* or a playlist from there.
- Dropping audio files on the page, or **All songs** → **Add songs**, copies
  them into the music folder and adds them to *All songs*. A song that is
  already in the library is not stored twice.
- Deleting a song only removes it from the library. A file you put in the
  folder yourself is never deleted.

### Google Drive sync (optional)

Follow [`SETUP.md`](SETUP.md) once (step 4 has a part for the PC), then turn it
on in **Settings** → **Google Drive sync**. Sync is off until you do.

### Where things are kept

- Library, settings and the sync sign-in: `%APPDATA%\SetMusicPlayer`
  (paste it into the Explorer address bar).
- `config.json` there holds the port (8765) and the music folder.
- Log: `%APPDATA%\SetMusicPlayer\logs\app.log`. Look there if the page
  doesn't open.

### Downloading from YouTube

Paste a YouTube link in the **New** tab and click **Download**. The song
plays when it's ready, with the video's thumbnail as its cover: click **OK** to keep it in New, or **Delete** if it was
the wrong link. If you already have the same audio, it says which song it is
and keeps nothing.

YouTube changes often. If downloads stop working, update yt-dlp:

```
python -m pip install -U yt-dlp[default]
```

### Updating

Stop the program (Task Manager → **pythonw.exe**), replace the `desktop`
folder with the new one, run `python -m pip install -r requirements.txt`
again, and start it. Your library, playlists and music folder are kept.

### For developers

```
cd desktop
python -m pip install -r requirements.txt pytest ruff
python -m pytest
ruff check .
```

`tests/test_web_spec.py` also needs node to check the page's timer and search.
