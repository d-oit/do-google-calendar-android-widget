#!/usr/bin/env python3
"""Deterministic UIAutomator E2E verifier for Android release emulator smoke runs.

Validates that the installed APK renders real Compose views, dismisses any runtime
permission dialog on first launch, verifies the Widget Setup tab & preview card,
opens the About & Release Info sheet to verify rendered version parity, and saves
UI hierarchy XML snapshots to the log directory.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

BOUNDS_RE = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def run_adb(args: list[str], check: bool = True) -> subprocess.CompletedProcess[str]:
    cmd = ["adb", *args]
    return subprocess.run(cmd, check=check, text=True, capture_output=True)


def dump_ui(output_path: Path, retries: int = 3) -> ET.Element:
    last_err: Exception | None = None
    for attempt in range(1, retries + 1):
        try:
            run_adb(["shell", "uiautomator", "dump", "/sdcard/e2e-ui-dump.xml"])
            run_adb(["pull", "/sdcard/e2e-ui-dump.xml", str(output_path)])
            return ET.parse(output_path).getroot()
        except Exception as exc:  # noqa: BLE001 - bounded retry for transient uiautomator idle timeout
            last_err = exc
            time.sleep(1.0 * attempt)
    raise RuntimeError(f"Failed to capture UIAutomator dump after {retries} attempts: {last_err}")


def iter_nodes(root: ET.Element) -> list[ET.Element]:
    return list(root.iter("node"))


def find_node(
    root: ET.Element,
    *,
    resource_id: str | None = None,
    resource_suffix: str | None = None,
    text_contains: str | None = None,
    package_name: str | None = None,
) -> ET.Element | None:
    for node in iter_nodes(root):
        if package_name and node.attrib.get("package") != package_name:
            continue
        rid = node.attrib.get("resource-id", "")
        if resource_id is not None and rid != resource_id:
            continue
        if resource_suffix is not None and not (rid == resource_suffix or rid.endswith(f":id/{resource_suffix}") or rid.endswith(resource_suffix)):
            continue
        text = node.attrib.get("text", "")
        if text_contains is not None and text_contains not in text:
            continue
        return node
    return None


def center_of(node: ET.Element) -> tuple[int, int]:
    bounds = node.attrib.get("bounds", "")
    match = BOUNDS_RE.search(bounds)
    if not match:
        raise ValueError(f"Node bounds missing or malformed: {bounds!r}")
    x1, y1, x2, y2 = (int(match.group(i)) for i in range(1, 5))
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap_node(node: ET.Element, label: str) -> None:
    cx, cy = center_of(node)
    print(f"Tapping '{label}' at ({cx}, {cy})...")
    run_adb(["shell", "input", "tap", str(cx), str(cy)])
    time.sleep(1.2)


def dismiss_permission_dialog_if_present(log_dir: Path) -> None:
    for idx in range(3):
        root = dump_ui(log_dir / f"e2e-ui-initial-{idx}.xml")
        allow_node = (
            find_node(root, resource_suffix="permission_allow_button")
            or find_node(root, resource_suffix="permission_allow_foreground_only_button")
            or find_node(root, text_contains="Allow")
        )
        if allow_node is not None and "permissioncontroller" in allow_node.attrib.get("package", ""):
            tap_node(allow_node, "Android runtime permission Allow")
        else:
            break


def verify_app_ui(app_id: str, expected_version: str, log_dir: Path) -> None:
    log_dir.mkdir(parents=True, exist_ok=True)
    dismiss_permission_dialog_if_present(log_dir)

    home_xml = log_dir / "e2e-ui-dump.xml"
    home_root = dump_ui(home_xml)

    app_nodes = [n for n in iter_nodes(home_root) if n.attrib.get("package") == app_id]
    if not app_nodes:
        raise AssertionError(f"No UI nodes found for package '{app_id}' in {home_xml}")
    print(f"Verified {len(app_nodes)} rendered Compose nodes for {app_id}.")

    fab = find_node(home_root, resource_suffix="add_event_fab", package_name=app_id)
    if fab is None:
        raise AssertionError("Expected primary 'add_event_fab' node on MainActivity screen.")

    # Compact phones render Agenda / Widget Setup segmented tabs; wide screens render dual-pane.
    tab_widget = find_node(home_root, resource_suffix="tab_widget", package_name=app_id)
    if tab_widget is not None:
        tap_node(tab_widget, "tab_widget")
        widget_root = dump_ui(log_dir / "e2e-ui-widget-tab.xml")
        preview_card = find_node(widget_root, resource_suffix="widget_preview_card", package_name=app_id)
        pin_button = find_node(widget_root, resource_suffix="pin_widget_button", package_name=app_id)
        if preview_card is None or pin_button is None:
            raise AssertionError("Widget Setup tab failed to render 'widget_preview_card' and 'pin_widget_button'.")
        print("Verified Widget Setup tab preview card and Pin Widget button.")
    else:
        dual_pane = find_node(home_root, resource_suffix="dual_pane_container", package_name=app_id)
        if dual_pane is None:
            raise AssertionError("Expected either 'tab_widget' (compact) or 'dual_pane_container' (wide).")
        print("Verified wide-screen dual-pane layout.")

    # Open overflow menu -> About & Release Info and verify rendered version parity
    overflow_btn = find_node(home_root, resource_suffix="topbar_overflow_button", package_name=app_id)
    if overflow_btn is None:
        raise AssertionError("Expected 'topbar_overflow_button' in TopAppBar.")
    tap_node(overflow_btn, "topbar_overflow_button")

    menu_root = dump_ui(log_dir / "e2e-ui-overflow-menu.xml")
    about_item = find_node(menu_root, resource_suffix="overflow_about_item", package_name=app_id)
    if about_item is None:
        raise AssertionError("Expected 'overflow_about_item' inside TopAppBar overflow menu.")
    tap_node(about_item, "overflow_about_item")

    about_root = dump_ui(log_dir / "e2e-ui-about-sheet.xml")
    version_node = find_node(about_root, resource_suffix="about_version_value", package_name=app_id)
    if version_node is None:
        raise AssertionError("Expected 'about_version_value' in AboutReleaseBottomSheet.")
    rendered_version = version_node.attrib.get("text", "").strip()
    expected_label = f"v{expected_version}"
    if rendered_version != expected_label:
        raise AssertionError(
            f"About sheet version mismatch: expected '{expected_label}', got '{rendered_version}'."
        )
    print(f"Verified About sheet rendered version '{rendered_version}'.")

    # Dismiss About sheet cleanly
    run_adb(["shell", "input", "keyevent", "KEYCODE_BACK"])
    time.sleep(0.6)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Deterministic Android UIAutomator E2E verifier")
    parser.add_argument("--app-id", required=True, help="Android applicationId under test")
    parser.add_argument("--expected-version", required=True, help="Expected SemVer versionName (without 'v')")
    parser.add_argument("--log-dir", default="ci-logs", help="Directory to write UIAutomator XML snapshots")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    verify_app_ui(
        app_id=args.app_id,
        expected_version=args.expected_version.lstrip("v"),
        log_dir=Path(args.log_dir),
    )
    print("Deterministic UIAutomator E2E checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
