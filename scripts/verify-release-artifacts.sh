#!/usr/bin/env bash
# ==============================================================================
# scripts/verify-release-artifacts.sh: Android APK/AAB Signature, Metadata &
# Checksum Verification Gate
#
# Usage:
#   bash scripts/verify-release-artifacts.sh [--dir release-artifacts] [--mode signed-release|debug-fallback] [--require-tools]
# ==============================================================================

set -euo pipefail

ARTIFACT_DIR="release-artifacts"
SIGNING_MODE="signed-release"
REQUIRE_TOOLS=false
EXPECTED_APP_ID="com.aistudio.calendarwidget.xrqmpz"

while [ $# -gt 0 ]; do
    case "$1" in
        --dir)
            shift
            ARTIFACT_DIR="${1:-}"
            ;;
        --mode)
            shift
            SIGNING_MODE="${1:-}"
            ;;
        --app-id)
            shift
            EXPECTED_APP_ID="${1:-}"
            ;;
        --require-tools)
            REQUIRE_TOOLS=true
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
    shift || true
done

if [ ! -d "$ARTIFACT_DIR" ]; then
    echo "ERROR: Artifact directory '$ARTIFACT_DIR' does not exist." >&2
    exit 1
fi

if [ ! -f "version.properties" ]; then
    echo "ERROR: version.properties not found in $(pwd)." >&2
    exit 1
fi

