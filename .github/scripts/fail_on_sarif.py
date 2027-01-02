"""Turns CodeQL findings into a failed step: a warning counts as an error."""

import json
import sys
from pathlib import Path


def main(directory):
    count = 0
    files = sorted(Path(directory).rglob("*.sarif"))
    for file in files:
        for run in json.loads(file.read_text(encoding="utf-8"))["runs"]:
            for result in run.get("results", []):
                place = result.get("locations", [{}])[0].get("physicalLocation", {})
                path = place.get("artifactLocation", {}).get("uri", "?")
                line = place.get("region", {}).get("startLine", 1)
                print(f"::error file={path},line={line}::{result.get('ruleId')}: {result['message']['text']}")
                count += 1
    if not files:
        print("::error::CodeQL wrote no SARIF file")
        return 1
    print(f"{count} finding(s)")
    return 1 if count else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
