"""ci-ok: one verdict for the whole run, plus a table of how long each job took."""

import json
import os
import sys
from datetime import datetime

# Job name in ci.yml -> the plan output that selects it. None: always runs.
JOBS = {
    "plan": None,
    "lint": None,
    "kotlin": "app",
    "build": "app",
    "e2e": "app",
    "module-test": "module",
    "webui-browser": "module",
    "module-build": "module",
    "android-emulator": "module_android",
    "android-arm64": "module_android",
    "magisk-upgrade": "module_android",
    "codeql": "codeql",
}


def failures(needs, selection, checksums):
    found = [f"{name}: no rule in gate.py" for name in needs if name not in JOBS]
    for name, flag in JOBS.items():
        if name not in needs:
            found.append(f"{name}: missing from the needs of ci-ok")
            continue
        result = needs[name]["result"]
        # Unknown selection (the plan failed) counts as selected.
        selected = flag is None or selection.get(flag, True)
        if result != "success" and not (result == "skipped" and not selected):
            found.append(f"{name}: {result}")
    if not checksums:
        found.append(
            "gradle/verification-metadata.xml is missing: "
            "commit the dependency-checksums artifact of the checksums job"
        )
    return found


def _duration(seconds):
    return f"{seconds // 60}m {seconds % 60:02d}s"


def timing(jobs):
    def moment(text):
        return datetime.fromisoformat(text.replace("Z", "+00:00"))

    done = [j for j in jobs if j["completed_at"] and j["started_at"] and j["conclusion"] != "skipped"]
    rows = sorted(
        ((int((moment(j["completed_at"]) - moment(j["started_at"])).total_seconds()), j) for j in done),
        key=lambda row: (-row[0], row[1]["name"]),
    )
    table = "| Job | Result | Time |\n| --- | --- | --- |\n"
    table += "".join(f"| {j['name']} | {j['conclusion']} | {_duration(s)} |\n" for s, j in rows)
    if done:
        wall = max(moment(j["completed_at"]) for j in done) - min(moment(j["started_at"]) for j in done)
        table += f"\nFrom first start to last end: {_duration(int(wall.total_seconds()))}.\n"
    return table


def main(jobs_file):
    needs = json.loads(os.environ["NEEDS"])
    outputs = needs.get("plan", {}).get("outputs", {})
    selection = {name: value == "true" for name, value in outputs.items() if value in ("true", "false")}
    with open(jobs_file, encoding="utf-8") as file:
        table = timing([job for page in json.load(file) for job in page["jobs"]])
    print(table)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(table, file=summary)
    found = failures(needs, selection, selection.get("checksums", False))
    for failure in found:
        print(f"::error::{failure}")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
