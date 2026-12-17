# Source catalogue guide

A broadcaster can have any number of source records. The media kind is independent for each record:

- `TV`: HLS, DASH, MP4 or another Media3-supported video stream.
- `RADIO`: audio-only stream or audio-bearing HLS source.
- `TEXT`: a live WebVTT/SRT or other plain-text transcript endpoint.

Recommended source labels include the delivery type, for example `Official HLS`, `Radio MP3`, `Mirror 2`, or `Live captions`.

## Priority

Priority is local to a broadcaster. Lower priority numbers are tried first. Disabled sources are skipped. Reordering sources never changes their URL or origin.

## Discovery feed setup

Add a trusted RSS, Atom or HTML URL and associate it with one broadcaster. The feed itself should be a source you trust (for example, a publisher-maintained page or a trusted monitoring page). The scanner creates candidate records only; it does not silently trust or activate any discovered URL.

## Candidate review

Before accepting a candidate:

1. Check the URL's host and TLS scheme.
2. Confirm that the page or stream actually belongs to the broadcaster.
3. Run the in-app connectivity probe.
4. Add it only after review.

A successful HTTP probe is not cryptographic proof of publisher ownership.
