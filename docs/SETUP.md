# Setting up Google Drive sync

Sync needs a free Google Cloud project that tells Google "this app may use
my Drive". You do this once, with the Google account whose Drive will hold the
music. It takes about 10 minutes and costs nothing.

The app only gets the `drive.file` permission: it can see **only the files it
created itself** (the `SetMusicPlayer` folder), nothing else in your Drive.

## 1. Create the project

1. Go to <https://console.cloud.google.com/> and sign in with the account for
   the music.
2. Accept the terms if asked, then open the project picker at the top and
   choose **New project**. Name it `SetMusicPlayer` and create it. Make sure it
   is selected afterwards.

## 2. Turn on the Drive API

1. In the search bar, type **Google Drive API** and open it.
2. Click **Enable**.

## 3. Describe the app (consent screen)

1. Search for **Google Auth Platform** (older name: *OAuth consent screen*)
   and click **Get started**.
2. App name: `SetMusicPlayer`. User support email: your email.
3. Audience: **External**.
4. Contact email: your email. Accept the policy and click **Create**.
5. Open **Audience** and click **Publish app** so the status reads
   **In production**. Otherwise Google signs the app out every 7 days.
   Because the app only asks for `drive.file`, Google does not need to review
   it.

## 4. Register the Android app

1. Open **Clients** and click **Create client**.
2. Application type: **Android**.
3. Package name: `app.setmusicplayer`
4. SHA-1 certificate fingerprint:

   ```
   57:0C:36:9C:3E:A2:59:2E:37:0E:69:33:82:21:32:AE:08:5E:62:19
   ```

   This is the fingerprint of the key every SetMusicPlayer build is signed
   with (`android/app/signing/personal.jks`), so it never changes.
5. Click **Create**. Nothing needs to be copied into the app: Google recognises
   it by package name and fingerprint.

The PC version will need a second client of type **Desktop app** in the same
project; its instructions come with milestone 6.

## 5. Sign in on the phone

1. Install the latest APK ([`INSTALL.md`](INSTALL.md)).
2. In the app: **Playlists** tab → **⋮** → **Settings** → turn on
   **Google Drive sync**.
3. Choose the account from step 1 and allow access to Drive.

The first sync uploads every song in *All songs* to the `SetMusicPlayer` folder
in your Drive, one at a time, over Wi-Fi or mobile data. With a large library
this takes many syncs; it continues on its own in the background (Android
runs each background sync for up to about 10 minutes). Keep the app's battery
setting on **No restrictions** (INSTALL.md) so HyperOS lets it run.

If Drive already holds a library from another device, the two are merged.
Nothing is deleted: when both sides have a playlist with the same name, both
get a number (*Gym 1*, *Gym 2*); the same for two different songs with the same
title and artist. Rename them afterwards as you like (spec/SEMANTICS.md §12).

Turning the switch off signs out on this phone; everything on the phone and in
Drive stays.

## Troubleshooting

| What you see | Why, and what to do |
|---|---|
| "Google sign-in failed" right away | The Android client (step 4) is missing, or its package name or SHA-1 has a typo. It can take a few minutes after creating it. |
| The sign-in screen says the app is not verified or blocked | The account you chose is not the one that owns the project, or the app is still in *Testing*: publish it (step 3.5). |
| "Sign in again" after a week | The project is still in *Testing*: publish it (step 3.5), then sign in again. |
| "Sync failed, will retry" | Usually no connection; it retries on its own. The message under it shows Drive's answer. |
