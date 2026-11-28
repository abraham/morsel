#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$REPO_ROOT/apps/android"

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
APP_ID="fyi.morsel.debug"
MAIN_ACTIVITY="$APP_ID/fyi.morsel.MainActivity"
REQUESTED_AVD="${1:-${MORSEL_AVD:-}}"

find_running_emulator() {
    local target_avd="${1:-}"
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
    done < <("$ADB" devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1 }')
}

SERIAL="$(find_running_emulator "$REQUESTED_AVD" || true)"

if [[ -z "$SERIAL" ]]; then
    AVD="$REQUESTED_AVD"
    if [[ -z "$AVD" ]]; then
        AVD="$("$EMULATOR" -list-avds | head -n 1 || true)"
    fi
    if [[ -z "$AVD" ]]; then
        echo "Error: No Android Virtual Devices (AVDs) found. Create one in Android Studio Device Manager." >&2
        exit 1
    fi

    echo "Starting emulator '$AVD'..."
    nohup "$EMULATOR" -avd "$AVD" >/dev/null 2>&1 &
    EMULATOR_PID=$!

    echo "Waiting for emulator '$AVD' to appear in adb..."
    for _ in $(seq 1 120); do
        SERIAL="$(find_running_emulator "$AVD" || true)"
        if [[ -n "$SERIAL" ]]; then
            break
        fi
        if ! kill -0 "$EMULATOR_PID" 2>/dev/null; then
            echo "Error: Emulator process exited before booting." >&2
            exit 1
        fi
        sleep 1
    done

    if [[ -z "$SERIAL" ]]; then
        echo "Error: Timed out waiting for emulator to connect to adb." >&2
        exit 1
    fi
else
    echo "Using running emulator $SERIAL"
fi

echo "Waiting for $SERIAL to finish booting..."
"$ADB" -s "$SERIAL" wait-for-device
until [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
    sleep 1
done

echo "Building and installing debug APK on $SERIAL..."
(cd "$ANDROID_DIR" && ANDROID_SERIAL="$SERIAL" ./gradlew installDebug)

echo "Launching $MAIN_ACTIVITY on $SERIAL..."
"$ADB" -s "$SERIAL" shell am start -W -n "$MAIN_ACTIVITY"

PID=""
for _ in $(seq 1 10); do
    PID="$("$ADB" -s "$SERIAL" shell pidof -s "$APP_ID" 2>/dev/null | tr -d '\r' || true)"
    if [[ -n "$PID" ]]; then
        break
    fi
    sleep 0.5
done

if [[ -n "$PID" ]]; then
    echo "Streaming logcat for $APP_ID (PID $PID). Stop the debug session to detach."
    exec "$ADB" -s "$SERIAL" logcat --pid="$PID" -v time
else
    echo "App launched on $SERIAL."
fi
