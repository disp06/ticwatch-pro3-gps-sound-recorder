# Wear OS Voice Recorder — TicWatch Pro 3 GPS

A lightweight, fast voice recorder for the **TicWatch Pro 3 GPS** running **Wear OS 2.26**.
Records **AAC-LC audio in an MP4 container (`.m4a`)** using the native Android encoder —
no third-party codec libraries. Includes an on-watch library/player.

UI language: **English only**.

## Highlights

- Record / pause / resume / stop, elapsed-time display.
- 5+ hours continuous recording with the screen off and app in background
  (foreground service + ongoing notification + partial wake lock).
- Audio focus aware: an incoming call or another app grabbing the microphone
  pauses the recording safely; the file is never corrupted.
- Low battery / low storage warnings with automatic stop-and-finalize before
  critical failure.
- Best-effort crash recovery of unfinished recordings (see below).
- Library: rename, delete, play/pause, seek, ±10 s skip, and **x2 playback speed**.
- Playback continues with the screen off (foreground playback service).

## Audio format

| Property  | Value                          |
|-----------|--------------------------------|
| Container | MP4 (`.m4a`)                   |
| Codec     | AAC-LC (native Android encoder)|
| Channels  | Mono                           |
| Sample rate | 32 kHz                       |
| Bitrate   | 48 kbps (default) or 64 kbps (maximum), selectable in Settings |

No MP3 output. Files are standard M4A and play anywhere (phone, PC, `ffplay`).

## Compatibility

- Target device: TicWatch Pro 3 GPS.
- OS: Wear OS 2.26 only (API 28 / Android 9 baseline).
- `minSdk 28`, `targetSdk 28`, `compileSdk 34`. Wear OS 3+ is not a target but the
  app contains nothing Wear OS 2-specific that would break on it.
- Pure SDK Views UI (no AndroidX, no Compose, no third-party dependencies) — fast
  startup and minimal CPU/battery load.

## Building

Requirements: Android Studio (or command-line Gradle), JDK 17+, Android SDK with
platform `android-34` installed.

### Android Studio

1. `File → Open` and select this repository folder.
2. Let Gradle sync (the wrapper downloads Gradle 8.7 automatically).
3. `Build → Generate Signed Bundle / APK → APK` and use the committed release keystore
   (see below), or simply `Build → Build APK(s)` for a debug build.

### Command line

```bash
./gradlew assembleRelease     # signed release APK
./gradlew testDebugUnitTest   # unit tests
./gradlew assembleDebug       # debug APK
```

Output: `app/build/outputs/apk/release/app-release.apk`.

### Signing

The release signing key is committed at `app/keystore/release.jks` so the build is
reproducible (this is a personal-project convenience — do not reuse this pattern for
an app you publish to a store):

- Keystore: `app/keystore/release.jks`
- Store password / key password: `ticwatch-recorder`
- Key alias: `release`

## Installing on the watch

Enable ADB / developer options on the watch, connect (USB or Wi-Fi ADB), then:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Grant the microphone permission on first launch.

## Storage & ADB file access

Recordings are stored in **app-specific external storage** (no broad storage
permissions, no MediaStore, no file picker):

```
/sdcard/Android/data/com.ticwatch.recorder/files/Recordings/
```

Pull all recordings to your computer:

```bash
adb pull /sdcard/Android/data/com.ticwatch.recorder/files/Recordings/
```

Pull one file:

```bash
adb pull "/sdcard/Android/data/com.ticwatch.recorder/files/Recordings/Recording 2026-12-01 14-30-05.m4a"
```

During recording, unfinished data lives in
`.../Android/data/com.ticwatch.recorder/files/.inprogress/session_<id>/seg_XXX.part`.
Those `.part` files are already valid MP4s for every completed 15-minute segment.

## How long recordings work

MediaRecorder writes AAC into MP4, but the MP4 index (`moov` atom) is only written
when recording stops. A 5-hour single write would lose everything on a crash, so the
service instead records in **15-minute finalized segments** (also rotated on every
pause). On stop, segments are losslessly concatenated by copying AAC samples into a
fresh MP4 (`SegmentMerger`, `MediaExtractor` + `MediaMuxer`). Battery cost of the
per-segment restart is negligible (a few milliseconds of audio per 15 minutes).

## Crash recovery behavior

On app launch, `RecoveryManager` scans `.inprogress/session_*` folders:

1. Every segment finalized before the crash contains a complete `moov` atom and is
   **merged into `Recovered <date> <time>.m4a`** in the Recordings folder.
2. The single segment that was being written at the moment of the kill has no `moov`
   atom. Reconstructing an MP4 index from raw AAC samples without boundaries is not
   reliable, so that file is **kept in place as `.part`** and the user is notified.
   Advanced users can attempt external repair tools (e.g. `untrunc`) on it.
3. Sessions with nothing salvageable keep their raw `.part` files.

### Recovery limitations (documented, by design)

- Up to the current 15-minute segment can be lost in a crash — never more.
- The in-progress segment is not auto-repaired; it is kept as raw `.part` data.
- Recovery runs at next app launch, not spontaneously after a crash.

## Battery & storage protection

While recording, a 1-second watchdog checks:

- Battery ≤ 15% → warning notification once.
- Battery ≤ 5% → recording is finalized and saved, with a notification.
- Free storage < 300 MB → warning notification once.
- Free storage < 100 MB → recording is finalized and saved, with a notification.

A 5-hour 48 kbps mono recording uses roughly 103 MB.

## Known limitations

- Wear OS 2.26 target only; not optimized for Wear OS 3+.
- MP3 output, cloud sync, phone export, tiles/complications, transcription,
  skip-silence, and audio editing are out of scope (MVP).
- Pause/resume works by segment rotation, so a fraction of a second of audio around
  each pause/resume boundary may be missing.
- If the microphone permission is revoked while a recording runs, Android may kill
  the process; the crash recovery path then applies.
- Bluetooth microphone input is not specifically configured; the built-in mic is used.
- No widget/launcher complications; app is started from the app list.

## Project layout

```
app/src/main/java/com/ticwatch/recorder/
├── MainActivity.kt            # record screen
├── LibraryActivity.kt         # list / rename / delete
├── PlayerActivity.kt          # playback UI (seek, speed)
├── SettingsActivity.kt        # bitrate 48/64 kbps
├── recorder/
│   ├── RecordingService.kt    # foreground recording, wake lock, focus, guards
│   └── SegmentMerger.kt       # lossless segment concatenation
├── playback/
│   └── PlaybackService.kt     # foreground playback with screen off
├── data/
│   └── RecordingRepository.kt # recordings dir, rename/delete, naming
├── recovery/
│   ├── RecoveryEngine.kt      # MP4 atom walker (moov detection)
│   └── RecoveryManager.kt     # launch-time crash recovery
└── util/                      # formatters, permissions
app/src/test/                  # JVM unit tests (formatters, MP4 walk, naming)
```

## Publishing a release (GitHub)

```bash
git init && git add . && git commit -m "Initial release"
git remote add origin <your-repo-url> && git push -u origin main
gh release create v1.0.0 app/build/outputs/apk/release/app-release.apk \
  --title "v1.0.0" --notes "First release for TicWatch Pro 3 GPS (Wear OS 2.26)"
```

## License

MIT — see [LICENSE](LICENSE).
