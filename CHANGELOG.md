# Changelog

All notable changes to **d.o.it Agenda Widget** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.2.0] - 2026-12-07

Minor feature, internationalization, hardening, and release-engineering release of **d.o.it Agenda Widget** (versionCode `2`).

### Added
- **Internationalization (i18n)**: Full English (`en`), Spanish (`es`), French (`fr`), and German (`de`) localization, Android 13+ per-app language configuration (`locales_config.xml`), locale-safe `AgendaFilterCategory` filtering, and 12h/24h system time formatting via `CalendarDateFormatter`.
- **In-App About & Release Update Check**: New About & Release Info sheet displaying version/build metadata, privacy posture, language settings shortcut, and user-initiated HTTPS GitHub Releases update check (`AppUpdateChecker`, configured via `GITHUB_REPOSITORY` in `version.properties` or auto-injected during GitHub Actions release builds).
- **Jetpack Glance Parity & Pin Chooser**: Upgraded Glance widget buttons to 48dp accessible touch targets, added syncing indicator state, added system time/timezone/date/calendar broadcast handling, and introduced `WidgetPinChooserDialog` (Adaptive Glance vs. Classic Scrollable).
- **Sanitized Diagnostic Log Ring Buffer**: Added bounded 120-entry PII-redacted log buffer (`LogSanitizer`) in `AppLogger`, surfaced via a collapsible viewer in `SyncDiagnosticsBottomSheet`.
- **Android & Git Release Management**:
  - Upgraded `version.properties` and Gradle configuration with optional `VERSION_PRERELEASE` support, strict monotonic `VERSION_CODE` validation, and SemVer 2.0.0 Section 11 pre-release comparison in `AppUpdateChecker`.
  - Upgraded `scripts/bump-version.sh` to support `major`, `minor`, `patch`, `prerelease`, and `promote` flows, automatic `CHANGELOG.md` promotion with compare-link synchronization, and optional trunk/hotfix `--commit` and annotated `--tag` creation.
  - Hardened `.github/workflows/release.yml` to enforce trunk (`main` / `hotfix/*`) ancestry and `CHANGELOG.md` parity, verify non-empty Release APK/AAB and R8 `mapping.txt` artifacts, generate SLSA/GitHub Artifact Build Provenance Attestations (`actions/attest-build-provenance@v4`) alongside SHA-256 checksums, run deterministic UIAutomator E2E checks (`scripts/e2e-verify-ui.py`) on an API 34 emulator, and publish **Draft GitHub Releases** by default for maintainer review.
  - Added `scripts/dora-metrics.py`, `.github/workflows/dora-metrics.yml`, and `docs/DORA.md` for automated DORA delivery telemetry, plus repository governance files (`README.md`, `CONTRIBUTING.md`, `SECURITY.md`, `PRIVACY.md`, `LICENSE` Apache-2.0, `.github/CODEOWNERS`, and `.github/workflows/security.yml`).
- **Release & Test Governance Hardening**: Expanded `WidgetDeleteRefreshTest` (OEM core-projection fallback filtering, failed-provider-delete consistency, selection-delete fallback, concurrent sync/delete serialization, and Glance `ACTION_PROVIDER_CHANGED` immediate sync) and `ReleaseVersionTest` (CI/security/release/DORA workflow and Play Policy invariants).

