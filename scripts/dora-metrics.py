#!/usr/bin/env python3
"""
scripts/dora-metrics.py: DORA Metrics Calculator for Android GitHub Releases.

Computes the four DORA metrics from GitHub Releases / Deployments / Pull Requests
(when GITHUB_REPOSITORY + GITHUB_TOKEN are available) or falls back cleanly to local
Git tag & commit history (--local-git) for offline / pre-push analysis:

  1. Deployment Frequency (DF)
  2. Lead Time for Changes (LTFC)
  3. Change Failure Rate (CFR)
  4. Failed Deployment Recovery Time / MTTR

Usage:
  python3 scripts/dora-metrics.py --days 30 --json-out dora-metrics.json --md-out dora-summary.md
  python3 scripts/dora-metrics.py --local-git --days 90
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import statistics
import subprocess
import sys
import urllib.error
import urllib.request
from typing import Any


SEMVER_TAG_RE = re.compile(r"^v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?$")


def parse_iso8601(ts: str) -> dt.datetime:
    ts = ts.strip()
    if ts.endswith("Z"):
        ts = ts[:-1] + "+00:00"
    parsed = dt.datetime.fromisoformat(ts)
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=dt.timezone.utc)
    return parsed.astimezone(dt.timezone.utc)


def github_get(url: str, token: str | None) -> Any:
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "dora-metrics-android-release/1.0",
        "X-GitHub-Api-Version": "2022-11-28",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_git(args: list[str]) -> str:
    res = subprocess.run(["git", *args], capture_output=True, text=True, check=False)
    if res.returncode != 0:
        return ""
    return res.stdout.strip()


def classify_df(deploys_per_week: float) -> str:
    if deploys_per_week >= 7.0:
        return "Elite (On-demand / Daily+)"
    if deploys_per_week >= 1.0:
        return "High (Weekly)"
    if deploys_per_week >= 0.25:
        return "Medium (Monthly)"
    return "Low (< Monthly)"


def classify_ltfc(median_hours: float | None) -> str:
    if median_hours is None:
        return "N/A (No releases in window)"
    if median_hours < 24.0:
        return "Elite (< 1 day)"
    if median_hours < 24.0 * 7.0:
        return "High (< 1 week)"
    if median_hours < 24.0 * 30.0:
        return "Medium (< 1 month)"
    return "Low (>= 1 month)"


def classify_cfr(cfr_pct: float | None) -> str:
    if cfr_pct is None:
        return "N/A (No releases in window)"
    if cfr_pct <= 5.0:
        return "Elite (0-5%)"
    if cfr_pct <= 15.0:
        return "High (5-15%)"
    if cfr_pct <= 30.0:
        return "Medium (15-30%)"
    return "Low (> 30%)"


def classify_mttr(mttr_hours: float | None) -> str:
    if mttr_hours is None:
        return "N/A (No failures in window)"
    if mttr_hours < 1.0:
        return "Elite (< 1 hour)"
    if mttr_hours < 24.0:
        return "High (< 1 day)"
    if mttr_hours < 24.0 * 7.0:
        return "Medium (< 1 week)"
    return "Low (>= 1 week)"


def collect_from_github(repo: str, token: str | None, cutoff: dt.datetime, now: dt.datetime) -> dict[str, Any]:
    releases_raw = github_get(
        f"https://api.github.com/repos/{repo}/releases?per_page=100", token
    )
    releases = []
    for rel in releases_raw:
        if rel.get("draft"):
            continue
        tag = rel.get("tag_name") or ""
        if not SEMVER_TAG_RE.match(tag):
            continue
        pub = rel.get("published_at") or rel.get("created_at")
        if not pub:
            continue
        pub_dt = parse_iso8601(pub)
        releases.append({
            "tag": tag,
            "published_at": pub_dt,
            "prerelease": bool(rel.get("prerelease", False)),
            "body": rel.get("body") or "",
            "target_commitish": rel.get("target_commitish") or "main",
        })

    releases.sort(key=lambda r: r["published_at"])
    window_releases = [r for r in releases if r["published_at"] >= cutoff]

    # Query merged PRs for lead-time & hotfix/incident failure detection
    pulls_raw = github_get(
        f"https://api.github.com/repos/{repo}/pulls?state=closed&sort=updated&direction=desc&per_page=100",
        token,
    )
    merged_prs = []
    for pr in pulls_raw:
        merged_at = pr.get("merged_at")
        if not merged_at:
            continue
        labels = {lbl.get("name", "").lower() for lbl in pr.get("labels", [])}
        head_ref = (pr.get("head") or {}).get("ref") or ""
        merged_prs.append({
            "number": pr.get("number"),
            "created_at": parse_iso8601(pr["created_at"]),
            "merged_at": parse_iso8601(merged_at),
            "labels": labels,
            "is_hotfix": head_ref.startswith("hotfix/") or bool(labels & {"hotfix", "incident", "rollback"}),
        })

    # Query production release workflow runs for failure-rate & recovery tracking
    runs_raw = github_get(
        f"https://api.github.com/repos/{repo}/actions/workflows/release.yml/runs?per_page=100",
        token,
    )
    workflow_runs = [
        {
            "id": run.get("id"),
            "created_at": parse_iso8601(run["created_at"]),
            "updated_at": parse_iso8601(run["updated_at"]),
            "conclusion": run.get("conclusion"),
            "head_branch": run.get("head_branch") or "",
        }
        for run in runs_raw.get("workflow_runs", [])
        if run.get("status") == "completed" and parse_iso8601(run["created_at"]) >= cutoff
    ]

    lead_times_hours: list[float] = []
    failed_deployments = 0
    recovery_hours: list[float] = []

    for idx, rel in enumerate(window_releases):
        prev_time = releases[releases.index(rel) - 1]["published_at"] if releases.index(rel) > 0 else cutoff
        # PRs merged between previous release and this release
        shipped_prs = [
            pr for pr in merged_prs if prev_time < pr["merged_at"] <= rel["published_at"]
        ]
        for pr in shipped_prs:
            delta_h = max(0.0, (rel["published_at"] - pr["merged_at"]).total_seconds() / 3600.0)
            lead_times_hours.append(delta_h)

        is_hotfix_release = (
            "hotfix" in rel["body"].lower()
            or any(pr["is_hotfix"] for pr in shipped_prs)
        )
        if is_hotfix_release:
            failed_deployments += 1
            if idx > 0:
                prev_rel_time = window_releases[idx - 1]["published_at"]
                recovery_hours.append(
                    max(0.0, (rel["published_at"] - prev_rel_time).total_seconds() / 3600.0)
                )

    # Also incorporate failed release workflow runs that later recovered
    failed_runs = sorted(
        [r for r in workflow_runs if r["conclusion"] == "failure"],
        key=lambda r: r["created_at"],
    )
    success_runs = sorted(
        [r for r in workflow_runs if r["conclusion"] == "success"],
        key=lambda r: r["created_at"],
    )
    for fr in failed_runs:
        failed_deployments += 1
        later_ok = next((sr for sr in success_runs if sr["updated_at"] > fr["updated_at"]), None)
        if later_ok:
            recovery_hours.append(
                max(0.0, (later_ok["updated_at"] - fr["updated_at"]).total_seconds() / 3600.0)
            )

    total_events = max(len(window_releases), len(success_runs))
    return build_report(
        source="github-api",
        repo=repo,
        days=(now - cutoff).days,
        deployments_count=len(window_releases),
        workflow_success_count=len(success_runs),
        workflow_failure_count=len(failed_runs),
        lead_times_hours=lead_times_hours,
        failed_deployments=failed_deployments,
        total_deployments_for_cfr=total_events + len(failed_runs),
        recovery_hours=recovery_hours,
        releases=window_releases,
    )


def collect_from_local_git(cutoff: dt.datetime, now: dt.datetime) -> dict[str, Any]:
    tag_lines = run_git(["for-each-ref", "--sort=creatordate", "--format=%(refname:short)|%(creatordate:iso-strict)", "refs/tags"])
    releases = []
    for line in tag_lines.splitlines():
        if "|" not in line:
            continue
        tag, ts = line.split("|", 1)
        if not SEMVER_TAG_RE.match(tag):
            continue
        try:
            tag_dt = parse_iso8601(ts)
        except ValueError:
            continue
        releases.append({"tag": tag, "published_at": tag_dt, "prerelease": "-" in tag})

    window_releases = [r for r in releases if r["published_at"] >= cutoff]
    lead_times_hours: list[float] = []
    failed_deployments = 0
    recovery_hours: list[float] = []

    for idx, rel in enumerate(window_releases):
        all_idx = releases.index(rel)
        rev_range = f"{releases[all_idx - 1]['tag']}..{rel['tag']}" if all_idx > 0 else rel["tag"]
        commits_raw = run_git(["log", rev_range, "--format=%cI|%s"])
        for cline in commits_raw.splitlines():
            if "|" not in cline:
                continue
            cts, msg = cline.split("|", 1)
            try:
                cdt = parse_iso8601(cts)
                lead_times_hours.append(max(0.0, (rel["published_at"] - cdt).total_seconds() / 3600.0))
            except ValueError:
                pass
            if "hotfix" in msg.lower() or "revert" in msg.lower():
                failed_deployments += 1
                if idx > 0:
                    recovery_hours.append(
                        max(0.0, (rel["published_at"] - window_releases[idx - 1]["published_at"]).total_seconds() / 3600.0)
                    )
                break

    return build_report(
        source="local-git",
        repo=run_git(["config", "--get", "remote.origin.url"]) or "local-repository",
        days=(now - cutoff).days,
        deployments_count=len(window_releases),
        workflow_success_count=len(window_releases),
        workflow_failure_count=0,
        lead_times_hours=lead_times_hours,
        failed_deployments=failed_deployments,
        total_deployments_for_cfr=len(window_releases),
        recovery_hours=recovery_hours,
        releases=window_releases,
    )


def build_report(
    *,
    source: str,
    repo: str,
    days: int,
    deployments_count: int,
    workflow_success_count: int,
    workflow_failure_count: int,
    lead_times_hours: list[float],
    failed_deployments: int,
    total_deployments_for_cfr: int,
    recovery_hours: list[float],
    releases: list[dict[str, Any]],
) -> dict[str, Any]:
    weeks = max(days / 7.0, 1.0)
    deploys_per_week = round(deployments_count / weeks, 2)
    median_ltfc = round(statistics.median(lead_times_hours), 2) if lead_times_hours else None
    cfr_pct = (
        round((failed_deployments / total_deployments_for_cfr) * 100.0, 1)
        if total_deployments_for_cfr > 0
        else None
    )
    median_mttr = round(statistics.median(recovery_hours), 2) if recovery_hours else None

    return {
        "generated_at_utc": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source": source,
        "repository": repo,
        "window_days": days,
        "metrics": {
            "deployment_frequency": {
                "releases_in_window": deployments_count,
                "per_week": deploys_per_week,
                "workflow_success_runs": workflow_success_count,
                "workflow_failed_runs": workflow_failure_count,
                "tier": classify_df(deploys_per_week),
            },
            "lead_time_for_changes": {
                "sample_size": len(lead_times_hours),
                "median_hours": median_ltfc,
                "tier": classify_ltfc(median_ltfc),
            },
            "change_failure_rate": {
                "failed_or_hotfix_events": failed_deployments,
                "total_deployments": total_deployments_for_cfr,
                "percentage": cfr_pct,
                "tier": classify_cfr(cfr_pct),
            },
            "mean_time_to_recovery": {
                "recovery_events": len(recovery_hours),
                "median_hours": median_mttr,
                "tier": classify_mttr(median_mttr),
            },
        },
        "releases": [
            {"tag": r["tag"], "published_at": r["published_at"].strftime("%Y-%m-%dT%H:%M:%SZ")}
            for r in releases
        ],
    }


def render_markdown(report: dict[str, Any]) -> str:
    m = report["metrics"]
    df = m["deployment_frequency"]
    lt = m["lead_time_for_changes"]
    cfr = m["change_failure_rate"]
    mttr = m["mean_time_to_recovery"]

    lt_val = f"{lt['median_hours']} h (n={lt['sample_size']})" if lt["median_hours"] is not None else "N/A"
    cfr_val = f"{cfr['percentage']}% ({cfr['failed_or_hotfix_events']}/{cfr['total_deployments']})" if cfr["percentage"] is not None else "N/A"
    mttr_val = f"{mttr['median_hours']} h (n={mttr['recovery_events']})" if mttr["median_hours"] is not None else "N/A"

    lines = [
        f"## DORA Metrics Report ({report['window_days']}-Day Window)",
        "",
        f"- **Repository**: `{report['repository']}`",
        f"- **Data Source**: `{report['source']}`",
        f"- **Generated (UTC)**: `{report['generated_at_utc']}`",
        "",
        "| DORA Metric | Value | Benchmark Tier |",
        "| --- | --- | --- |",
        f"| **Deployment Frequency** | {df['releases_in_window']} releases ({df['per_week']}/week) | {df['tier']} |",
        f"| **Lead Time for Changes** | {lt_val} | {lt['tier']} |",
        f"| **Change Failure Rate** | {cfr_val} | {cfr['tier']} |",
        f"| **Failed Deployment Recovery (MTTR)** | {mttr_val} | {mttr['tier']} |",
        "",
    ]
    if report["releases"]:
        lines.append("### Releases Included in Window")
        for rel in report["releases"]:
            lines.append(f"- `{rel['tag']}` — {rel['published_at']}")
        lines.append("")
    else:
        lines.append("_No published SemVer releases (`v*.*.*`) found in the selected window yet._\n")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="Compute DORA metrics for Android GitHub Releases.")
    parser.add_argument("--days", type=int, default=30, help="Lookback window in days (default: 30)")
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""), help="owner/repo slug")
    parser.add_argument("--local-git", action="store_true", help="Compute from local git tags & commits only")
    parser.add_argument("--json-out", default="dora-metrics.json", help="Output JSON path")
    parser.add_argument("--md-out", default="dora-summary.md", help="Output Markdown path")
    args = parser.parse_args()

    now = dt.datetime.now(dt.timezone.utc)
    cutoff = now - dt.timedelta(days=max(1, args.days))
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")

    if not args.local_git and args.repo:
        try:
            report = collect_from_github(args.repo, token, cutoff, now)
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
            print(f"WARN: GitHub API unavailable ({exc}); falling back to local git history.", file=sys.stderr)
            report = collect_from_local_git(cutoff, now)
    else:
        report = collect_from_local_git(cutoff, now)

    md = render_markdown(report)
    with open(args.json_out, "w", encoding="utf-8") as jf:
        json.dump(report, jf, indent=2)
        jf.write("\n")
    with open(args.md_out, "w", encoding="utf-8") as mf:
        mf.write(md)

    print(md)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
