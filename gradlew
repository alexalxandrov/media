#!/bin/sh
# Small pinned Gradle bootstrap for systems where the standard wrapper JAR
# is not present in the checkout. The distribution is verified before use.
set -eu

APP_HOME=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
GRADLE_VERSION="8.14"
EXPECTED_SHA256="61ad310d3c7d3e5da131b76bbf22b5a4c0786e9d892dae8c1658d4b484de3caa"
USER_GRADLE_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
DIST_DIR="$USER_GRADLE_HOME/wrapper/dists/media-bootstrap-$GRADLE_VERSION"
GRADLE_HOME="$DIST_DIR/gradle-$GRADLE_VERSION"
GRADLE_BIN="$GRADLE_HOME/bin/gradle"

if [ ! -x "$GRADLE_BIN" ]; then
    mkdir -p "$DIST_DIR"
    ARCHIVE="$DIST_DIR/gradle-$GRADLE_VERSION-bin.zip"
    TMP_DIR="$DIST_DIR/.extract-$$"
    trap 'rm -rf "$TMP_DIR" "$ARCHIVE"' EXIT HUP INT TERM

    echo "Downloading Gradle $GRADLE_VERSION..."
    curl --fail --location --silent --show-error \
        "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" \
        --output "$ARCHIVE"

    if command -v shasum >/dev/null 2>&1; then
        ACTUAL_SHA256=$(shasum -a 256 "$ARCHIVE" | awk '{print $1}')
    elif command -v sha256sum >/dev/null 2>&1; then
        ACTUAL_SHA256=$(sha256sum "$ARCHIVE" | awk '{print $1}')
    else
        echo "A SHA-256 utility (shasum or sha256sum) is required." >&2
        exit 1
    fi

    if [ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]; then
        echo "Gradle archive checksum mismatch; refusing to execute it." >&2
        exit 1
    fi

    mkdir -p "$TMP_DIR"
    unzip -q "$ARCHIVE" -d "$TMP_DIR"
    rm -rf "$GRADLE_HOME"
    mv "$TMP_DIR/gradle-$GRADLE_VERSION" "$GRADLE_HOME"
    rm -rf "$TMP_DIR" "$ARCHIVE"
    trap - EXIT HUP INT TERM
fi

exec "$GRADLE_BIN" -p "$APP_HOME" "$@"
