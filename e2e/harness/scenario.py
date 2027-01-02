"""The base of every end-to-end test, with the emulator ready and cleaned up after each one."""

import re
import unittest
from dataclasses import dataclass
from pathlib import Path

from harness import checks
from harness.device import wait_until
from harness.keys import Keys, Recorder
from harness.ui import Ui

PLAIN, ACCOUNT, ADMIN = "lockem.test.plain", "lockem.test.account", "lockem.test.admin"
ACCOUNT_TYPE = "lockem.test.account"
ADMIN_COMPONENT = f"{ADMIN}/lockem.test.AdminReceiver"


@dataclass(frozen=True)
class Config:
    device: object
    test_apps: dict  # package -> APK
    lockem_apk: Path
    lockem_package: str
    out: Path  # files that CI keeps


class Scenario(unittest.TestCase):
    config = None  # run.py sets it

    def setUp(self):
        self.device = self.config.device
        self.ui = Ui(self.device)
        self.device.wake_and_unlock()

    def install(self, package):
        """Installs one of the test apps until the end of the test."""
        self.install_apk(self.config.test_apps[package], package)

    def install_lockem(self):
        """Returns the package name: it differs between the builds."""
        self.install_apk(self.config.lockem_apk, self.config.lockem_package)
        return self.config.lockem_package

    def install_apk(self, apk, package):
        """Installs any APK until the end of the test."""
        if self.device.installed(package):
            raise AssertionError(f"{package} was left by another test")
        self.device.install(apk)
        self.addCleanup(self.device.uninstall, package)

    def command(self, package, command, /, **extras):
        """Asks a test app to do something and returns when it is done."""
        answer = self.ask(package, command, **extras)
        if answer != "ok":
            raise AssertionError(f"{package} did not {command}: {answer}")

    def ask(self, package, command, /, **extras):
        """Like command, for a command that answers with something else than ok."""
        words = [word for name, value in extras.items() for word in ("--es", name, value)]
        # 32 is FLAG_INCLUDE_STOPPED_PACKAGES: a fresh app has never run.
        answer = self.device.shell(
            *("am", "broadcast", "-f", "32", "-n", f"{package}/lockem.test.Commands", "--es", "command", command),
            *words,
        )
        found = re.search(r'data="(.*)"', answer, re.DOTALL)
        if not found:
            raise AssertionError(f"{package} did not answer {command}: {answer}")
        return found.group(1)

    def add_account(self):
        """Installs the app with an account and adds the account."""
        self.install(ACCOUNT)
        wait_until(
            "Android registered the account type",
            lambda: f"{{type={ACCOUNT_TYPE}}}" in self.device.shell("dumpsys", "account"),
        )
        self.command(ACCOUNT, "add-account")

    def make_device_owner(self):
        """Installs the admin app and makes it Device Owner until the end of the test."""
        self.install(ADMIN)
        self.addCleanup(self._take_admin_rights)
        self.device.shell("dpm", "set-device-owner", "--user", "0", ADMIN_COMPONENT)

    def make_admin(self):
        """Installs the admin app and gives it plain device admin rights until the end of the test."""
        self.install(ADMIN)
        self.addCleanup(self._take_admin_rights)
        self.device.shell("dpm", "set-active-admin", "--user", "0", ADMIN_COMPONENT)

    def _take_admin_rights(self):
        if checks.is_admin(self.device, ADMIN_COMPONENT):
            self.device.shell("dpm", "remove-active-admin", "--user", "0", ADMIN_COMPONENT)
            wait_until("admin rights are gone", lambda: not checks.is_admin(self.device, ADMIN_COMPONENT))

    def plug_in_keys(self):
        keys = Keys(self.device)
        self.addCleanup(keys.close)
        return keys

    def record(self, keys):
        recorder = Recorder(self.device, keys)
        self.addCleanup(recorder.close)
        return recorder
