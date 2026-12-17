# Media

**Media** is a native Android live receiver focused on two broadcasters: **TV Rain (Дождь)** and **Radio Svoboda (Радио Свобода)**.

## Current implementation

- Kotlin + Jetpack Compose, Android SDK 36, min SDK 26.
- Local SQLite source catalogue. The active catalogue shows only Дождь and Радио Свобода; previous channel records are retained but hidden.
- Built-in live source entries for TV Rain and Radio Svoboda. The stream URLs are candidates for use, not a guarantee that the broadcaster/CDN is reachable from every network.
- Manual mirror discovery through Bing RSS, DuckDuckGo, Google News RSS, Yandex and Jina Search. Queries are split into channel-specific variants rather than one narrow compound query.
- Search results are not rejected solely because the search-result title lacks the broadcaster name. The scanner checks the target page and accepts known broadcaster stream hosts before extracting HLS, DASH and audio URLs.
- Search-engine requests, mirror-page fetches, live-stream inspection, source probes, model downloads and Media3 playback try available non-VPN Android networks first, then fall back to the normal system route. An enabled VPN/Orbot is not disabled or reconfigured.
- Media3 ExoPlayer with HLS/DASH support. Every playlist and media-segment request uses the direct-first routed HTTP data source.
- **Тексты** is a live transcription screen, not an article downloader. It plays the selected live audio stream and sends decoded PCM locally to Vosk. Final and partial words appear as the broadcast continues.
- Russian Vosk model is downloaded once and stored on the device. Recognition runs locally; no microphone permission is requested and no audio is uploaded.
- Optional subtitles over TV playback use the same live transcription pipeline.
- Mirror candidates remain review-only and are not silently activated.
- Automatic mirror discovery runs on first launch and then every 12 hours while a network is available.

## Important limitations

1. Direct-first routing is best-effort. Android may not expose a usable physical network while a VPN is active, and VPN lockdown or device policy can prohibit bypassing the VPN. In that case, the app falls back to the system route. The app does not include its own VPN or Tor client.
2. The public HLS addresses can change, become geo-restricted, or be retired. Every source must be checked on the target phone and network. Search engines may return no results or pages that do not expose a direct media URL.
3. Jina Search/Reader is an external public-web service, not a VPN or Tor. Queries and public page URLs are sent to it when the fallback is used. It cannot unlock authenticated or protected streams.
4. Live speech-to-text requires a playable stream containing an audio track and the Russian Vosk model installed. The first model download is approximately 45 MiB. The compact model may misrecognize names, music, overlapping speech, or poor-quality audio.
5. Live transcripts are generated during playback; they are not pre-downloaded article text. The current implementation does not promise permanent transcript archiving after leaving the live session.

## Build

Requirements:

- JDK 17
- Android SDK Platform 36
- Gradle 8.14
- Android Gradle Plugin 8.11.1
- Kotlin 2.2.21

Build from the repository root:

```bash
./gradlew :app:assembleDebug
```

The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`.

## Using Media

1. Open **Эфир** or **Каталог** and choose Дождь or Радио Свобода.
2. The initial HLS source is already present. Use **Проверить** to test it, then **Смотреть / Слушать** to play.
3. Open **Тексты**, choose the same live source and start **Текст**.
4. On first use, install the Russian Vosk model. Once loaded, the transcript is produced incrementally from the live audio.
5. Use **Настройки → Искать сейчас** to scan for alternative stream URLs. Review candidates and test them before adding them to the catalogue.

User-created sources are stored locally in SQLite. Updating application code does not reset that database.

## License

No license has been selected yet. Until one is added, all rights are reserved by the repository owner.
