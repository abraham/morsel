#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$REPO_ROOT/apps/android"
cd "$ANDROID_DIR"

APP_ID="fyi.morsel"
MAIN_ACTIVITY="$APP_ID/fyi.morsel.MainActivity"
APK_PATH="$ANDROID_DIR/app/build/outputs/apk/release/app-release.apk"

LAUNCH_APP=1
VERIFY_PRIVACY=1
REQUESTED_SERIAL=""

usage() {
    cat <<'EOF'
Usage: ./scripts/deploy-release.sh [options] [device-serial]

Builds the signed production release APK (fyi.morsel), verifies release manifest
privacy invariants, installs it onto a connected physical Android phone via adb,
and launches MainActivity.

Options:
  -s, --serial SERIAL   Target a specific adb device serial (or set ANDROID_SERIAL)
  --no-launch           Install the APK without launching the app
  --skip-verify         Skip :app:verifyReleaseManifestPrivacy before building
  -h, --help            Show this help message

Signing configuration:
  Set releaseStoreFile, releaseStorePassword, releaseKeyAlias, and
  releaseKeyPassword in apps/android/local.properties (or MORSEL_RELEASE_* env vars).
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -h|--help)
            usage
            exit 0
            ;;
        --no-launch)
            LAUNCH_APP=0
            shift
            ;;
        --skip-verify)
            VERIFY_PRIVACY=0
            shift
            ;;
        -s|--serial)
            if [[ $# -lt 2 || -z "$2" ]]; then
                echo "Error: $1 requires a device serial." >&2
                exit 1
            fi
            REQUESTED_SERIAL="$2"
            shift 2
            ;;
        -*)
            echo "Error: Unknown option '$1'. Run with --help for usage." >&2
            exit 1
            ;;
        *)
            if [[ -n "$REQUESTED_SERIAL" ]]; then
                echo "Error: Unexpected argument '$1' (serial already set to '$REQUESTED_SERIAL')." >&2
                exit 1
            fi
            REQUESTED_SERIAL="$1"
            shift
            ;;
    esac
done

if [[ -z "$REQUESTED_SERIAL" && -n "${ANDROID_SERIAL:-}" ]]; then
    REQUESTED_SERIAL="$ANDROID_SERIAL"
fi

if [[ -z "${ANDROID_HOME:-}" ]]; then
    if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
        export ANDROID_HOME="$ANDROID_SDK_ROOT"
    elif [[ -d "$HOME/Library/Android/sdk" ]]; then
        export ANDROID_HOME="$HOME/Library/Android/sdk"
    elif [[ -d "$HOME/Android/Sdk" ]]; then
        export ANDROID_HOME="$HOME/Android/Sdk"
    fi
fi

