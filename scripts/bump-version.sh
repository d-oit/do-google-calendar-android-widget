#!/usr/bin/env bash
# ==============================================================================
# scripts/bump-version.sh: Android SemVer 2.0.0 & Monotonic VERSION_CODE Manager
#
# Usage:
#   bash scripts/bump-version.sh <major|minor|patch|prerelease|promote> [options]
#
# Options:
#   --label <name>      Pre-release identifier prefix for 'prerelease' (default: rc)
#   --update-changelog  Promote ## [Unreleased] entries into ## [<new_version>] and update compare links
#   --commit            Create a Conventional Commit on main or hotfix/* (requires clean Git tree)
#   --tag               Create an annotated Git tag v<new_version> (implies --commit when changes exist)
#   --allow-dirty       Bypass clean Git working tree check for --commit / --tag
#   --dry-run           Preview version and Git actions without modifying files
# ==============================================================================

set -euo pipefail

BUMP_TYPE="${1:-}"
PRERELEASE_LABEL="rc"
DRY_RUN=false
UPDATE_CHANGELOG=false
DO_COMMIT=false
DO_TAG=false
ALLOW_DIRTY=false

if [ -z "$BUMP_TYPE" ]; then
    echo "Usage: bash scripts/bump-version.sh <major|minor|patch|prerelease|promote> [--label rc] [--update-changelog] [--commit] [--tag] [--dry-run]" >&2
    exit 1
fi

shift || true
while [ $# -gt 0 ]; do
    case "$1" in
        --dry-run) DRY_RUN=true ;;
        --update-changelog) UPDATE_CHANGELOG=true ;;
        --commit) DO_COMMIT=true ;;
        --tag) DO_TAG=true; DO_COMMIT=true ;;
        --allow-dirty) ALLOW_DIRTY=true ;;
        --label)
            shift
            if [ $# -eq 0 ] || [ -z "${1:-}" ]; then
                echo "ERROR: --label requires a value (e.g. alpha, beta, rc)." >&2
                exit 1
            fi
            PRERELEASE_LABEL="$1"
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
    shift || true
done

if ! [[ "$PRERELEASE_LABEL" =~ ^[A-Za-z][0-9A-Za-z-]*$ ]]; then
    echo "ERROR: Invalid --label '$PRERELEASE_LABEL'. Expected alphanumeric identifier (e.g. alpha, beta, rc)." >&2
    exit 1
fi

VERSION_FILE="version.properties"
if [ ! -f "$VERSION_FILE" ]; then
    echo "ERROR: $VERSION_FILE not found in $(pwd)" >&2
    exit 1
fi

VERSION_MAJOR=$(grep -E '^VERSION_MAJOR=' "$VERSION_FILE" | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_MINOR=$(grep -E '^VERSION_MINOR=' "$VERSION_FILE" | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PATCH=$(grep -E '^VERSION_PATCH=' "$VERSION_FILE" | cut -d'=' -f2 | tr -d '[:space:]')
VERSION_PRERELEASE=$(grep -E '^VERSION_PRERELEASE=' "$VERSION_FILE" | cut -d'=' -f2- | tr -d '[:space:]' || true)
VERSION_CODE=$(grep -E '^VERSION_CODE=' "$VERSION_FILE" | cut -d'=' -f2 | tr -d '[:space:]')
GITHUB_REPOSITORY=$(grep -E '^GITHUB_REPOSITORY=' "$VERSION_FILE" | cut -d'=' -f2- | tr -d '\r' || true)

if ! [[ "$VERSION_MAJOR" =~ ^[0-9]+$ && "$VERSION_MINOR" =~ ^[0-9]+$ && "$VERSION_PATCH" =~ ^[0-9]+$ && "$VERSION_CODE" =~ ^[1-9][0-9]*$ ]]; then
    echo "ERROR: Invalid version.properties values." >&2
    exit 1
fi

if [ -n "$VERSION_PRERELEASE" ] && ! [[ "$VERSION_PRERELEASE" =~ ^[0-9A-Za-z.-]+$ ]]; then
    echo "ERROR: Invalid VERSION_PRERELEASE value '$VERSION_PRERELEASE'." >&2
    exit 1
fi

OLD_BASE="${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH}"
OLD_VERSION="$OLD_BASE"
if [ -n "$VERSION_PRERELEASE" ]; then
    OLD_VERSION="${OLD_BASE}-${VERSION_PRERELEASE}"
fi

NEW_MAJOR=$VERSION_MAJOR
NEW_MINOR=$VERSION_MINOR
NEW_PATCH=$VERSION_PATCH
NEW_PRERELEASE=""
# Android VERSION_CODE must strictly increase monotonically for every build
NEW_CODE=$((VERSION_CODE + 1))

case "$BUMP_TYPE" in
    major)
        NEW_MAJOR=$((VERSION_MAJOR + 1))
        NEW_MINOR=0
        NEW_PATCH=0
        ;;
    minor)
        NEW_MINOR=$((VERSION_MINOR + 1))
        NEW_PATCH=0
        ;;
    patch)
        NEW_PATCH=$((VERSION_PATCH + 1))
        ;;
    prerelease)
        if [ -n "$VERSION_PRERELEASE" ] && [[ "$VERSION_PRERELEASE" =~ ^([A-Za-z][0-9A-Za-z-]*)\.([0-9]+)$ ]]; then
            CURRENT_LABEL="${BASH_REMATCH[1]}"
            CURRENT_NUM="${BASH_REMATCH[2]}"
            if [ "$CURRENT_LABEL" = "$PRERELEASE_LABEL" ]; then
                NEW_PRERELEASE="${PRERELEASE_LABEL}.$((CURRENT_NUM + 1))"
            else
                NEW_PRERELEASE="${PRERELEASE_LABEL}.1"
            fi
        else
            # Starting a new pre-release cycle defaults to next patch unless already pre-release
            if [ -z "$VERSION_PRERELEASE" ]; then
                NEW_PATCH=$((VERSION_PATCH + 1))
            fi
            NEW_PRERELEASE="${PRERELEASE_LABEL}.1"
        fi
        ;;
    promote)
        if [ -z "$VERSION_PRERELEASE" ]; then
            echo "ERROR: Current version v${OLD_VERSION} is already a stable release (VERSION_PRERELEASE is empty)." >&2
            exit 1
        fi
        NEW_PRERELEASE=""
        ;;
    *)
        echo "ERROR: Invalid bump type '$BUMP_TYPE'. Expected major, minor, patch, prerelease, or promote." >&2
        exit 1
        ;;
