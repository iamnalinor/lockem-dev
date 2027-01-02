"""Decides which CI jobs a run needs. Skipping happens inside the run, so ci-ok always reports."""

import json
import os
import subprocess
from pathlib import Path

# Files that cannot change the app. Anything not listed here counts for the app.
NOT_APP_DIRS = ("context/", "docs/", "daemon/tests/")
NOT_APP_FILES = {"README.md", "CHANGELOG.md", "LICENSE", ".clang-format"}

# Files that can affect the C daemon or its host tests.
DAEMON_DIRS = ("daemon/", ".github/")
DAEMON_FILES = {".clang-format"}


def _app(path):
    return not (path.startswith(NOT_APP_DIRS) or path in NOT_APP_FILES)


def _daemon(path):
    return path.startswith(DAEMON_DIRS) or path in DAEMON_FILES


def _e2e_images(full):
    # Android 11 and 17 on every push, everything in between with the full set.
    apis = ["30", "31", "32", "33", "34", "35", "36", "37.0"] if full else ["30", "37.0"]
    images = [{"api": api, "target": "default", "pagesize": 4096} for api in apis]
    if full:
        images.append({"api": "37.0", "target": "google_apis_ps16k", "pagesize": 16384})
    return {"include": images}


def select(event, files, labels, since_green, full_dispatch):
    """files: changed against the base branch. since_green: changed since the last green run, or None."""
    if event == "pull_request":
        full = "full-ci" in labels
        # Notes pushed on top of a verified commit do not need the emulators again.
        notes_only = bool(since_green) and all(f.startswith("context/") for f in since_green)
        if notes_only and not full:
            files = []
        app = full or any(map(_app, files))
        daemon = full or any(map(_daemon, files))
        e2e_full = codeql = full
    else:
        app = daemon = codeql = True
        e2e_full = event != "workflow_dispatch" or full_dispatch
    return {
        "app": app,
        "daemon": daemon,
        "codeql": codeql,
        "e2e_matrix": _e2e_images(e2e_full),
    }


def _changed(revisions):
    diff = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", revisions, "--"],
        check=True,
        capture_output=True,
        text=True,
    )
    return diff.stdout.splitlines()


def _since(commit):
    """Files changed since a commit, or None when that commit is not part of this branch's history."""
    head = os.environ["HEAD_SHA"]
    if not commit or subprocess.run(["git", "merge-base", "--is-ancestor", commit, head]).returncode != 0:
        return None
    return _changed(f"{commit}..{head}")


def main():
    event = os.environ["GITHUB_EVENT_NAME"]
    files, since_green = [], None
    if event == "pull_request":
        files = _changed(f"{os.environ['BASE_SHA']}...{os.environ['HEAD_SHA']}")
        since_green = _since(os.environ["LAST_GREEN_SHA"])
    chosen = select(
        event,
        files,
        json.loads(os.environ["LABELS"] or "[]"),
        since_green,
        os.environ["FULL_MATRIX"] == "true",
    )
    chosen["checksums"] = Path("gradle/verification-metadata.xml").is_file()
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
        for name, value in chosen.items():
            line = f"{name}={json.dumps(value)}"
            print(line)
            print(line, file=out)


if __name__ == "__main__":
    main()
