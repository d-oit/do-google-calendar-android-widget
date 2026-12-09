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
GITHUB_REPOSITORY=d-oit/do-google-calendar-android-widget
```

- **Pre-1.0 (`0.x.y`)**: Feature iteration and stabilization (`0.1.0`, `0.2.0`, `0.2.1`).
- **Production (`1.0.0+`)**:
  - `MAJOR`: Incompatible behavioral or storage changes.
  - `MINOR`: Backwards-compatible features or widget capabilities.
  - `PATCH`: Backwards-compatible bug fixes and reliability patches.
- **`VERSION_PRERELEASE`**: Optional SemVer pre-release suffix (e.g., `rc.1`, `beta.2`). Leave empty for stable releases.
- **`VERSION_CODE`**: Strictly monotonically increasing positive integer (`1`, `2`, `3`, ...) required by Android and Google Play for every uploaded build—including pre-releases and hotfixes.
- **`GITHUB_REPOSITORY`**: `owner/repo` slug (`d-oit/do-google-calendar-android-widget`) embedded into `BuildConfig.GITHUB_REPOSITORY` for the user-initiated HTTPS **Check for Updates** button in the in-app About sheet. GitHub Actions release builds also fall back to `${{ github.repository }}` if left blank.
- **Git Tag Format**: Annotated tags `v<MAJOR>.<MINOR>.<PATCH>` (or pre-release `v<MAJOR>.<MINOR>.<PATCH>-rc.1`).

The Release workflow enforces strict parity across the Git tag, `version.properties`, and `CHANGELOG.md`, and verifies that tag pushes come from `main` or a `hotfix/*` branch. Release builds enable R8 code minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`), and signed releases archive `agenda-widget-<version>-mapping.txt` for crash deobfuscation.

---

## 2. Branching & Trunk-Based Release Strategy

- **`main` (Trunk)**: Always releasable; protected by CI (`ci.yml`), CodeQL (`security.yml`), and PR review.
- **Short-lived feature/fix branches**: `feat/<topic>`, `fix/<topic>`, `docs/<topic>`, `chore/<topic>` merged into `main` via pull request.
- **Release Cuts**: Cut directly from a verified green commit on `main` by bumping `version.properties`, promoting `CHANGELOG.md`, and pushing an annotated tag (`v0.2.0`).
- **Hotfix Branches (`hotfix/<x.y.z>`)**: Branched directly from the affected release tag when an urgent production patch cannot wait for trunk changes. Once tagged and released, cherry-pick or merge the hotfix commit back into `main`.

---

## 3. Signing, Google Play & GitHub Secrets Setup

`app/build.gradle.kts` reads release signing credentials from environment variables (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`) with key alias `upload`.

To enable **Signed Release APK & AAB** builds in GitHub Actions, configure these Repository Secrets under **Settings → Secrets and variables → Actions**:

| GitHub Secret | Scope | Description |
| --- | --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Repository / Environment | Base64-encoded contents of your Play upload keystore (`base64 -w 0 my-upload-key.jks`) |
| `ANDROID_STORE_PASSWORD` | Repository / Environment | Keystore password |
| `ANDROID_KEY_PASSWORD` | Repository / Environment | Key password for alias `upload` |
| `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` | `production` Environment | Optional JSON key for a Play Console service account (used when promoting to Play tracks) |

### GitHub `production` Environment Protection
For Google Play promotion (`play_track != none`), configure a GitHub Environment named **`production`** under **Settings → Environments** with:
- **Required reviewers** enabled so production Play Store deployments require explicit maintainer approval.
- **Deployment branches and tags** restricted to `main` and `v*.*.*` release tags.

### Graceful Fallback Mode
If the three signing secrets above are not yet configured, the release pipeline does **not** fail; instead it:
1. Emits a prominent warning in workflow logs and the Draft Release notes.
2. Builds a verified Debug APK (`agenda-widget-<version>-debug-fallback.apk`) using the repository's base64 debug keystore.
3. Verifies signatures and manifest metadata, runs the E2E emulator smoke test, and attaches the fallback APK, verification report, SHA-256 checksums, and build provenance attestation to the Draft GitHub Release.

> [!IMPORTANT]
> Never commit production `.jks` / `.keystore` files or raw passwords to Git. Temporary decoded keystores in GitHub Actions are stored in `$RUNNER_TEMP` and deleted in an `if: always()` cleanup step.

---

## 4. Five-Stage Release Pipeline & Logs

`.github/workflows/release.yml` executes five sequential/gated stages:

1. **`verify-and-test`**: Validates SemVer tag ↔ `version.properties` ↔ `CHANGELOG.md` parity, trunk/hotfix ancestry, `harness.sh --static-only`, Robolectric CUJ tests + JaCoCo coverage, Android Lint, and `:app:compileReleaseKotlin`. Uploads `release-verify-logs-<tag>` (`ci-logs/`, JaCoCo, Lint).
2. **`build-and-verify`**: Builds signed Release APK + AAB + R8 `mapping.txt` (or debug fallback), runs `scripts/verify-release-artifacts.sh` (`apksigner verify --verbose --print-certs`, `aapt2 dump badging` parity check, `jarsigner -verify`, `sha256sum`), and generates SLSA/OIDC build provenance (`actions/attest-build-provenance@v4`). Uploads `release-artifacts` and `ci-logs/`.
3. **`e2e-emulator-smoke`**: Boots a KVM-accelerated Android API 34 emulator on `ubuntu-latest`, installs the actual built APK (`adb install -r`), launches `MainActivity` (`am start -W`), verifies process health, runs deterministic UIAutomator verification (`scripts/e2e-verify-ui.py` asserting Compose UI hierarchy, Widget Setup preview/pin button, and About sheet version parity), dispatches widget update broadcasts (`CalendarAgendaWidgetProvider` & `CalendarGlanceWidgetReceiver`), runs a seeded Monkey UI smoke pass, inspects `logcat -b crash -d` for zero crashes/ANRs, and uploads `e2e-emulator-logs-<tag>` (`logcat-full.txt`, `logcat-app.txt`, `logcat-crash.txt`, `e2e-ui-*.xml`, AVD logs) with `if: always()`.
4. **`publish-github-release`**: Generates changelog + verification release notes and creates a **Draft GitHub Release** (default) with all verified binaries, `mapping.txt`, `verification-report.txt`, and `checksums-sha256.txt`, plus a full Release Audit Summary.
5. **`deploy-google-play`** *(optional, via `workflow_dispatch` `play_track`)*: Gated by the `production` GitHub Environment, uploads the signed AAB and R8 `mapping.txt` via `r0adkll/upload-google-play@v1` with staged rollout support (`status: inProgress`, `userFraction: 0.1` default for `production`).

---

## 5. Step-by-Step Release Process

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

### Step 3: Push Tag & Trigger the Release Pipeline
Choose either trigger:

- **Option A — Annotated Tag Push (Standard Trunk Flow)**:
  ```bash
  git checkout main
  git pull origin main
  git tag -a v0.2.0 -m "Release v0.2.0 (versionCode 2)"
  git push origin v0.2.0
  ```
- **Option B — Manual Workflow Dispatch (Dry-Run, Publish, or Play Staged Rollout)**:
  - Open **Actions → Android Release Pipeline → Run workflow**.
  - Set `tag_name` (e.g. `v0.2.0`).
  - Use `dry_run: true` to validate builds, coverage, E2E smoke, signatures, and checksums without creating a Draft Release.
  - Optionally set `play_track` (`internal`, `alpha`, `beta`, or `production`) and `play_rollout_fraction` (e.g., `0.1` for 10% canary rollout).

### Step 4: Draft Release Review Checklist & Publish
Before clicking **Publish release** on the generated Draft Release:
1. Confirm **Version Name**, **`versionCode`**, **Signing Mode**, and **`E2E Emulator Smoke`** status in the Release Audit Summary.
2. Verify all expected artifacts (`*.apk`, `*.aab`, `*-mapping.txt`, `verification-report.txt`, `checksums-sha256.txt`) are attached.
3. Confirm the **Build Provenance Attestation** link succeeded in the workflow summary.
4. Complete the **Release QA Test Plan** issue (`.github/ISSUE_TEMPLATE/qa_test_plan.yml`) with zero P0/P1 blockers.
5. Click **Publish release** in GitHub Releases (published releases are preferred by the in-app update checker via `/releases/latest` and `/releases`, with automatic fallback to SemVer Git tags via `/tags`).

---

## 6. Verifying Published Artifacts

Every GitHub Release includes `verification-report.txt`, `checksums-sha256.txt`, and SLSA/GitHub OIDC Build Provenance Attestations. Consumers and QA reviewers can verify downloaded binaries locally:

```bash
# 1. Verify SHA-256 digest integrity
sha256sum -c checksums-sha256.txt

# 2. Verify APK signature & manifest parity locally
bash scripts/verify-release-artifacts.sh --dir release-artifacts --mode signed-release

# 3. Verify GitHub Actions build provenance attestation (requires GitHub CLI)
gh attestation verify agenda-widget-0.2.0-release.apk --repo <owner>/<repo>
```

---

## 7. Hotfix & Rollback Procedure

- **Hotfix**:
  1. Branch from the affected tag: `git checkout -b hotfix/0.2.1 v0.2.0`
  2. Implement the fix with a regression unit/Robolectric test.
  3. Bump patch version & promote changelog: `bash scripts/bump-version.sh patch --update-changelog --tag`
  4. Push the hotfix branch and tag (`git push origin hotfix/0.2.1 && git push origin v0.2.1`).
  5. Review and publish the resulting Draft Release, then merge or cherry-pick the fix back into `main`.
- **Rollback**: Halt any in-progress Google Play staged rollout in Play Console, mark a defective GitHub Release as a pre-release or add an advisory notice, and ship a forward-fix patch release (`VERSION_CODE` must always strictly increase for Android upgrades).
