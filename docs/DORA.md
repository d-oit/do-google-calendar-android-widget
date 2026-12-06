# DORA Metrics & Delivery Telemetry

This document defines how **d.o.it Agenda Widget** measures software delivery speed and production stability using the four **DORA** (DevOps Research and Assessment) metrics via `scripts/dora-metrics.py` and `.github/workflows/dora-metrics.yml`.

---

## 1. Metric Definitions & GitHub Mapping

| DORA Metric | GitHub / Android Signal | Calculation |
| --- | --- | --- |
| **Deployment Frequency (DF)** | Published non-draft SemVer GitHub Releases (`v*.*.*`) and completed `release.yml` runs | Releases in rolling window ÷ weeks in window |
| **Lead Time for Changes (LTFC)** | Merged PR timestamps (`merged_at`) → GitHub Release `published_at` (or commit → tag locally) | Median elapsed hours across shipped PRs/commits |
| **Change Failure Rate (CFR)** | Hotfix releases (`hotfix/*` branch, `hotfix`/`incident`/`rollback` labels) + failed `release.yml` runs | `(Failed runs + hotfix releases) ÷ total deployments × 100%` |
| **Failed Deployment Recovery Time (MTTR)** | Time from a failed `release.yml` run or prior release to the subsequent green/hotfix release | Median elapsed recovery hours |

---

## 2. Running Locally & in GitHub Actions

- **Automated CI Schedule & Post-Release Hook (`.github/workflows/dora-metrics.yml`)**:
  - Runs automatically after every `Android Release Pipeline` completion (`workflow_run`), weekly on Mondays at `07:00 UTC`, or on demand via `workflow_dispatch`.
  - Posts a Markdown summary to `$GITHUB_STEP_SUMMARY` and archives `dora-metrics.json` + `dora-summary.md` for 90 days.
- **Local Offline Computation**:
  ```bash
  python3 scripts/dora-metrics.py --local-git --days 90
  ```
- **GitHub API Mode (with `GITHUB_TOKEN`)**:
  ```bash
  GITHUB_TOKEN=<token> python3 scripts/dora-metrics.py --repo <owner>/<repo> --days 30
  ```

---

## 3. Labeling & Branch Discipline for Accurate DORA Data

1. Only count **published** GitHub Releases (`draft: false`) and `production` Play promotions—never PR CI runs—as deployments.
2. Tag emergency patches using `hotfix/*` branches and apply `hotfix`, `incident`, or `rollback` labels on urgent fix PRs so **CFR** and **MTTR** reflect true production stability.
3. Track **week-over-week trends** rather than single-release spikes.
