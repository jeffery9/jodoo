#!/usr/bin/env python3
"""Verify a release tag matches the authoritative identity in release.py."""

import argparse
import re
import sys

REQUIRED = ("product", "edition", "version", "version_info", "serie", "major_version", "codename")
STRING = re.compile(r'^\s*([a-z_]+)\s*=\s*"([^"]*)"\s*$')
TUPLE = re.compile(r'^\s*version_info\s*=\s*\(([^)]*)\)\s*$')
INTEGER = re.compile(r'^\s*([a-z_]+)\s*=\s*(\d+)\s*$')


def load_release(path):
    data = {}
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            match = TUPLE.match(line)
            if match:
                data["version_info"] = [
                    item.strip().strip('"') for item in match.group(1).split(",") if item.strip()
                ]
                continue
            match = STRING.match(line)
            if match:
                data[match.group(1)] = match.group(2)
                continue
            match = INTEGER.match(line)
            if match:
                data[match.group(1)] = int(match.group(2))
    missing = [key for key in REQUIRED if key not in data]
    if missing:
        raise ValueError("release.py is missing: " + ", ".join(missing))
    version = data["version"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("release.py version must be major.minor.patch: " + version)
    parts = [int(part) for part in version.split(".")]
    info = data["version_info"]
    if len(info) < 3 or [int(value) for value in info[:3]] != parts:
        raise ValueError("version_info disagrees with version: " + version)
    if data["serie"] != ".".join(str(part) for part in parts[:2]):
        raise ValueError("serie disagrees with version: " + version)
    if data["major_version"] != parts[0]:
        raise ValueError("major_version disagrees with version: " + version)
    return data


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", required=True)
    parser.add_argument("--release", default="release.py")
    args = parser.parse_args()
    try:
        data = load_release(args.release)
    except (OSError, ValueError) as error:
        print("invalid release identity: " + str(error), file=sys.stderr)
        return 1
    expected = "v" + data["version"]
    if args.tag != expected:
        print("tag " + args.tag + " does not match release.py version " + expected, file=sys.stderr)
        return 1
    print("release " + data["version"] + " (" + data["edition"] + ") verified for " + args.tag)
    return 0


if __name__ == "__main__":
    sys.exit(main())
