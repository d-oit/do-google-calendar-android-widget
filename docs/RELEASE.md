# Release Management Playbook

This document defines the standardized Android & GitHub release lifecycle for **d.o.it Agenda Widget**, using **Trunk-Based Development on `main`**, strict monotonic Android `versionCode` management, and **Draft GitHub Releases** with SHA-256 checksums and build provenance attestations.

---

## 1. Versioning Policy (SemVer 2.0.0 + Monotonic Android `versionCode`)

Version metadata is managed in a single source of truth at the repository root: `version.properties`.

```properties
VERSION_MAJOR=0
VERSION_MINOR=2
VERSION_PATCH=0
VERSION_PRERELEASE=
VERSION_CODE=2
GITHUB_REPOSITORY=
```

- **Pre-1.0 (`0.x.y`)**: Feature iteration and stabilization (`0.1.0`, `0.2.0`, `0.2.1`).
- **Production (`1.0.0+`)**:
  - `MAJOR`: Incompatible behavioral or storage changes.
  - `MINOR`: Backwards-compatible features or widget capabilities.
  - `PATCH`: Backwards-compatible bug fixes and reliability patches.
- **`VERSION_PRERELEASE`**: Optional SemVer pre-release suffix (e.g., `rc.1`, `beta.2`). Leave empty for stable releases.
- **`VERSION_CODE`**: Strictly monotonically increasing positive integer (`1`, `2`, `3`, ...) required by Android and Google Play for every uploaded build—including pre-releases and hotfixes.
- **`GITHUB_REPOSITORY`**: Optional `owner/repo` slug embedded into `BuildConfig.GITHUB_REPOSITORY` for the user-initiated HTTPS **Check for Updates** button in the in-app About sheet. Leave blank locally if desired; GitHub Actions release builds automatically inject `${{ github.repository }}`.
- **Git Tag Format**: Annotated tags `v<MAJOR>.<MINOR>.<PATCH>` (or pre-release `v<MAJOR>.<MINOR>.<PATCH>-rc.1`).

The Release workflow enforces strict parity across the Git tag, `version.properties`, and `CHANGELOG.md`, and verifies that tag pushes come from `main` or a `hotfix/*` branch. Release builds enable R8 code minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`), and signed releases archive `agenda-widget-<version>-mapping.txt` for crash deobfuscation.

---

## 2. Branching & Trunk-Based Release Strategy

- **`main` (Trunk)**: Always releasable; protected by CI (`ci.yml`), CodeQL (`security.yml`), and PR review.
- **Short-lived feature/fix branches**: `feat/<topic>`, `fix/<topic>`, `docs/<topic>`, `chore/<topic>` merged into `main` via pull request.
- **Release Cuts**: Cut directly from a verified green commit on `main` by bumping `version.properties`, promoting `CHANGELOG.md`, and pushing an annotated tag (`v0.2.0`).
- **Hotfix Branches (`hotfix/<x.y.z>`)**: Branched directly from the affected release tag when an urgent production patch cannot wait for trunk changes. Once tagged and released, cherry-pick or merge the hotfix commit back into `main`.

---

## 3. Signing & GitHub Secrets Setup

`app/build.gradle.kts` reads release signing credentials from environment variables (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`) with key alias `upload`.

To enable **Signed Release APK & AAB** builds in GitHub Actions, configure these three Repository Secrets under **Settings → Secrets and variables → Actions**:

| GitHub Secret | Description |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded contents of your Play upload keystore (`base64 -w 0 my-upload-key.jks`) |
| `ANDROID_STORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_PASSWORD` | Key password for alias `upload` |

### Graceful Fallback Mode
If the three signing secrets above are not yet configured, the release pipeline does **not** fail; instead it:
1. Emits a prominent warning in workflow logs and the Draft Release notes.
2. Builds a verified Debug APK (`agenda-widget-<version>-debug-fallback.apk`) using the repository's base64 debug keystore.
3. Attaches the fallback APK, SHA-256 checksums, and build provenance attestation to the Draft GitHub Release so reviewers can inspect before publishing.

