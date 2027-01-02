"""Decides which CI jobs a run needs. Skipping happens inside the run, so ci-ok always reports."""

import json
import os
import subprocess
from pathlib import Path

# Files that cannot change the app. Anything not listed here counts for the app.
NOT_APP_DIRS = ("context/", "docs/", "src/", "system/", "webroot/", "tests/")
NOT_APP_FILES = {
    "README.md",
    "CHANGELOG.md",
    "LICENSE",
    "action.sh",
    "build.sh",
    "customize.sh",
    "default-config",
    "module.prop",
    "pack.sh",
    "sepolicy.rule",
    "service.sh",
    "uninstall.sh",
    "update.json",
}

# The old Magisk module, removed in step 2 of the plan.
MODULE_DIRS = ("src/", "system/", "webroot/", "tests/", ".github/")
MODULE_FILES = {"default-config", "module.prop", "sepolicy.rule", "update.json"}


def _module_shell_script(path):
    return "/" not in path and path.endswith(".sh")


def _module_unit(path):
    return path.startswith(MODULE_DIRS) or path in MODULE_FILES or _module_shell_script(path)


def _module_full(path):
    """Changes that can break any Android version, so the module boots all four images."""
    return (
        path in {".github/workflows/ci.yml", "tests/RemoveSentinel.java", "tests/verify_elf.sh", "build.sh", "pack.sh"}
        or path.startswith("src/jni/")
        or (path.startswith("tests/android_") and path.endswith(".sh"))
    )


def _module_android(path):
    return (
        _module_full(path)
        or path.startswith(("src/", "system/"))
        or path in {"default-config", "sepolicy.rule", "module.prop"}
        or _module_shell_script(path)
    )


def _app(path):
    return not (path.startswith(NOT_APP_DIRS) or path in NOT_APP_FILES)


def _module_images(full):
    images = [
        {"api": 29, "target": "default", "pagesize": 4096},
        {"api": 34, "target": "default", "pagesize": 4096},
        {"api": 35, "target": "default", "pagesize": 4096},
        {"api": 35, "target": "google_apis_ps16k", "pagesize": 16384},
    ]
    if not full:
        images = [i for i in images if i["target"] == "default" and i["api"] in (29, 35)]
    return {"include": images}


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
        module = full or any(map(_module_unit, files))
        module_android = full or any(map(_module_android, files))
        module_full = full or any(map(_module_full, files))
        e2e_full = codeql = full
    else:
        app = module = module_android = codeql = True
        e2e_full = event != "workflow_dispatch" or full_dispatch
        module_full = e2e_full
    return {
        "app": app,
        "module": module,
        "module_android": module_android,
        "codeql": codeql,
        "module_matrix": _module_images(module_full),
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


def _is_ancestor(older, newer):
    return subprocess.run(["git", "merge-base", "--is-ancestor", older, newer]).returncode == 0


def _rev_parse(ref):
    return subprocess.run(
        ["git", "rev-parse", ref],
        check=True,
        capture_output=True,
        text=True,
    ).stdout.strip()


def _run_title(pr_number, base_sha):
    return f"ci pr #{pr_number} base {base_sha}"


def _last_green_sha(runs_payload, pr_number, head_repo, base_ref, base_sha):
    """Returns head_sha of the newest green run proven to have tested this exact PR and base."""
    if not (pr_number and head_repo and base_ref and base_sha):
        return ""
    expected_title = _run_title(pr_number, base_sha)
    for run in runs_payload.get("workflow_runs") or []:
        if (run.get("head_repository") or {}).get("full_name") != head_repo:
            continue
        if run.get("display_title") != expected_title:
            continue
        prs = run.get("pull_requests") or []
        if not any(
            pr.get("number") == pr_number and (pr.get("base") or {}).get("ref") == base_ref
            for pr in prs
        ):
            continue
        sha = run.get("head_sha") or ""
        if sha:
            return sha
    return ""


def _load_json(path):
    if not path or not Path(path).is_file():
        return {}
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except ValueError:
        return {}


def _since(commit, head, base):
    """Files changed since a green commit, or None when that run does not vouch for the current merge.

    A run tests the branch merged into its base. If the green commit does not contain today's base,
    the base has moved and the merge result is new.
    """
    if not commit or not _is_ancestor(commit, head) or not _is_ancestor(base, commit):
        return None
    return _changed(f"{commit}..{head}")


def main():
    event = os.environ["GITHUB_EVENT_NAME"]
    files, since_green = [], None
    if event == "pull_request":
        files = _changed(f"{os.environ['BASE_SHA']}...{os.environ['HEAD_SHA']}")
        # The checkout is the merge commit, so its first parent is the base this run really tests.
        actual_base = _rev_parse("HEAD^1")
        pr_number = int(os.environ.get("PR_NUMBER") or 0)
        last_green = _last_green_sha(
            _load_json(os.environ.get("GREEN_RUNS_FILE", "")),
            pr_number,
            os.environ.get("HEAD_REPO", ""),
            os.environ.get("BASE_REF", ""),
            actual_base,
        )
        since_green = _since(last_green, os.environ["HEAD_SHA"], actual_base)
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
