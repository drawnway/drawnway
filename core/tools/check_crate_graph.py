#!/usr/bin/env python3
"""Fail when a workspace crate depends on a crate it must not know about.

Run from core/: python3 -I tools/check_crate_graph.py
"""
import json
import subprocess
import sys

# Which workspace crates each crate may depend on. A crate missing here is an error.
ALLOWED: dict[str, set[str]] = {
    "dw-geo": set(),
    "dw-backup": set(),
    "dw-route": {"dw-geo"},
    "dw-nav": {"dw-geo", "dw-route"},
    "dw-voice": {"dw-geo", "dw-route"},
    "dw-app": {"dw-geo", "dw-route", "dw-nav", "dw-voice"},
    # The composition root: it adapts every core type to the foreign interface.
    "dw-ffi": {"dw-app", "dw-backup", "dw-geo", "dw-nav", "dw-route", "dw-voice"},
    "uniffi-bindgen": set(),
}


def main() -> int:
    raw = subprocess.run(
        ["cargo", "metadata", "--format-version", "1", "--no-deps", "--locked"],
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=120,
    ).stdout
    packages = json.loads(raw)["packages"]
    members = {package["name"] for package in packages}
    errors = []
    for package in sorted(packages, key=lambda item: item["name"]):
        name = package["name"]
        if name not in ALLOWED:
            errors.append(f"{name}: not listed in ALLOWED, decide what it may depend on")
            continue
        for dependency in package["dependencies"]:
            if dependency.get("kind") == "dev":
                continue
            target = dependency["name"]
            if target in members and target not in ALLOWED[name]:
                errors.append(f"{name} must not depend on {target}")
    if errors:
        print("\n".join(errors))
        return 1
    print(f"crate graph ok ({len(members)} crates)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
