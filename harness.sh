#!/usr/bin/env bash
# ==============================================================================
# harness.sh: Automated Verification Harness for d.o.it Agenda Widget
# ==============================================================================

set -e

STATIC_ONLY=false
if [ "${1:-}" = "--static-only" ]; then
    STATIC_ONLY=true
fi

GREEN='\033[0;32m'
RED='\033[0;31m'
BLUE='\033[0;34m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

echo -e "${BLUE}======================================================${NC}"
echo -e "${BLUE}  Starting d.o.it Agenda Widget Verification Harness  ${NC}"
echo -e "${BLUE}======================================================${NC}"

# 1. Check workspace prerequisites
echo -e "\n${YELLOW}[1/4] Checking project structure...${NC}"
REQUIRED_FILES=(
    "app/build.gradle.kts"
    "app/src/main/AndroidManifest.xml"
    "app/src/main/java/com/example/MainActivity.kt"
    "app/src/main/java/com/example/util/AppLogger.kt"
    "app/src/main/java/com/example/data/model/OperationResult.kt"
    "app/src/main/java/com/example/widget/CalendarAgendaWidgetProvider.kt"
    "app/src/main/java/com/example/widget/CalendarGlanceWidget.kt"
    "app/src/main/java/com/example/widget/CalendarGlanceWidgetReceiver.kt"
    "app/src/main/java/com/example/worker/CalendarSyncWorker.kt"
    "app/src/main/java/com/example/worker/CalendarSyncScheduler.kt"
    "app/src/main/res/xml/locales_config.xml"
    "app/src/main/res/values/strings.xml"
    "app/src/main/res/values-es/strings.xml"
    "app/src/main/res/values-fr/strings.xml"
    "app/src/main/res/values-de/strings.xml"
    "version.properties"
    "scripts/bump-version.sh"
    "scripts/e2e-verify-ui.py"
    "scripts/verify-release-artifacts.sh"
    "scripts/dora-metrics.py"
    "README.md"
    "CONTRIBUTING.md"
    "SECURITY.md"
    "PRIVACY.md"
    "LICENSE"
    "CHANGELOG.md"
    "docs/RELEASE.md"
    "docs/TESTING.md"
    "docs/DORA.md"
    ".github/CODEOWNERS"
    ".github/skills/android-release-ops/SKILL.md"
    ".github/workflows/ci.yml"
    ".github/workflows/release.yml"
    ".github/workflows/security.yml"
    ".github/workflows/dora-metrics.yml"
    "product.md"
    "tasks.md"
    "AGENTS.md"
)

for file in "${REQUIRED_FILES[@]}"; do
    if [ ! -f "$file" ]; then
        echo -e "${RED}ERROR: Missing required file: $file${NC}"
        exit 1
    fi
done
echo -e "${GREEN}✓ All core and release governance files present.${NC}"

# 2. Static Safety & Quality Gates
echo -e "\n${YELLOW}[2/4] Running static safety, versioning & logging checks...${NC}"

