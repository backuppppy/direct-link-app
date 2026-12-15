# DirectLink (קישור ישיר)

Android app (Kotlin): paste or share one or more video links, get the direct media link back, without downloading.

- Engine: [youtubedl-android](https://github.com/yausername/youtubedl-android) 0.18.1 (bundles Python + yt-dlp). GPL-3.0.
- Per link: `yt-dlp --dump-json -f "b/bv*+ba"`. Single file with audio+video when the site has one, otherwise separate video and audio links. Playlists: up to 50 items.
- Share menu: appears for shared text (links) from any app.
- "עדכן yt-dlp" button updates yt-dlp from its GitHub releases inside the app.
- Sentry: official `io.sentry:sentry-android` 8.68.0. Errors per link are reported with the site name.
- arm64-v8a only (modern phones). Add `armeabi-v7a` in `app/build.gradle.kts` for old 32-bit phones.

## Sentry key (DSN)

Never put the DSN in source. Put it in `local.properties` (not shared):

```
sentry.dsn=https://...@....ingest.sentry.io/...
```

or set the `SENTRY_DSN` environment variable before building. Empty = Sentry stays off.

## Build

Needs JDK 17+ and the Android SDK (platform 36). Android Studio installs both.

```
./gradlew assembleDebug        # Windows: gradlew.bat assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.
