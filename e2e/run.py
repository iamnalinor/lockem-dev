#!/usr/bin/env python3
"""Runs the end-to-end tests on a CI emulator. How to use it: context/e2e.md."""

import argparse
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from harness import keys, scenario  # noqa: E402
from harness.device import Device  # noqa: E402

# A file name holds 255 bytes. The rest is for the suffix that makes it unique.
NAME_BYTES = 200


class Result(unittest.TextTestResult):
    """Saves the state of the emulator at the moment of a failure, before the test cleans up."""

    folder = None
    device = None

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self._saved = set()

    def _unique_folder(self, test):
        base = re.sub(r"[^\w.-]+", "_", test.id()).strip("_") or "failure"
        base = base.encode()[:NAME_BYTES].decode(errors="ignore")
        name = base
        index = 2
        while name in self._saved or (self.folder / name).exists():
            name = f"{base}-{index}"
            index += 1
        self._saved.add(name)
        return self.folder / name

    def _save(self, test):
        device = self.device or scenario.Scenario.config.device
        device.save_state(self._unique_folder(test))

    def addError(self, test, err):
        super().addError(test, err)
        self._save(test)

    def addFailure(self, test, err):
        super().addFailure(test, err)
        self._save(test)

    def addSubTest(self, test, subtest, err):
        super().addSubTest(test, subtest, err)
        if err is not None:
            self._save(subtest)


def run_once(folder, pattern):
    Result.folder = folder
    loader = unittest.TestLoader()
    loader.testNamePatterns = [f"*{pattern}*"] if pattern else None
    suite = loader.discover(str(ROOT / "tests"), top_level_dir=str(ROOT))
    result = unittest.TextTestRunner(verbosity=2, resultclass=Result, durations=5).run(suite)
    # A run that checked nothing, or not everything, is not green.
    return result.wasSuccessful() and result.testsRun > 0 and not result.skipped


def positive(text):
    number = int(text)
    if number < 1:
        raise argparse.ArgumentTypeError(f"must be at least 1, not {number}")
    return number


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--tools", type=Path, required=True, help="folder with the test apps and the keys program")
    parser.add_argument("--lockem", nargs=2, metavar=("APK", "PACKAGE"), required=True)
    parser.add_argument("--repeat", type=positive, default=1, help="run everything this many times, stop at a failure")
    parser.add_argument("--only", default="", help="part of a test name")
    options = parser.parse_args()

    out = ROOT / "out"
    device = Device(options.serial)
    device.adb("push", str(options.tools / "keys"), keys.TOOL)
    device.shell("chmod", "755", keys.TOOL)
    apk, package = options.lockem
    roles = ("plain", "account", "admin")
    scenario.Scenario.config = scenario.Config(
        device=device,
        test_apps={f"lockem.test.{role}": next(options.tools.rglob(f"*-{role}-debug.apk")) for role in roles},
        lockem_apk=Path(apk),
        lockem_package=package,
        out=out,
    )
    for left_over in (*scenario.Scenario.config.test_apps, package):
        if device.installed(left_over):
            device.uninstall(left_over)
    for number in range(1, options.repeat + 1):
        print(f"=== API {device.api}, run {number} of {options.repeat}", flush=True)
        if not run_once(out / f"run-{number:02}", options.only):
            print(f"::error::API {device.api}: run {number} of {options.repeat} failed")
            return 1
    print(f"PASS: API {device.api}, {options.repeat} run(s) in a row")
    return 0


if __name__ == "__main__":
    sys.exit(main())
