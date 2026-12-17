# Media

**Media** is a native Android live receiver focused on two broadcasters: **TV Rain (Дождь)** and **Radio Svoboda (Радио Свобода)**.

## Current implementation

- Kotlin + Jetpack Compose, Android SDK 36, min SDK 26.
- Local SQLite source catalogue. The active catalogue shows only Дождь and Радио Свобода; previous channel records are retained but hidden.
- Built-in live source entries for TV Rain and Radio Svoboda. The stream URLs are candidates for use, not a guarantee that the broadcaster/CDN is reachable from every network.
- Manual mirror discovery through Bing RSS, DuckDuckGo, Google News RSS, Yandex and Jina Search. Every channel-specific query variant is sent to every provider; results are retained as review-only candidates even when the result title omits the broadcaster name.
- Google News RSS redirect links are explicitly exempted from the generic Google search-host filter. Provider response counts, failed requests, page counts, extracted media URLs and final candidate counts are recorded in the Russian diagnostic log.
- TV Rain discovery includes its published HLS source and two clearly marked third-party alternative URLs. Alternatives are never enabled automatically; users must test and accept each candidate.
- Search-engine requests, mirror-page fetches, live-stream inspection, source probes, model downloads and Media3 playback try available non-VPN Android networks first, then fall back to the normal system route. An enabled VPN/Orbot is not disabled or reconfigured.
- Media3 ExoPlayer with HLS/DASH support. Every playlist and media-segment request uses the direct-first routed HTTP data source.
- **Видео** is a separate tab listing enabled TV streams only. **Тексты** selects a live radio/TV audio source and transcribes decoded PCM locally as the stream plays.
- Russian Vosk ASR model is downloaded once and stored on the device. Recognition runs locally; no microphone permission is requested and no audio is uploaded.
- Optional Vosk speaker identification model (`vosk-model-spk-0.4`, about 13 MiB) adds voice-vector clustering and labels such as «Спикер 1». The labels are anonymous voice clusters, not real-world identities.
- The transcript adds conservative local punctuation and capitalization heuristics. It does not claim full neural punctuation restoration. The separate official Russian recase/punctuation model is much larger and is not downloaded.
- Optional subtitles over TV playback use the same live transcription pipeline.
- Mirror candidates remain review-only and are not silently activated.
- **Логи** provides a Russian, timestamped diagnostic journal with INFO/WARNING/ERROR levels, persistent local storage, copy-all and clear actions. It records search-provider results/errors, network fetch failures, playback transitions/errors and transcription status.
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
6. When discovery fails, open **Логи** and copy the full log. It shows which search provider returned results or failed.
7. Use **Видео** to open enabled TV streams. Use **Тексты** for live transcription; install the additional speaker model from the text screen to enable anonymous speaker grouping.

User-created sources are stored locally in SQLite. Updating application code does not reset that database.

## License

No license has been selected yet. Until one is added, all rights are reserved by the repository owner.
