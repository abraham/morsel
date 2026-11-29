#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$REPO_ROOT/apps/android"
WEB_SCREENSHOTS_DIR="$REPO_ROOT/apps/web/src/assets/screenshots"
DEVICE_SCREENSHOTS_DIR="/sdcard/Android/data/fyi.morsel.debug/files/marketing-screenshots"
TEST_CLASS="fyi.morsel.screenshots.MarketingScreenshotCaptureTest"
TARGET_WIDTH="${MORSEL_SCREENSHOT_WIDTH:-720}"

if [[ -z "${ANDROID_HOME:-}" ]]; then
    if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
        export ANDROID_HOME="$ANDROID_SDK_ROOT"
    elif [[ -d "$HOME/Library/Android/sdk" ]]; then
        export ANDROID_HOME="$HOME/Library/Android/sdk"
    elif [[ -d "$HOME/Android/Sdk" ]]; then
        export ANDROID_HOME="$HOME/Android/Sdk"
    else
        echo "Error: Android SDK not found. Set ANDROID_HOME." >&2
        exit 1
    fi
fi

ADB="$ANDROID_HOME/platform-tools/adb"
EMULATOR="$ANDROID_HOME/emulator/emulator"
REQUESTED_AVD="${1:-${MORSEL_AVD:-}}"

if ! command -v cwebp >/dev/null 2>&1; then
    echo "Error: cwebp is required to encode marketing screenshots (install with 'brew install webp')." >&2
    exit 1
fi

find_running_device() {
    local target_avd="${1:-}"
    if [[ -n "${ANDROID_SERIAL:-}" ]]; then
        echo "$ANDROID_SERIAL"
        return 0
    fi
    local serial avd_name
    while read -r serial; do
        [[ -z "$serial" ]] && continue
        if [[ -z "$target_avd" ]]; then
            echo "$serial"
            return 0
        fi
        avd_name="$("$ADB" -s "$serial" emu avd name 2>/dev/null | head -n 1 | tr -d '\r' || true)"
        if [[ "$avd_name" == "$target_avd" ]]; then
            echo "$serial"
            return 0
        fi
    done < <("$ADB" devices | awk '$2 == "device" { print $1 }')
}

STARTED_EMULATOR_PID=""
cleanup() {
    if [[ -n "${TMP_DIR:-}" && -d "${TMP_DIR:-}" ]]; then
        rm -rf "$TMP_DIR"
    fi
    if [[ -n "$STARTED_EMULATOR_PID" ]]; then
        "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || kill "$STARTED_EMULATOR_PID" >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT

SERIAL="$(find_running_device "$REQUESTED_AVD" || true)"

if [[ -z "$SERIAL" ]]; then
    AVD="$REQUESTED_AVD"
    if [[ -z "$AVD" ]]; then
        AVD="$("$EMULATOR" -list-avds | head -n 1 || true)"
    fi
    if [[ -z "$AVD" ]]; then
        echo "Error: No Android Virtual Devices (AVDs) found." >&2
        exit 1
    fi

    echo "Starting headless emulator '$AVD'..."
    "$EMULATOR" -avd "$AVD" -no-window -no-audio -no-boot-anim -gpu auto >/dev/null 2>&1 &
    STARTED_EMULATOR_PID=$!

    for _ in $(seq 1 120); do
        SERIAL="$(find_running_device "$AVD" || true)"
        if [[ -n "$SERIAL" ]]; then
            break
        fi
        if ! kill -0 "$STARTED_EMULATOR_PID" 2>/dev/null; then
            echo "Error: Emulator process exited before booting." >&2
            exit 1
        fi
        sleep 1
    done

    if [[ -z "$SERIAL" ]]; then
        echo "Error: Timed out waiting for emulator '$AVD' to connect." >&2
        exit 1
    fi
else
    echo "Using running device $SERIAL"
fi

echo "Waiting for $SERIAL to finish booting..."
"$ADB" -s "$SERIAL" wait-for-device
until [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
    sleep 1
done
"$ADB" -s "$SERIAL" shell wm dismiss-keyguard >/dev/null 2>&1 || true

echo "Installing debug and androidTest APKs on $SERIAL..."
(
    cd "$ANDROID_DIR"
    ANDROID_SERIAL="$SERIAL" ./gradlew installDebug installDebugAndroidTest
)

echo "Running $TEST_CLASS on $SERIAL..."
INSTRUMENT_OUTPUT="$("$ADB" -s "$SERIAL" shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e captureMarketingScreenshots true \
    fyi.morsel.debug.test/androidx.test.runner.AndroidJUnitRunner)"
echo "$INSTRUMENT_OUTPUT"
if ! echo "$INSTRUMENT_OUTPUT" | grep -q "OK (1 test)"; then
    echo "Error: Screenshot instrumentation test did not pass." >&2
    exit 1
fi

TMP_DIR="$(mktemp -d)"
mkdir -p "$WEB_SCREENSHOTS_DIR"

echo "Pulling captured PNGs from $SERIAL..."
"$ADB" -s "$SERIAL" pull "$DEVICE_SCREENSHOTS_DIR/." "$TMP_DIR/" >/dev/null
"$ADB" -s "$SERIAL" shell rm -rf "$DEVICE_SCREENSHOTS_DIR" >/dev/null 2>&1 || true

count=0
for png in "$TMP_DIR"/*.png; do
    [[ -f "$png" ]] || continue
    base="$(basename "$png" .png)"
    out="$WEB_SCREENSHOTS_DIR/$base.webp"
    cwebp -quiet -q 88 -resize "$TARGET_WIDTH" 0 "$png" -o "$out"
    count=$((count + 1))
done

if [[ "$count" -eq 0 ]]; then
    echo "Error: No screenshots were captured." >&2
    exit 1
fi

echo "Saved $count optimized WebP screenshots to $WEB_SCREENSHOTS_DIR"
