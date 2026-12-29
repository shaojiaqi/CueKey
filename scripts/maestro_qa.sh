#!/usr/bin/env bash
set -euo pipefail

# CueKey Android Maestro E2E QA Runner
# Auto-detects connected ADB device (supports --device <serial> or ANDROID_SERIAL),
# runs all declarative flows in .maestro/, and saves screenshots & reports under app/build/maestro-qa/.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
FLOW_DIR="$REPO_ROOT/.maestro"
APP_ID="com.cuekey.keyboard"
CUEKEY_IME="com.cuekey.keyboard/.ime.AiReplyInputMethodService"

export PATH="$HOME/.maestro/bin:$PATH"
export MAESTRO_CLI_NO_ANALYTICS=1
export MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true

DEVICE_SERIAL="${ANDROID_SERIAL:-}"
EXTRA_FLOWS=()

usage() {
    cat <<'EOF'
Usage: ./scripts/maestro_qa.sh [--device <adb_serial>] [flow_file ...]

Options:
  --device, -d <serial>  Target ADB device serial (defaults to ANDROID_SERIAL or first online ADB device)
  -h, --help             Show this help message

Examples:
  ./scripts/maestro_qa.sh
  ANDROID_SERIAL=43290DLJH003U3 ./scripts/maestro_qa.sh
  ./scripts/maestro_qa.sh .maestro/01_app_launch_and_tabs.yaml
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --device|-d)
            if [[ $# -lt 2 ]]; then
                echo "Error: --device requires a serial argument." >&2
                exit 2
            fi
            DEVICE_SERIAL="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            EXTRA_FLOWS+=("$1")
            shift
            ;;
    esac
done

if ! command -v adb >/dev/null 2>&1; then
    echo "Error: adb not found in PATH." >&2
    exit 1
fi

if ! command -v maestro >/dev/null 2>&1; then
    echo "Error: maestro CLI not found in PATH (checked \$HOME/.maestro/bin)." >&2
    echo "Install with: curl -Ls \"https://get.maestro.mobile.dev\" | bash" >&2
    exit 1
fi

if [[ -z "$DEVICE_SERIAL" ]]; then
    DEVICE_SERIAL="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
fi

if [[ -z "$DEVICE_SERIAL" ]]; then
    echo "Error: No online ADB device detected. Connect a device or set ANDROID_SERIAL." >&2
    adb devices -l >&2
    exit 1
fi

if ! adb -s "$DEVICE_SERIAL" get-state >/dev/null 2>&1; then
    echo "Error: ADB device '$DEVICE_SERIAL' is not reachable." >&2
    exit 1
fi

MAESTRO_VERSION="$(maestro --version 2>/dev/null | tail -n 1 | tr -d '\r')"
DEVICE_MODEL="$(adb -s "$DEVICE_SERIAL" shell getprop ro.product.model | tr -d '\r')"
ANDROID_VERSION="$(adb -s "$DEVICE_SERIAL" shell getprop ro.build.version.release | tr -d '\r')"
PKG_INFO="$(adb -s "$DEVICE_SERIAL" shell "dumpsys package $APP_ID | grep -E 'versionName|versionCode' | head -n 2" | tr -d '\r' | xargs || true)"

if [[ -z "$PKG_INFO" ]]; then
    echo "Error: $APP_ID is not installed on $DEVICE_SERIAL ($DEVICE_MODEL)." >&2
    exit 1
fi

TIMESTAMP="$(date +%Y%m%d_%H%M%S)"
OUTPUT_DIR="$REPO_ROOT/app/build/maestro-qa/$TIMESTAMP"
mkdir -p "$OUTPUT_DIR"

# Preserve original IME so 04_ime_smoke_check can safely activate CueKey IME and restore afterward
ORIGINAL_IME="$(adb -s "$DEVICE_SERIAL" shell settings get secure default_input_method | tr -d '\r')"
IME_SWITCHED=0

cleanup() {
    if [[ "$IME_SWITCHED" -eq 1 && -n "$ORIGINAL_IME" && "$ORIGINAL_IME" != "null" ]]; then
        adb -s "$DEVICE_SERIAL" shell ime set "$ORIGINAL_IME" >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT

if [[ ${#EXTRA_FLOWS[@]} -gt 0 ]]; then
    FLOW_LIST=("${EXTRA_FLOWS[@]}")
else
    FLOW_LIST=(
        "$FLOW_DIR/01_app_launch_and_tabs.yaml"
        "$FLOW_DIR/02_voice_and_model_controls.yaml"
        "$FLOW_DIR/03_appearance_update_and_qr.yaml"
        "$FLOW_DIR/04_ime_smoke_check.yaml"
    )
fi

echo "============================================================"
echo "CueKey Android Maestro E2E QA"
echo "  Maestro Version : $MAESTRO_VERSION"
echo "  Device          : $DEVICE_SERIAL ($DEVICE_MODEL, Android $ANDROID_VERSION)"
echo "  Target App      : $APP_ID ($PKG_INFO)"
echo "  Output Dir      : $OUTPUT_DIR"
echo "============================================================"

SUITE_START="$(date +%s)"
PASSED_FLOWS=()
FAILED_FLOWS=()
RESULTS_LINES=()
FLOW_INDEX=0

for flow_path in "${FLOW_LIST[@]}"; do
    FLOW_INDEX=$((FLOW_INDEX + 1))
    flow_name="$(basename "$flow_path")"
    flow_stem="${flow_name%.yaml}"
    flow_out="$OUTPUT_DIR/$flow_stem"
    mkdir -p "$flow_out"

    # Activate CueKey IME specifically for the IME smoke check if enabled on device
    if [[ "$flow_name" == *"ime_smoke_check"* ]]; then
        if adb -s "$DEVICE_SERIAL" shell ime list -s | tr -d '\r' | grep -qx "$CUEKEY_IME"; then
            if [[ "$ORIGINAL_IME" != "$CUEKEY_IME" ]]; then
                adb -s "$DEVICE_SERIAL" shell ime set "$CUEKEY_IME" >/dev/null 2>&1 || true
                IME_SWITCHED=1
            fi
        fi
    fi

    echo ""
    echo ">>> Running $flow_name ..."
    flow_start="$(date +%s)"

    DRIVER_ARGS=()
    if [[ "$FLOW_INDEX" -gt 1 ]]; then
        DRIVER_ARGS+=(--no-reinstall-driver)
    fi

    if maestro test \
        --device "$DEVICE_SERIAL" \
        ${DRIVER_ARGS[@]+"${DRIVER_ARGS[@]}"} \
        --test-output-dir "$flow_out" \
        --format HTML \
        --output "$flow_out/report.html" \
        "$flow_path"; then
        flow_end="$(date +%s)"
        elapsed=$((flow_end - flow_start))
        PASSED_FLOWS+=("$flow_name")
        RESULTS_LINES+=("  [PASS] $flow_name (${elapsed}s)")
    else
        flow_end="$(date +%s)"
        elapsed=$((flow_end - flow_start))
        FAILED_FLOWS+=("$flow_name")
        RESULTS_LINES+=("  [FAIL] $flow_name (${elapsed}s)")
    fi
done

SUITE_END="$(date +%s)"
TOTAL_ELAPSED=$((SUITE_END - SUITE_START))

echo ""
echo "============================================================"
echo "CueKey Maestro E2E Summary (${#PASSED_FLOWS[@]}/${#FLOW_LIST[@]} PASSED, ${TOTAL_ELAPSED}s total)"
for line in "${RESULTS_LINES[@]}"; do
    echo "$line"
done
echo "Screenshots & Reports: $OUTPUT_DIR"
find "$OUTPUT_DIR" -name "*.png" | sort | sed 's/^/  - /'
echo "============================================================"

if [[ ${#FAILED_FLOWS[@]} -gt 0 ]]; then
    exit 1
fi