> [!IMPORTANT]
> Never commit production `.jks` / `.keystore` files or raw passwords to Git. Temporary decoded keystores in GitHub Actions are stored in `$RUNNER_TEMP` and deleted in an `if: always()` cleanup step.

---

## 4. Step-by-Step Release Process

### Step 1: Prepare & Cut the Release Locally
Use `scripts/bump-version.sh` to manage SemVer bumps, monotonic `VERSION_CODE`, `CHANGELOG.md` promotion, and optional commit/tag creation:

```bash
# Preview next minor/patch/major/prerelease bump without editing files
bash scripts/bump-version.sh minor --update-changelog --dry-run

# Apply minor bump and promote CHANGELOG.md [Unreleased] entries into [X.Y.Z]
bash scripts/bump-version.sh minor --update-changelog

# Pre-release candidate workflow (increments VERSION_CODE every time)
bash scripts/bump-version.sh prerelease --label rc
bash scripts/bump-version.sh promote --update-changelog

# Optional: bump, promote changelog, commit, and create annotated tag on main or hotfix/*
bash scripts/bump-version.sh patch --update-changelog --tag
```

### Step 2: Run Full Local Verification
```bash
bash harness.sh
gradle :app:jacocoDebugUnitTestReport :app:compileReleaseKotlin
```

### Step 3: Push Tag & Trigger the Draft Release Pipeline
Choose either trigger:

- **Option A — Annotated Tag Push (Standard Trunk Flow)**:
  ```bash
  git checkout main
  git pull origin main
  git tag -a v0.2.0 -m "Release v0.2.0 (versionCode 2)"
  git push origin v0.2.0
  ```
- **Option B — Manual Workflow Dispatch (Dry-Run or Publish)**:
  - Open **Actions → Android Release Pipeline → Run workflow**.
  - Set `tag_name` (e.g. `v0.2.0`).
  - Use `dry_run: true` to validate builds, coverage, lint, and checksums without creating a Draft Release.
  - Leave `publish_immediately: false` (default) to create a **Draft GitHub Release** for final inspection.

### Step 4: Draft Release Review Checklist & Publish
Before clicking **Publish release** on the generated Draft Release:
1. Confirm **Version Name**, **`versionCode`**, and **Signing Mode** (`signed-release` vs `debug-fallback`) in the Release Audit Summary.
2. Verify all expected artifacts (`*.apk`, `*.aab`, `*-mapping.txt`, `checksums-sha256.txt`) are attached.
3. Confirm the **Build Provenance Attestation** link succeeded in the workflow summary.
4. Complete the **Release QA Test Plan** issue (`.github/ISSUE_TEMPLATE/qa_test_plan.yml`) with zero P0/P1 blockers.
5. Click **Publish release** in GitHub Releases (only published non-draft releases are served by `/releases/latest` to the in-app update checker).

---

## 5. Verifying Published Artifacts

Every GitHub Release includes `checksums-sha256.txt` and SLSA/GitHub OIDC Build Provenance Attestations. Consumers and QA reviewers can verify downloaded binaries locally:

```bash
# 1. Verify SHA-256 digest integrity
sha256sum -c checksums-sha256.txt

# 2. Verify GitHub Actions build provenance attestation (requires GitHub CLI)
gh attestation verify agenda-widget-0.2.0-release.apk --repo <owner>/<repo>
```

---

## 6. Hotfix & Rollback Procedure

- **Hotfix**:
  1. Branch from the affected tag: `git checkout -b hotfix/0.2.1 v0.2.0`
  2. Implement the fix with a regression unit/Robolectric test.
  3. Bump patch version & promote changelog: `bash scripts/bump-version.sh patch --update-changelog --tag`
  4. Push the hotfix branch and tag (`git push origin hotfix/0.2.1 && git push origin v0.2.1`).
  5. Review and publish the resulting Draft Release, then merge or cherry-pick the fix back into `main`.
- **Rollback**: Mark a defective GitHub Release as a pre-release or add an advisory notice, then ship a forward-fix patch release (`VERSION_CODE` must always strictly increase for Android upgrades).
