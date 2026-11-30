#!/usr/bin/env bash
#
# Builds App Blocker.
#
#   ./build.sh            debug APK (runs unit tests first)
#   ./build.sh debug      same as above
#   ./build.sh release    signed release APK (tests + lint), prints its SHA-256
#   ./build.sh install    builds and installs the debug APK on a USB-connected phone
#
# JAVA_HOME and ANDROID_HOME default to the Homebrew paths from the README if
# they aren't already set.

set -euo pipefail

cd "$(dirname "$0")"

mode="${1:-debug}"

# --- Toolchain --------------------------------------------------------------

export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"

fail() { echo "error: $*" >&2; exit 1; }

[ -x "$JAVA_HOME/bin/java" ] || fail "JDK 17 not found at JAVA_HOME=$JAVA_HOME (see README → Requirements)"
[ -d "$ANDROID_HOME" ] || fail "Android SDK not found at ANDROID_HOME=$ANDROID_HOME (see README → Requirements)"

# Gradle needs to know where the SDK is
[ -f local.properties ] || echo "sdk.dir=$ANDROID_HOME" > local.properties

print_apk() {
    local apk="$1"
    echo
    echo "APK:     $apk"
    echo "Size:    $(du -h "$apk" | cut -f1)"
    echo "SHA-256: $(shasum -a 256 "$apk" | cut -d' ' -f1)"
}

# --- Build ------------------------------------------------------------------

case "$mode" in
    debug)
        ./gradlew testDebugUnitTest assembleDebug
        print_apk app/build/outputs/apk/debug/app-debug.apk
        ;;

    release)
        if [ ! -f keystore.properties ] && [ -z "${APPBLOCKER_STORE_FILE:-}" ]; then
            fail "no signing key configured: create keystore.properties from keystore.properties.example (see README → Release build)"
        fi
        ./gradlew testDebugUnitTest lintDebug assembleRelease

        apk=app/build/outputs/apk/release/app-release.apk
        # Without valid signing settings Gradle silently produces an unsigned APK
        [ -f "$apk" ] || fail "release APK wasn't signed (got app-release-unsigned.apk): check keystore.properties"

        apksigner="$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)"
        if [ -n "$apksigner" ]; then
            "$apksigner" verify "$apk" || fail "signature verification failed"
            echo "Signature verified."
        fi
        print_apk "$apk"
        ;;

    install)
        command -v adb >/dev/null || fail "adb not found (brew install --cask android-platform-tools)"
        adb get-state >/dev/null 2>&1 || fail "no phone connected (check the cable and USB debugging)"
        ./gradlew installDebug
        echo
        echo "Installed on $(adb shell getprop ro.product.model | tr -d '\r')."
        ;;

    *)
        fail "unknown mode '$mode' (use: debug, release, install)"
        ;;
esac