esac

NEW_BASE="${NEW_MAJOR}.${NEW_MINOR}.${NEW_PATCH}"
NEW_VERSION="$NEW_BASE"
if [ -n "$NEW_PRERELEASE" ]; then
    NEW_VERSION="${NEW_BASE}-${NEW_PRERELEASE}"
fi
NEW_TAG="v${NEW_VERSION}"
TODAY=$(date -u +%Y-%m-%d)

# Trunk-based Git safety checks when --commit or --tag is requested
if [ "$DO_COMMIT" = true ] || [ "$DO_TAG" = true ]; then
    if ! command -v git >/dev/null 2>&1 || ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
        echo "ERROR: --commit/--tag requires running inside a Git repository." >&2
        exit 1
    fi
    CURRENT_BRANCH=$(git rev-parse --abbrev-ref HEAD)
    if [[ "$CURRENT_BRANCH" != "main" && "$CURRENT_BRANCH" != hotfix/* ]]; then
        echo "ERROR: Releases must be cut from 'main' or a 'hotfix/*' branch (current branch: '$CURRENT_BRANCH')." >&2
        exit 1
    fi
    if [ "$ALLOW_DIRTY" = false ] && [ -n "$(git status --porcelain)" ]; then
        echo "ERROR: Git working tree is not clean. Commit or stash changes first (or pass --allow-dirty)." >&2
        exit 1
    fi
    if [ "$DO_TAG" = true ] && git rev-parse -q --verify "refs/tags/${NEW_TAG}" >/dev/null 2>&1; then
        echo "ERROR: Git tag '${NEW_TAG}' already exists." >&2
        exit 1
    fi
fi

echo "Current version : v${OLD_VERSION} (VERSION_CODE=${VERSION_CODE})"
echo "Next version    : ${NEW_TAG} (VERSION_CODE=${NEW_CODE})"

if [ "$DRY_RUN" = true ]; then
    echo "[dry-run] Would update ${VERSION_FILE} -> ${NEW_TAG} (VERSION_CODE=${NEW_CODE})."
    if [ "$UPDATE_CHANGELOG" = true ]; then
        echo "[dry-run] Would promote CHANGELOG.md [Unreleased] entries into [${NEW_VERSION}] - ${TODAY}."
    fi
    if [ "$DO_COMMIT" = true ]; then
        echo "[dry-run] Would commit: chore(release): prepare ${NEW_TAG} (versionCode ${NEW_CODE})"
    fi
    if [ "$DO_TAG" = true ]; then
        echo "[dry-run] Would create annotated tag: ${NEW_TAG}"
    fi
    exit 0
fi

cat > "$VERSION_FILE" <<EOF
# Single source of truth for Semantic Versioning (SemVer 2.0.0) for d.o.it Agenda Widget.
# versionName is composed as \${VERSION_MAJOR}.\${VERSION_MINOR}.\${VERSION_PATCH}
# (with -\${VERSION_PRERELEASE} appended when VERSION_PRERELEASE is non-empty).
# VERSION_CODE must strictly increase monotonically for every Android release build.
VERSION_MAJOR=${NEW_MAJOR}
VERSION_MINOR=${NEW_MINOR}
VERSION_PATCH=${NEW_PATCH}
VERSION_PRERELEASE=${NEW_PRERELEASE}
VERSION_CODE=${NEW_CODE}

# Optional GitHub repository slug (owner/repo) for in-app HTTPS GitHub Releases update checks.
# Leave blank locally to disable network checks; GitHub Actions release builds auto-inject github.repository.
GITHUB_REPOSITORY=${GITHUB_REPOSITORY}
EOF

echo "Updated ${VERSION_FILE} -> ${NEW_TAG} (VERSION_CODE=${NEW_CODE})."

if [ "$UPDATE_CHANGELOG" = true ] && [ -f "CHANGELOG.md" ]; then
    python3 - "$OLD_VERSION" "$NEW_VERSION" "$TODAY" "$GITHUB_REPOSITORY" <<'PY'
import re
import sys

old_version = sys.argv[1]
new_version = sys.argv[2]
today = sys.argv[3]
repo_slug = sys.argv[4].strip() or "OWNER/REPO"

with open("CHANGELOG.md", "r", encoding="utf-8") as fh:
    content = fh.read()

if f"## [{new_version}]" in content:
    print(f"Skipped CHANGELOG.md update (section [{new_version}] already exists).")
    sys.exit(0)

unreleased_pattern = re.compile(r"(## \[Unreleased\]\r?\n)(.*?)(?=\r?\n## \[|\Z)", re.DOTALL)
match = unreleased_pattern.search(content)
if not match:
    print("Skipped CHANGELOG.md update (## [Unreleased] marker not found).")
    sys.exit(0)

unreleased_body = match.group(2).strip()
if not unreleased_body:
    unreleased_body = "### Changed\n- Maintenance and version bump release."

promoted_section = (
    "## [Unreleased]\n\n"
    f"## [{new_version}] - {today}\n\n"
    f"{unreleased_body}\n"
)
content = content[:match.start()] + promoted_section + content[match.end():]

# Update Keep-a-Changelog compare links at the bottom
unreleased_link_re = re.compile(r"^\[Unreleased\]:\s*https://github\.com/([^/]+/[^/]+)/compare/v[^\s]+\.\.\.HEAD\s*$", re.MULTILINE)
link_match = unreleased_link_re.search(content)
if link_match:
    detected_slug = link_match.group(1) if repo_slug == "OWNER/REPO" else repo_slug
    new_links = (
        f"[Unreleased]: https://github.com/{detected_slug}/compare/v{new_version}...HEAD\n"
        f"[{new_version}]: https://github.com/{detected_slug}/compare/v{old_version}...v{new_version}"
    )
    content = unreleased_link_re.sub(new_links, content, count=1)

with open("CHANGELOG.md", "w", encoding="utf-8") as fh:
    fh.write(content)
print(f"Promoted CHANGELOG.md [Unreleased] entries into [{new_version}] - {today}.")
PY
fi

if [ "$DO_COMMIT" = true ]; then
    git add "$VERSION_FILE"
    if [ "$UPDATE_CHANGELOG" = true ] && [ -f "CHANGELOG.md" ]; then
        git add CHANGELOG.md
    fi
    git commit -m "chore(release): prepare ${NEW_TAG} (versionCode ${NEW_CODE})"
    echo "Created release commit for ${NEW_TAG}."
fi

if [ "$DO_TAG" = true ]; then
    git tag -a "${NEW_TAG}" -m "Release ${NEW_TAG} (versionCode ${NEW_CODE})"
    echo "Created annotated tag ${NEW_TAG}."
    echo "Next steps: run 'bash harness.sh', then push with: git push origin HEAD && git push origin ${NEW_TAG}"
else
    echo "Next steps: review git diff, run 'bash harness.sh', commit, and tag ${NEW_TAG}."
fi
