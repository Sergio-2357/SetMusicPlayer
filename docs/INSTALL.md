# Installing SetMusicPlayer

## Android (phone)

The ready-to-install app is [`dist/SetMusicPlayer.apk`](../dist/SetMusicPlayer.apk)
(version 0.5.1, about 5 MB, Android 10 or newer).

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

**Not ready yet.** The PC version (a small local server with a web page that
looks like the phone app, started from the Windows Startup folder) is
milestone 6. So far only its shared logic exists in `desktop/`, which has
nothing to open or click.

What you can prepare already: install **Python 3.11 or newer** from
python.org, ticking **Add python.exe to PATH**. The PC version will need nothing
else. Step-by-step setup instructions will be added here with milestone 7.

To check that the shared logic runs on your PC (developers only):

```
cd desktop
pip install pytest
python -m pytest
```
