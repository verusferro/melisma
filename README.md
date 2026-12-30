# Melisma, with lyrics from your own files

A fork of [Melisma](https://github.com/MelismaApp/melisma), the Android app that shows synced lyrics
for whatever your phone is playing. This one also reads the lyrics you already have, and changes the
Android Auto screen. For everything else the app does, see the
[original README](https://github.com/MelismaApp/melisma#readme).

![Lyrics from a music file on the Android Auto screen, beside Google Maps](docs/fork/car.png)

| The buttons, shown on touch | On the phone |
|---|---|
| <img src="docs/fork/car-buttons.png" width="560" alt="The car screen with previous, pause, next, translation and two sync buttons"> | <img src="docs/fork/phone.png" width="220" alt="The same song on the phone, with a long artist line scrolling"> |

<sub>The song, its cover and its words were made up for these pictures.</sub>

## What this fork adds

**Lyrics from your own files**

- Synced lyrics embedded in FLAC (`LYRICS`) and MP3 (`USLT`) tags.
- A `.lrc` file beside the song with the same name: `Song.flac` and `Song.lrc`.
- Both work offline, with any music player that shows what it is playing to Android, and are used
  unless an online source has word-by-word lyrics. A source you choose for a song still wins.

**Android Auto**

- Lyrics use the full width under the song card when the screen is shared with a map.
- Buttons to turn translation on or off, and to move the lyrics 0.1 s earlier or later. That offset
  is kept for the car only.
- On screens too small to show the app beside a map, the current line and the next appear in the music
  card on Android Auto's home screen. Swipe that card to get to them.
- The song card stays short, so long titles and artist lists do not cover the lyrics.

**On the phone**

- Artist names that do not fit scroll, as titles already did.

## Turning it on

1. Give the app notification access when it asks. That is how it sees what is playing.
2. For embedded lyrics: *Settings → This track → Use lyrics embedded in your music files*.
3. For `.lrc` files: *Settings → This track → Use .lrc files beside your songs*, then pick your music
   folder.

Files are read on the phone and never uploaded. Lyrics without timestamps are skipped. Songs are
matched by title, artist and length, so the tags need to agree with what your player shows.

## Building it

There are no releases here yet. With the Android SDK (platform 36) and a JDK 17 or newer:

```bash
./gradlew :app:assembleDebug
```

The APK works on the phone as it is. **A real car only shows the app if it was installed from Google
Play**, for example through an internal test. The Desktop Head Unit has no such check. More in
[docs/ANDROID-AUTO.md](docs/ANDROID-AUTO.md).

The app's own update check still points at the original's releases, which do not have these changes.

## Credits and licence

Built on [Melisma](https://github.com/MelismaApp/melisma), itself an unofficial port of
[Spicy Lyrics](https://github.com/Spikerko/spicy-lyrics). This is a modified version, changed in
December 2026, and is not affiliated with either. [NOTICE.md](NOTICE.md) says what came from where.

[AGPL-3.0](LICENSE), like both of them.