# Validate version.properties SemVer fields and CHANGELOG.md parity
VERSION_MAJOR=$(grep -E '^VERSION_MAJOR=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_MINOR=$(grep -E '^VERSION_MINOR=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PATCH=$(grep -E '^VERSION_PATCH=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PRERELEASE=$(grep -E '^VERSION_PRERELEASE=' version.properties | cut -d'=' -f2- | tr -d '[:space:]' || true)
VERSION_CODE=$(grep -E '^VERSION_CODE=' version.properties | cut -d'=' -f2 | tr -d '[:space:]')
if ! [[ "$VERSION_MAJOR" =~ ^[0-9]+$ && "$VERSION_MINOR" =~ ^[0-9]+$ && "$VERSION_PATCH" =~ ^[0-9]+$ && "$VERSION_CODE" =~ ^[1-9][0-9]*$ ]]; then
    echo -e "${RED}ERROR: Invalid version.properties values (got ${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH} code=${VERSION_CODE})${NC}"
    exit 1
fi
if [ -n "$VERSION_PRERELEASE" ] && ! [[ "$VERSION_PRERELEASE" =~ ^[0-9A-Za-z.-]+$ ]]; then
    echo -e "${RED}ERROR: Invalid VERSION_PRERELEASE in version.properties: ${VERSION_PRERELEASE}${NC}"
    exit 1
fi
BASE_SEMVER="${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH}"
FULL_SEMVER="$BASE_SEMVER"
if [ -n "$VERSION_PRERELEASE" ]; then
    FULL_SEMVER="${BASE_SEMVER}-${VERSION_PRERELEASE}"
fi
if ! grep -Eq "^## \[(${FULL_SEMVER}|${BASE_SEMVER})\]" CHANGELOG.md; then
    echo -e "${RED}ERROR: CHANGELOG.md is missing a release heading for [${FULL_SEMVER}] or [${BASE_SEMVER}]${NC}"
    exit 1
fi
echo -e "${GREEN}✓ Version metadata & CHANGELOG parity valid: v${FULL_SEMVER} (versionCode=${VERSION_CODE}).${NC}"

MOCK_MATCHES=$(grep -rn --exclude-dir=.gradle --exclude-dir=build --exclude-dir=.git --exclude="tasks.md" --exclude="product.md" --exclude="AGENTS.md" --exclude="implementation_plan.md" --exclude="harness.sh" --exclude="TESTING.md" "generateSeedEvents" . || true)
if [ -n "$MOCK_MATCHES" ]; then
    echo -e "${RED}ERROR: Found forbidden seed mockup data references:${NC}"
    echo "$MOCK_MATCHES"
    exit 1
fi

STACKTRACE_MATCHES=$(grep -rn "printStackTrace(" app/src/main || true)
if [ -n "$STACKTRACE_MATCHES" ]; then
    echo -e "${RED}ERROR: Found raw printStackTrace() calls (use AppLogger instead):${NC}"
    echo "$STACKTRACE_MATCHES"
    exit 1
fi

SILENT_THROWABLE_MATCHES=$(grep -rn "catch (_: Throwable)" app/src/main || true)
if [ -n "$SILENT_THROWABLE_MATCHES" ]; then
    echo -e "${RED}ERROR: Found silent catch (_: Throwable) blocks (use specific exceptions + AppLogger):${NC}"
    echo "$SILENT_THROWABLE_MATCHES"
    exit 1
fi

API_KEY_MATCHES=$(grep -rnE "AIza[0-9A-Za-z_-]{35}" app/src || true)
if [ -n "$API_KEY_MATCHES" ]; then
    echo -e "${RED}ERROR: Found potential hardcoded Google API key:${NC}"
    echo "$API_KEY_MATCHES"
    exit 1
fi

RAW_LOG_MATCHES=$(grep -rnE "android\.util\.Log\." app/src/main --exclude="AppLogger.kt" || true)
if [ -n "$RAW_LOG_MATCHES" ]; then
    echo -e "${RED}ERROR: Found raw android.util.Log calls outside AppLogger.kt (use AppLogger instead):${NC}"
    echo "$RAW_LOG_MATCHES"
    exit 1
fi

if grep -qE "READ_EXTERNAL_STORAGE|READ_MEDIA_IMAGES|READ_MEDIA_VIDEO" app/src/main/AndroidManifest.xml; then
    echo -e "${RED}ERROR: Prohibited broad storage/media permissions declared in AndroidManifest.xml${NC}"
    exit 1
fi

for local_apk in ".build-outputs/app-debug.apk" "app/build/outputs/apk/debug/app-debug.apk"; do
    if [ -f "$local_apk" ] && command -v python3 >/dev/null 2>&1; then
        python3 - "$local_apk" <<'PY'
import sys, zipfile
apk = sys.argv[1]
required = [b"Lcom/example/CalendarApp;", b"Lcom/example/MainActivity;"]
with zipfile.ZipFile(apk, "r") as zf:
    dexes = [n for n in zf.namelist() if n.startswith("classes") and n.endswith(".dex")]
    present = {r: any(r in zf.read(d) for d in dexes) for r in required}
missing = [r.decode() for r, ok in present.items() if not ok]
if missing:
    print(f"ERROR: {apk} is missing required DEX class(es): {', '.join(missing)}. Run 'gradle :app:dexBuilderDebug --rerun-tasks' before compile_applet.", file=sys.stderr)
    sys.exit(1)
PY
    fi
done
echo -e "${GREEN}✓ Static safety, Play policy, zero-mockup, i18n, and logging checks passed.${NC}"

if [ "$STATIC_ONLY" = true ]; then
    echo -e "\n${GREEN}✓ Static-only verification completed successfully.${NC}"
    exit 0
fi

# 3. Compile and Run Unit Tests
echo -e "\n${YELLOW}[3/4] Running Kotlin Compilation & Robolectric Test Suite...${NC}"
gradle :app:compileDebugKotlin :app:testDebugUnitTest

# 4. Run Android Lint
echo -e "\n${YELLOW}[4/4] Running Android Lint checks...${NC}"
gradle :app:lintDebug

echo -e "\n${GREEN}======================================================${NC}"
echo -e "${GREEN}  ✓ All Harness Verification Gates Passed Successfully!${NC}"
echo -e "${GREEN}======================================================${NC}"
