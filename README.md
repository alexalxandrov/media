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
- Built-in public-web mirror search through Bing RSS and DuckDuckGo HTML, plus optional user-configured RSS, Atom and HTML feeds.
- Versioned shared catalogue fetched from this repository with a CDN fallback; imported URLs remain review-only candidates.
- New links are placed in a review queue. The app never silently activates a discovered mirror.
- Initial discovery is queued on first launch when a network is available; built-in search and optional feeds run in the background every 12 hours.
- ExoPlayer / Media3 playback with HLS/DASH support and fallback to the next enabled source of the same media type; radio uses an audio-only control screen.
- Text mode polls a configured WebVTT/SRT-compatible endpoint, merges incremental updates, types new text into the view and supports automatic scrolling.
- The app uses Android's current system network route. If the user has already enabled a VPN or an Orbot VPN-mode connection, app traffic follows that route.

## Important boundaries in this first build

1. The built-in broadcaster directory contains metadata, not verified playable stream URLs. Add stream URLs that the broadcaster publishes or that you are otherwise authorized to use.
2. Mirror discovery searches public Bing RSS and DuckDuckGo HTML results for each broadcaster, then inspects relevant pages for direct HLS/DASH/audio URLs. Optional RSS/Atom/HTML feeds can be added in Settings. Search results are not proof that a mirror is genuine: every candidate remains untrusted and requires manual review and a connectivity check. Pages without an extractable direct media URL are not presented as playable sources.
3. VPN/Tor is not embedded or silently enabled. Android routes traffic through a user-enabled system VPN. The app does not bypass Android's VPN consent flow.
4. Text mode currently consumes subtitle/transcript URLs such as WebVTT or SRT, incrementally appending new captions in a typewriter-style view. It does **not yet** perform local Whisper transcription directly from arbitrary ExoPlayer audio. That requires a separate speech-recognition engine and model integration.
5. The source checker reports HTTP reachability. A successful HTTP response does not guarantee that a stream is playable or that the publisher permits its use.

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
2. Add a TV, radio or text source. The URL must be HTTP(S).
3. Use **Проверить** to inspect connectivity, or **Проверить всё** for the broadcaster.
4. Use the up/down controls to set failover priority. Disabled sources are skipped.
5. In **Настройки**, update the shared candidate catalogue and add RSS, Atom or HTML discovery pages associated with broadcasters.
6. Run **Искать сейчас** to search public web results immediately. The background worker repeats discovery and refreshes the shared catalogue every 12 hours.
7. Review candidates under **Кандидаты**. Check them and explicitly add or reject them.

User-created sources and their priorities are stored locally in SQLite. Updating app code does not reset that database.

## Discovery rules

The built-in scanner submits broadcaster-specific queries to Bing RSS and DuckDuckGo HTML, filters results by broadcaster aliases, and inspects a bounded number of result pages. It extracts only direct HLS (.m3u8), DASH (.mpd), and common audio-stream URLs from media elements or page source. Optional user-configured RSS/Atom/HTML feeds are processed the same way. The scanner does not treat ordinary article URLs as playable streams and does not silently activate anything. Search-engine availability varies by network and region; diagnostic errors are shown after a manual scan. Local/private-network URLs and URLs containing embedded credentials are rejected.

## License

No license has been selected yet. Until one is added, all rights are reserved by the repository owner.