if [[ -n "${ANDROID_HOME:-}" && -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
elif command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
else
    echo "Error: adb not found. Set ANDROID_HOME or add platform-tools to PATH." >&2
    exit 1
fi

has_local_prop() {
    local prop="$1"
    [[ -f "$ANDROID_DIR/local.properties" ]] && grep -Eq "^[[:space:]]*${prop}[[:space:]]*=[[:space:]]*[^[:space:]]+" "$ANDROID_DIR/local.properties"
}

has_signing_value() {
    local env_name="$1"
    local prop_name="$2"
    [[ -n "${!env_name:-}" ]] || has_local_prop "$prop_name"
}

check_release_signing() {
    local missing=()
    has_signing_value "MORSEL_RELEASE_STORE_FILE" "releaseStoreFile" || missing+=("releaseStoreFile / MORSEL_RELEASE_STORE_FILE")
    has_signing_value "MORSEL_RELEASE_STORE_PASSWORD" "releaseStorePassword" || missing+=("releaseStorePassword / MORSEL_RELEASE_STORE_PASSWORD")
    has_signing_value "MORSEL_RELEASE_KEY_ALIAS" "releaseKeyAlias" || missing+=("releaseKeyAlias / MORSEL_RELEASE_KEY_ALIAS")
    has_signing_value "MORSEL_RELEASE_KEY_PASSWORD" "releaseKeyPassword" || missing+=("releaseKeyPassword / MORSEL_RELEASE_KEY_PASSWORD")

    if [[ ${#missing[@]} -gt 0 ]]; then
        echo "Error: Release signing is not configured. Missing:" >&2
        printf '  - %s\n' "${missing[@]}" >&2
        echo "Configure these in apps/android/local.properties or environment variables before deploying a release build." >&2
        exit 1
    fi
}

describe_device() {
    local serial="$1"
    local model android_ver
    model="$("$ADB" -s "$serial" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || true)"
    android_ver="$("$ADB" -s "$serial" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r' || true)"
    if [[ -n "$model" && -n "$android_ver" ]]; then
        echo "$model (Android $android_ver)"
    elif [[ -n "$model" ]]; then
        echo "$model"
    else
        echo "Android device"
    fi
}

resolve_target_device() {
    if [[ -n "$REQUESTED_SERIAL" ]]; then
        local state
        state="$("$ADB" devices | awk -v s="$REQUESTED_SERIAL" '$1 == s { print $2 }')"
        if [[ -z "$state" ]]; then
            echo "Error: Device '$REQUESTED_SERIAL' not found in adb devices." >&2
            "$ADB" devices -l >&2
            exit 1
        fi
        if [[ "$state" != "device" ]]; then
            echo "Error: Device '$REQUESTED_SERIAL' is in state '$state' (unlock phone and authorize USB debugging)." >&2
            exit 1
        fi
        echo "$REQUESTED_SERIAL"
        return 0
    fi

    local phones=()
    local serial
    while read -r serial; do
        [[ -z "$serial" ]] && continue
        phones+=("$serial")
    done < <("$ADB" devices | awk 'NR > 1 && $1 !~ /^emulator-/ && $2 == "device" { print $1 }')

    if [[ ${#phones[@]} -eq 0 ]]; then
        echo "Error: No ready physical Android phone detected via adb." >&2
        local pending
        pending="$("$ADB" devices | awk 'NR > 1 && $1 !~ /^emulator-/ && NF >= 2 { print "  " $1 " (" $2 ")" }')"
        if [[ -n "$pending" ]]; then
            echo "Detected non-ready device(s):" >&2
            echo "$pending" >&2
            echo "Unlock your phone and accept the USB debugging prompt, then re-run." >&2
        else
            echo "Connect your phone via USB or Wireless Debugging (adb pair / adb connect), or pass a serial explicitly." >&2
        fi
        exit 1
    fi

    if [[ ${#phones[@]} -gt 1 ]]; then
        echo "Error: Multiple physical devices connected. Specify one with --serial <serial> or ANDROID_SERIAL:" >&2
        for serial in "${phones[@]}"; do
            echo "  - $serial ($(describe_device "$serial"))" >&2
        done
        exit 1
    fi

    echo "${phones[0]}"
}

check_release_signing
SERIAL="$(resolve_target_device)"
DEVICE_DESC="$(describe_device "$SERIAL")"

echo "Target device: $SERIAL — $DEVICE_DESC"

GRADLE_TASKS=()
if [[ "$VERIFY_PRIVACY" -eq 1 ]]; then
    GRADLE_TASKS+=("verifyReleaseManifestPrivacy")
fi
GRADLE_TASKS+=("assembleRelease")

echo "Building production release APK (${GRADLE_TASKS[*]})..."
./gradlew "${GRADLE_TASKS[@]}"

if [[ ! -f "$APK_PATH" ]]; then
    echo "Error: Expected signed release APK at $APK_PATH, but it was not produced." >&2
    exit 1
fi

APK_SIZE="$(du -h "$APK_PATH" | awk '{ print $1 }')"
echo "Installing $APK_PATH ($APK_SIZE) onto $SERIAL..."
"$ADB" -s "$SERIAL" install -r "$APK_PATH"

if [[ "$LAUNCH_APP" -eq 1 ]]; then
    echo "Launching $MAIN_ACTIVITY on $SERIAL..."
    "$ADB" -s "$SERIAL" shell am start -W -n "$MAIN_ACTIVITY"
else
    echo "Installed $APP_ID on $SERIAL (--no-launch specified)."
fi
