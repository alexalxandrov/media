# Media

**Media** is a native Android receiver for Russian-language TV, radio and live text feeds. It is designed around user-controlled sources and resilient playback rather than one hard-coded endpoint per broadcaster.

## Current implementation

- Native Kotlin + Jetpack Compose application.
- Local SQLite catalogue with separate records for broadcasters, stream sources, discovery feeds and mirror candidates.
- Per-broadcaster source manager: add, edit, remove, enable/disable, inspect status and change priority (buttons or long-press drag).
- Discovery feeds can be enabled, disabled and removed independently.
- Mirror lists can be exported to and imported from JSON; imported entries start disabled until checked.
- Source types are independent: TV, radio and text/subtitles.
- HTTP(S) probe with response code, MIME type, latency and protected/offline states.
- Built-in public-web mirror search through Bing RSS, DuckDuckGo HTML, Google News RSS, Yandex and Jina Search, plus optional user-configured RSS, Atom and HTML feeds.
- Versioned shared catalogue fetched from this repository with a CDN fallback; imported URLs remain review-only candidates.
- Public mirror discovery uses Bing RSS, DuckDuckGo HTML and Jina Search; blocked public pages can be read through Jina Reader as a fallback. Search results are still untrusted and are never activated automatically.
- Built-in live candidates include the official Current Time primary and backup HLS endpoints.
- A separate **Тексты** library downloads article text from publisher RSS/Atom feeds and official pages, with a public-page Reader fallback. Saved articles are stored in local SQLite and remain readable offline.
- New links are placed in a review queue. The app never silently activates a discovered mirror.
- Initial mirror discovery and text-library caching are queued on first launch when a network is available; mirror search and publisher feeds run in the background every 12 hours.
- ExoPlayer / Media3 playback with HLS/DASH support and fallback to the next enabled source of the same media type; radio uses an audio-only control screen.
- Dedicated text-only live mode plays the selected TV/radio audio without rendering video and transcribes Russian speech locally with Vosk.
- Optional live subtitles are rendered over the video and can be switched on/off independently.
- The decoded Media3 audio is tapped before playback; no microphone permission is requested and audio is not uploaded.
- The app uses Android's current system network route. If the user has already enabled a VPN or an Orbot VPN-mode connection, app traffic follows that route.

## Important boundaries

1. The built-in broadcaster directory includes broadcaster metadata, not a guarantee of permanently working stream URLs. Official Current Time primary and backup HLS endpoints are seeded as candidates; other live streams are discovered from official pages and public search results.
2. Mirror discovery uses Bing RSS, DuckDuckGo HTML, Google News RSS, Yandex and Jina Search, then inspects pages for direct HLS/DASH/audio URLs. If the phone cannot read a public page directly, Jina Reader may fetch its text from an external server. This is a fallback, not a guaranteed bypass: it may also be blocked, and it cannot unlock authentication, paywalls or protected streams. Search queries and requested public URLs are sent to the external provider when that fallback is used. Every found stream remains an untrusted candidate and requires review and a connectivity check.
3. The **Тексты** library downloads public RSS/Atom entries and article pages from the six built-in broadcasters. Titles, summaries and article text are stored in local SQLite (up to 350 records) and remain readable offline inside Media. This is a text fallback, not a verbatim transcript of a live broadcast. Live speech recognition still requires a reachable audio stream and the locally installed Vosk model.
4. VPN/Tor is not embedded or silently enabled. Android routes traffic through a user-enabled system VPN; the app does not bypass Android's VPN consent flow.
5. Speech recognition uses the compact Vosk Russian model. The first use downloads about 45 MB once; the model is stored on the device and later recognition works offline. The compact model has a higher word-error rate than large server models, particularly with music, multiple speakers or poor audio. It uses several hundred megabytes of RAM while loaded.
6. The source checker reports HTTP reachability. A successful HTTP response does not guarantee that a stream is playable or that the publisher permits its use.

## Build

Requirements:

- JDK 17
- Android SDK Platform 36
- Gradle 8.14
- Android Gradle Plugin 8.11.1
- Kotlin 2.2.21

Open the repository root in Android Studio and sync the Gradle project. On macOS/Linux, build from a terminal with:

```bash
./gradlew :app:assembleDebug
```

The repository bootstrap downloads Gradle 8.14 once and verifies its official SHA-256 before running it. JDK 17 and Android SDK Platform 36 are still required.

The debug APK is produced at:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Source management workflow

1. Open **Каталог** and select a broadcaster.
2. Add a TV or radio source. The URL must be HTTP(S).
3. Use **Проверить** to inspect connectivity, or **Проверить всё** for the broadcaster.
4. Use the up/down controls to set failover priority. Disabled sources are skipped.
5. In **Настройки**, update the shared candidate catalogue and add RSS, Atom or HTML discovery pages associated with broadcasters.
6. Run **Искать сейчас** to search public web results immediately. The background worker repeats discovery and refreshes the shared catalogue every 12 hours.
7. Review candidates under **Кандидаты**. Check them and explicitly add or reject them.
8. On a TV/radio source choose **Только текст** for a separate text-only screen, or start TV and enable **Субтитры** to show speech over the video. Download the Russian speech model on first use.

User-created sources and their priorities are stored locally in SQLite. Updating app code does not reset that database.

## Discovery rules

The built-in scanner submits broadcaster-specific queries to Bing RSS and DuckDuckGo HTML, filters results by broadcaster aliases, and inspects a bounded number of result pages. It extracts only direct HLS (.m3u8), DASH (.mpd), and common audio-stream URLs from media elements or page source. HLS playlists marked VOD or carrying ENDLIST and static DASH manifests are rejected; the player also checks a selected source before starting it. Optional user-configured RSS/Atom/HTML feeds are processed the same way. Ordinary article URLs are not treated as playable streams and discovered sources are never silently activated. Search-engine availability varies by network and region; diagnostic errors are shown after a manual scan. Local/private-network URLs and URLs containing embedded credentials are rejected.

## License

No license has been selected yet. Until one is added, all rights are reserved by the repository owner.
