# Architecture

## Data model

- **Channel**: broadcaster identity and allowed host names.
- **StreamSource**: one concrete HTTP(S) endpoint, media kind, local priority, enabled state, probe status and origin.
- **DiscoveryFeed**: a user-configured RSS, Atom or HTML page used to find candidate URLs.
- **MirrorCandidate**: an untrusted suggested address awaiting review.

All user data is stored in the app's SQLite database. Built-in channel rows are inserted with conflict-ignore semantics, so they do not overwrite local changes.

## Connection and fallback

Android's active network is used for all HTTP and Media3 requests. This automatically follows a VPN that the user enabled at system level. Media3 plays the selected endpoint; if playback fails, the player tries the next enabled source of the same media kind, ordered by priority.

The app does not install a VPN, create a hidden tunnel, or silently change Android network settings.

## Mirror discovery

Discovery runs against user-configured feeds. The parser accepts HTML anchor links and common XML/RSS link elements, filters to HTTP(S), matches the broadcaster's name or a configured allowed host, and creates candidate rows. Candidate rows are never converted into active stream sources without explicit user approval.

The same scanner is exposed through a manual action and a WorkManager periodic task (12-hour interval, connected-network constraint).

## Text mode

Text sources are fetched periodically and cleaned as subtitle/transcript text. WebVTT/SRT timestamps and cue numbers are omitted. Automatic scrolling can be toggled by the user. Direct speech-to-text from arbitrary media is a separate subsystem and is intentionally not represented as implemented in this build.
