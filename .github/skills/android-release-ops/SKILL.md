---
name: android-release-ops
description: Standard operating skill for Android SemVer versioning, static/Robolectric verification, APK/AAB signature checks, E2E emulator log capture, DORA metrics, and GitHub/Play production releases in this repository.
---

# Android Release Operations Skill

Follow this checklist whenever cutting a release, modifying CI/CD workflows, bumping versions, or diagnosing release artifacts.

## 1. Versioning & Changelog Rules
- `version.properties` is the single source of truth (`VERSION_MAJOR`, `VERSION_MINOR`, `VERSION_PATCH`, `VERSION_PRERELEASE`, `VERSION_CODE`).
- Always use `scripts/bump-version.sh` to bump versions and promote `CHANGELOG.md`:
  ```bash
  bash scripts/bump-version.sh patch --update-changelog --dry-run
  bash scripts/bump-version.sh patch --update-changelog --tag
  ```
- `VERSION_CODE` must strictly increase monotonically on every Android release and pre-release.
- Never cut releases from feature branches—only from `main` or `hotfix/*`.

## 2. Verification & Testing Gates
- Run static safety & governance checks before every commit:
  ```bash
  bash harness.sh --static-only
  ```
- Run unit + Robolectric CUJ tests (`CUJ_01`–`CUJ_33`, `ReleaseVersionTest`, etc.) and Android Lint:
  ```bash
  bash harness.sh
  gradle :app:jacocoDebugUnitTestReport :app:compileReleaseKotlin
  ```
- Never add `androidTest/` Espresso suites; keep local/JVM tests in `app/src/test` using Robolectric, while `.github/workflows/release.yml` runs the `e2e-emulator-smoke` job (`adb install`, `am start`, widget broadcasts, Monkey smoke, `logcat` crash checks) on GitHub Actions KVM runners.

## 3. Artifact Signing, Verification & Logs
- Verify built APK/AAB binaries, manifest badging parity, DEX entrypoint classes (`CalendarApp`, `MainActivity`, widget receivers), R8 `mapping.txt`, and SHA-256 digests:
  ```bash
  bash scripts/verify-release-artifacts.sh --dir release-artifacts --mode signed-release --require-tools
  ```
- If a local APK fails DEX entrypoint verification (typically caused by a stale `dexBuilderDebug` cache after an interrupted daemon), run `gradle --stop && gradle :app:dexBuilderDebug --rerun-tasks` before rebuilding.
- Inspect workflow logs and artifacts (`ci-logs/`, `logcat-full.txt`, `logcat-crash.txt`, `verification-report.txt`) on every release run.
- Verify SLSA/OIDC provenance on downloaded GitHub Release assets:
  ```bash
  sha256sum -c checksums-sha256.txt
  gh attestation verify agenda-widget-<version>-release.apk --repo <owner>/<repo>
  ```

## 4. DORA Telemetry & Production Rollouts
- Run or inspect DORA metrics via `scripts/dora-metrics.py` (`.github/workflows/dora-metrics.yml`):
  ```bash
  python3 scripts/dora-metrics.py --local-git --days 30
  ```
- Keep GitHub Releases in **Draft** until `Release Audit Summary`, `e2e-emulator-smoke`, and `.github/ISSUE_TEMPLATE/qa_test_plan.yml` sign-off pass.
- For Google Play production promotion, require the `production` GitHub Environment reviewer gate and default to staged canary rollouts (`user_fraction: 0.1`).
