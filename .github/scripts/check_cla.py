#!/usr/bin/env python3
"""Verify every external commit in a PR range carries a CLA sign-off matching its author."""

import argparse
import os
import re
import subprocess
import sys

SIGNOFF = re.compile(
    r"^Signed-off-by:\s*(.+?)\s*<([^<>@\s]+@[^<>@\s]+)>\s*$",
    re.IGNORECASE,
)
DEFAULT_MAINTAINERS = os.path.join(".github", "MAINTAINERS")


def git(*args):
    return subprocess.check_output(["git", *args], text=True)


def load_maintainers(path):
    if not path or not os.path.isfile(path):
        return set()
    with open(path, encoding="utf-8") as handle:
        return {
            line.strip().lower()
            for line in handle
            if line.strip() and not line.lstrip().startswith("#")
        }


def trailer_block(message):
    """Return the final contiguous non-empty block of lines (Git trailer block)."""
    lines = message.rstrip("\n").splitlines()
    end = len(lines)
    while end > 0 and not lines[end - 1].strip():
        end -= 1
    start = end
    while start > 0 and lines[start - 1].strip():
        start -= 1
    return lines[start:end]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, help="PR base commit SHA")
    parser.add_argument("--head", required=True, help="PR head commit SHA")
    parser.add_argument("--maintainers", default=DEFAULT_MAINTAINERS,
                        help="Newline-separated maintainer email allowlist")
    args = parser.parse_args()
    maintainers = load_maintainers(args.maintainers)

    raw = git("log", "--format=%H%n%an%n%ae%n%B%x00", "--reverse", f"{args.base}..{args.head}")
    records = [r for r in raw.split("\x00") if r.strip()]
    if not records:
        print("No commits in range; nothing to check.")
        return 0

    failures = []
    exempt = 0
    for record in records:
        lines = record.lstrip("\n").splitlines()
        if len(lines) < 4:
            failures.append("malformed git log record")
            continue
        sha, author, email = lines[0], lines[1], lines[2]
        if email.lower() in maintainers:
            exempt += 1
            continue
        body = "\n".join(lines[3:])
        signoffs = [SIGNOFF.match(line) for line in trailer_block(body)]
        valid = any(
            match is not None
            and match.group(1).strip()
            and match.group(2).lower() == email.lower()
            for match in signoffs
        )
        if not valid:
            failures.append(
                f"{sha[:12]} {author} <{email}>: "
                "missing Signed-off-by matching the commit author email"
            )

    if failures:
        print("CLA sign-off check failed:", file=sys.stderr)
        for failure in failures:
            print("  - " + failure, file=sys.stderr)
        print("Read CLA.md and sign commits with `git commit -s` (see CONTRIBUTING.md).",
              file=sys.stderr)
        return 1

    print(f"CLA sign-off OK for {len(records) - exempt} external commit(s)"
          f" ({exempt} maintainer-exempt).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