VERSION_MAJOR=$(grep -E '^VERSION_MAJOR=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_MINOR=$(grep -E '^VERSION_MINOR=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PATCH=$(grep -E '^VERSION_PATCH=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PRERELEASE=$(grep -E '^VERSION_PRERELEASE=' version.properties | cut -d'=' -f2- | tr -d '[:space:]' || true)
VERSION_CODE=$(grep -E '^VERSION_CODE=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')

EXPECTED_VERSION="${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH}"
if [ -n "$VERSION_PRERELEASE" ]; then
    EXPECTED_VERSION="${EXPECTED_VERSION}-${VERSION_PRERELEASE}"
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
APKSIGNER=""
AAPT2=""
if [ -n "$SDK_ROOT" ] && [ -d "$SDK_ROOT/build-tools" ]; then
    while IFS= read -r tools_dir; do
        if [ -d "$tools_dir" ] && [ -x "$tools_dir/apksigner" ] && [ -x "$tools_dir/aapt2" ]; then
            if "$tools_dir/apksigner" version >/dev/null 2>&1 && "$tools_dir/aapt2" version >/dev/null 2>&1; then
                APKSIGNER="$tools_dir/apksigner"
                AAPT2="$tools_dir/aapt2"
                break
            fi
        fi
    done < <(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -Vr || true)
fi

if [ "$REQUIRE_TOOLS" = true ] && { [ -z "$APKSIGNER" ] || [ -z "$AAPT2" ]; }; then
    echo "ERROR: apksigner or aapt2 not found under ANDROID_HOME/ANDROID_SDK_ROOT ($SDK_ROOT)." >&2
    if [ -n "$SDK_ROOT" ] && [ -d "$SDK_ROOT/build-tools" ]; then
        ls -la "$SDK_ROOT/build-tools" >&2 || true
    fi
    exit 1
fi

REPORT_FILE="${ARTIFACT_DIR}/verification-report.txt"
: > "$REPORT_FILE"

log_report() {
    echo "$1" | tee -a "$REPORT_FILE"
}

log_report "=== Android Release Artifact Verification Report ==="
log_report "Timestamp (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)"
log_report "Expected App ID : ${EXPECTED_APP_ID}"
log_report "Expected Version: ${EXPECTED_VERSION} (versionCode=${VERSION_CODE})"
log_report "Signing Mode    : ${SIGNING_MODE}"
log_report ""

APK_COUNT=0
while IFS= read -r apk; do
    APK_COUNT=$((APK_COUNT + 1))
    log_report "--- APK Check: $(basename "$apk") ---"
    if [ ! -s "$apk" ]; then
        echo "ERROR: APK '$apk' is empty." >&2
        exit 1
    fi

    if [ -n "$APKSIGNER" ]; then
        "$APKSIGNER" verify --verbose --print-certs "$apk" 2>&1 | tee -a "$REPORT_FILE"
    else
        log_report "WARN: apksigner unavailable; skipped v1/v2/v3 signature verification."
    fi

    if [ -n "$AAPT2" ]; then
        BADGING=$("$AAPT2" dump badging "$apk")
        PKG_LINE=""
        while IFS= read -r line; do
            if [[ "$line" == package:* ]]; then
                PKG_LINE="$line"
                break
            fi
        done <<< "$BADGING"
        if [ -z "$PKG_LINE" ]; then
            PKG_LINE="${BADGING%%$'\n'*}"
        fi
        log_report "aapt2 badging: $PKG_LINE"
        if ! echo "$PKG_LINE" | grep -q "name='${EXPECTED_APP_ID}'"; then
            echo "ERROR: APK package name does not match '${EXPECTED_APP_ID}' in $apk" >&2
            exit 1
        fi
        if ! echo "$PKG_LINE" | grep -q "versionCode='${VERSION_CODE}'"; then
            echo "ERROR: APK versionCode does not match '${VERSION_CODE}' in $apk" >&2
            exit 1
        fi
        if ! echo "$PKG_LINE" | grep -q "versionName='${EXPECTED_VERSION}'"; then
            echo "ERROR: APK versionName does not match '${EXPECTED_VERSION}' in $apk" >&2
            exit 1
        fi
    else
        log_report "WARN: aapt2 unavailable; skipped APK manifest badging parity check."
    fi
    if command -v python3 >/dev/null 2>&1; then
        python3 - "$apk" "$REPORT_FILE" <<'PY'
import sys
import zipfile

apk_path, report_path = sys.argv[1], sys.argv[2]
required_descriptors = [
    b"Lcom/example/CalendarApp;",
    b"Lcom/example/MainActivity;",
    b"Lcom/example/widget/CalendarAgendaWidgetProvider;",
    b"Lcom/example/widget/CalendarGlanceWidgetReceiver;",
]

with zipfile.ZipFile(apk_path, "r") as zf:
    dex_names = sorted(name for name in zf.namelist() if name.startswith("classes") and name.endswith(".dex"))
    if not dex_names:
        print(f"ERROR: APK '{apk_path}' contains no classes*.dex files.", file=sys.stderr)
        sys.exit(1)

    found = {desc: [] for desc in required_descriptors}
    for dex_name in dex_names:
        dex_bytes = zf.read(dex_name)
        for desc in required_descriptors:
            if desc in dex_bytes:
                found[desc].append(dex_name)

missing = [desc.decode("utf-8") for desc, hits in found.items() if not hits]
summary = f"DEX entrypoint check ({len(dex_names)} dex file(s)): missing={missing if missing else 'none'}"
print(summary)
with open(report_path, "a", encoding="utf-8") as rf:
    rf.write(summary + "\n")

if missing:
    print(
        f"ERROR: APK '{apk_path}' is missing required DEX entrypoint class(es): {', '.join(missing)}. "
        "Re-run dexing cleanly (e.g. gradle :app:dexBuilderDebug --rerun-tasks).",
        file=sys.stderr,
    )
    sys.exit(1)
PY
    else
        log_report "WARN: python3 unavailable; skipped APK DEX entrypoint verification."
    fi
    log_report ""
done < <(find "$ARTIFACT_DIR" -maxdepth 1 -name '*.apk' | sort)

if [ "$APK_COUNT" -eq 0 ]; then
    echo "ERROR: No .apk files found in '$ARTIFACT_DIR'." >&2
    exit 1
fi

AAB_COUNT=0
while IFS= read -r aab; do
    AAB_COUNT=$((AAB_COUNT + 1))
    log_report "--- AAB Check: $(basename "$aab") ---"
    if [ ! -s "$aab" ]; then
        echo "ERROR: AAB '$aab' is empty." >&2
        exit 1
    fi
    if command -v jarsigner >/dev/null 2>&1; then
        if ! jarsigner -verify -certs "$aab" 2>&1 | tee -a "$REPORT_FILE"; then
            echo "ERROR: jarsigner failed to verify AAB '$aab'." >&2
            exit 1
        fi
    else
        log_report "WARN: jarsigner unavailable; skipped AAB signature check."
    fi
    log_report ""
done < <(find "$ARTIFACT_DIR" -maxdepth 1 -name '*.aab' | sort)

if [ "$SIGNING_MODE" = "signed-release" ]; then
    if [ "$AAB_COUNT" -eq 0 ]; then
        echo "ERROR: signed-release mode requires at least one .aab artifact." >&2
        exit 1
    fi
    MAPPING_FILE=$(find "$ARTIFACT_DIR" -maxdepth 1 -name '*-mapping.txt' | head -n 1 || true)
    if [ -z "$MAPPING_FILE" ] || [ ! -s "$MAPPING_FILE" ]; then
        echo "ERROR: signed-release mode requires a non-empty R8 mapping.txt artifact." >&2
        exit 1
    fi
    log_report "--- R8 Mapping Check: $(basename "$MAPPING_FILE") ($(wc -l < "$MAPPING_FILE") lines) ---"
    log_report ""
fi

log_report "Verification checks passed. Generating SHA-256 checksums..."

(
    cd "$ARTIFACT_DIR"
    rm -f checksums-sha256.txt
    sha256sum * > checksums-sha256.txt
    sha256sum -c checksums-sha256.txt
)

echo "Verification completed successfully."