### Changed
- **Release Build Hardening**: Enabled R8 code minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) with tailored ProGuard keep rules and CI `mapping.txt` archival.
- **Data Layer Modularization & Performance**: Split `CalendarRepository` into `CalendarProviderDataSource` and `CalendarEventWriter`, offloaded agenda filtering to `Dispatchers.Default`, debounced widget invalidation broadcasts (150ms), and gated legacy seed cleanup to once per process.
- **Dependency & CI Maintenance (PRs #2, #4, #5, #6, #10)**:
  - Updated AndroidX libraries in `gradle/libs.versions.toml` (Compose BOM `2026.11.01`, Room `2.8.5`, Navigation Compose `2.10.2`, WorkManager `2.12.0`, DataStore `1.3.0`, CameraX `1.7.0`), Play Services Location `21.4.0`, Kotlin Coroutines `1.11.0`, and OkHttp `5.5.1`.
  - Upgraded GitHub Actions across `ci.yml`, `release.yml`, and `security.yml` (`actions/checkout@v7`, `actions/setup-java@v6`, `gradle/actions/setup-gradle@v6`, `dorny/test-reporter@v3`, `actions/upload-artifact@v7`, `actions/dependency-review-action@v5`, `actions/attest-build-provenance@v4`, `github/codeql-action/*@v4`), and added `coroutines`/`okhttp` groups in `.github/dependabot.yml`.
- **Code Quality & Resource Hygiene**: Eliminated all Kotlin compiler warnings (debug, release, unit test) and actionable Android Lint warnings (migrated Compose test rules to `junit4.v2`, `UseKtx` extensions, `ModifierParameter` ordering, pruned unused strings/drawables/duplicate raster launcher assets, and exposed Compose `testTagsAsResourceId` for UIAutomator).

### Fixed
- **Deleted Calendar Entries Persisting After Refresh (Issue #8)**:
  - Added 3-tier projection fallback (`full` -> `safeStatus` -> `core`) plus `CalendarContract.Events` inactive-ID (`DELETED != 0` / `STATUS_CANCELED`) cross-checking in `CalendarProviderDataSource` so soft-deleted or canceled events never reappear when OEM providers reject extended columns.
  - Serialized `syncEvents`, `addEvent`, `updateEvent`, and `deleteEvent` in `CalendarRepository` with a `Mutex` so concurrent background syncs cannot resurrect freshly deleted events.
  - Hardened `CalendarEventWriter.deleteEvent` with selection-based delete fallback and provider-state verification so failed deletes surface an error instead of masking stale Room rows until next refresh, and added `EventDao.deleteEventsByParentIdOrPrefix`.
  - Updated `CalendarSyncScheduler.enqueueImmediateSync` to `ExistingWorkPolicy.REPLACE` so rapid external `ACTION_PROVIDER_CHANGED` deletions are never dropped, and removed unused `EventDetailDialog.kt`.
- **Midnight Date Rollover & Tablet Scroll**: Added reactive day-boundary refresh on `ACTION_DATE_CHANGED`/`TIME_CHANGED`/`TIMEZONE_CHANGED` and moved `WidgetCustomizerControls` into the scrollable left pane on expanded tablet screens.
- **Security & Privacy**: Hardened exported widget click broadcast handling against untrusted link redirection by verifying event IDs against Room cache, excluded `calendar_widget_db` from Android Auto Backup & Device Transfer, redacted account emails by default in diagnostic reports, flagged copied reports as sensitive on Android 13+, and eliminated workflow expression interpolation in `release.yml`.

## [0.1.0] - 2026-11-26

Initial public pre-1.0 release of **Agenda Widget** (versionCode `1`).

### Added
- **Native OS Calendar Integration (Zero API Keys)**: Direct read/write sync with Android `CalendarContract` accounts and instances with strict zero-mockup enforcement.
- **Live Customization Studio**: Real-time interactive widget preview with configurable background opacity (`0%`–`100%`), 5 color themes (Material You Dynamic, Google Blue, Midnight Slate, Emerald Green, Sunset Warm), typography density (`Compact`, `Regular`, `Large`), days horizon (`1`–`30` days), multi-calendar filtering, and display toggles.
- **Dual Home Screen Widgets**: Both Classic `RemoteViews` (`CalendarAgendaWidgetProvider`) and Jetpack Glance (`CalendarGlanceWidget`) widgets with manual header refresh, 48dp accessible touch targets, and persisted last-sync timestamp indicators.
- **Background Sync & Offline Cache**: Indexed Room database (`calendar_events`) with atomic `@Transaction` updates and `WorkManager` periodic/immediate calendar sync (`CalendarSyncWorker`).
- **Pull-to-Refresh & Event Management**: Material 3 `PullToRefreshBox` force-sync, full event detail view, add/edit/delete real calendar events, native `CalendarContract` color palette mapping (`CalendarColorMapper`), and Material 3 empty-state illustration.
- **Sync Diagnostics & Reliability**: Interactive Sync Diagnostics bottom sheet to inspect and repair disabled `SYNC_EVENTS` flags or horizon filters, structured `AppLogger`, and typed `OperationResult` / `UiError` snackbar recovery actions.
- **GitHub Release & Test Management**:
  - Centralized Semantic Versioning via `version.properties` starting at `0.1.0` (`versionCode = 1`).
  - GitHub Actions CI (`ci.yml`) with static safety harness, Unit & Robolectric JUnit test reporting, JaCoCo XML/HTML code coverage summaries, Android Lint, and PR Dependency Vulnerability Review.
  - GitHub Actions Release Pipeline (`release.yml`) triggered by `v*.*.*` Git tags and manual workflow dispatch, supporting signed Release APK + AAB builds with automatic debug fallback, SHA-256 checksums, and changelog note extraction.
  - Repository governance templates (PR template, Bug/Feature/Release QA Test Plan issue forms, `.github/release.yml`, Dependabot for Gradle & Actions) and maintainer playbooks (`docs/RELEASE.md`, `docs/TESTING.md`).

[Unreleased]: https://github.com/d-oit/do-google-calendar-android-widget/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/d-oit/do-google-calendar-android-widget/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/d-oit/do-google-calendar-android-widget/releases/tag/v0.1.0
