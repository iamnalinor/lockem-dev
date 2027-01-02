"""ADB from the app itself: pairing, starting the daemon, and getting it back without the person."""

import re

from harness import checks
from harness.checks import eventually, expect_setting
from harness.daemon import Daemon, set_up
from harness.device import wait_until
from harness.scenario import Scenario
from harness.wireless import KEY_LIFETIME, USB, WIRELESS, Wireless

LOCK, UNLOCK = "114c,115c,114c", "115c,114c,115c"
MAY_CHANGE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"


class AdbScenario(Scenario):
    def setUp(self):
        super().setUp()
        self.wireless = Wireless(self.device, self.ui)
        self.addCleanup(self._put_back, {name: checks.setting(self.device, "global", name) for name in (WIRELESS, KEY_LIFETIME)})
        self.package = self.install_lockem()
        self.daemon = Daemon(self.device, self.package)
        self.addCleanup(self.daemon.clean_up)
        # The app must not start a daemon again while the test cleans up.
        self.addCleanup(self.device.shell, "am", "force-stop", self.package)

    def _put_back(self, settings):
        self.wireless.close_settings()
        for name, value in settings.items():
            if value is None:
                self.device.shell("settings", "delete", "global", name)
            else:
                self.device.shell("settings", "put", "global", name, value)
        self.wireless.turn_wifi(True)

    def has_right_to_settings(self):
        package = self.device.shell("dumpsys", "package", self.package)
        return f"{MAY_CHANGE_SETTINGS}: granted=true" in package

    def prepare(self):
        """After the setup: the network is allowed, the daemon trusts the app, and the app keeps it alive."""
        self.wireless.allow_this_network()
        set_up(self.daemon, LOCK, UNLOCK, [])
        self.assertEqual(self.daemon.drive("adb-trust"), "ok")
        self.daemon.drive("keeper", "on")
        self.expect_the_daemon()

    def expect_the_daemon(self):
        """Without asking the app, because that would start it."""
        wait_until("the daemon runs", lambda: len(self.daemon.processes()) == 1, timeout=120)


class PairingTest(AdbScenario):
    def test_code_goes_into_the_notification(self):
        if self.device.api >= 33:
            self.device.shell("pm", "grant", self.package, "android.permission.POST_NOTIFICATIONS")
        self.wireless.allow_this_network()
        code = self.wireless.open_pairing_window()
        self.daemon.drive("ask-code")
        wrong = f"{(int(code) + 1) % 1_000_000:06}"
        self.wireless.type_into_notification("Enter code", wrong)
        self.expect_answer("WRONG_CODE")

        self.device.shell("cmd", "statusbar", "collapse")
        code = self.wireless.open_pairing_window()
        self.wireless.type_into_notification("Enter code", code)
        self.expect_answer("PAIRED")
        self.device.shell("cmd", "statusbar", "collapse")

    def expect_answer(self, answer):
        wait_until(f"the answer is {answer}", lambda: self.daemon.drive("pair-result") == answer)

    def test_says_why_it_cannot_pair(self):
        self.wireless.allow_this_network()
        self.assertEqual(self.daemon.drive("pair", "123456"), "NO_PAIRING_WINDOW")
        self.wireless.turn_wifi(False)
        self.assertEqual(self.daemon.drive("pair", "123456"), "NO_WIFI")


class ConnectionTest(AdbScenario):
    def test_first_connection_sets_everything_up(self):
        self.wireless.allow_this_network()
        self.assertFalse(self.has_right_to_settings())
        self.assertRegex(self.daemon.drive("adb-run", "id"), r"^0 uid=2000\(shell\)")
        self.assertTrue(self.has_right_to_settings())
        expect_setting(self.device, "global", KEY_LIFETIME, "0")
        expect_setting(self.device, "global", USB, "1")
        # Arguments and exit codes go through as they are.
        self.assertEqual(self.daemon.drive("adb-run", "sh|-c|echo \"it's $0\"; exit 7|a  b"), "7 it's a  b\n")

    def test_notification_goes_away_with_the_connection(self):
        self.wireless.allow_this_network()
        self.daemon.drive("adb-run", "id")
        wait_until("no debugging notification", lambda: not self.wireless.debugging_notification_shown(), timeout=5)

    def test_switches_debugging_on_by_itself(self):
        self.wireless.allow_this_network()
        self.daemon.drive("adb-run", "id")
        self.device.shell("settings", "put", "global", WIRELESS, "0")
        self.assertRegex(self.daemon.drive("adb-run", "id"), r"^0 uid=2000")
        expect_setting(self.device, "global", WIRELESS, "1")

    def test_says_why_it_cannot_connect(self):
        self.wireless.forget_everything()
        self.device.shell("settings", "put", "global", WIRELESS, "0")
        self.wireless.turn_wifi(True)
        # Without the right to change settings only the person can switch it on.
        self.assertEqual(self.daemon.drive("adb-run", "id"), "DEBUGGING_OFF")
        self.device.shell("pm", "grant", self.package, MAY_CHANGE_SETTINGS)
        self.assertEqual(self.daemon.drive("adb-run", "id"), "NETWORK_NOT_ALLOWED")
        self.wireless.answer(allow=False)
        expect_setting(self.device, "global", WIRELESS, "0")
        self.wireless.turn_wifi(False)
        self.assertEqual(self.daemon.drive("adb-run", "id"), "NO_WIFI")


class KeeperTest(AdbScenario):
    def test_starts_the_daemon_and_gets_it_back(self):
        self.prepare()
        session = self.daemon.wait_until_connected()
        self.assertIn("LIGHT FULL APP", self.daemon.state())
        self.daemon.kill()
        self.daemon.wait_until_connected(after=session)

    def test_daemon_survives_without_wifi_and_returns_with_it(self):
        self.prepare()
        session = self.daemon.wait_until_connected()
        pid = self.daemon.pid()
        self.wireless.turn_wifi(False)
        self.assertEqual(self.daemon.pid(), pid)
        self.assertEqual(self.daemon.session(), session)

        self.daemon.kill()
        wait_until("the reason is known", lambda: self.daemon.drive("problem") == "NO_WIFI", timeout=60)
        self.wireless.turn_wifi(True)
        self.daemon.wait_until_connected(after=session)

    def test_comes_back_after_a_reboot_without_opening_the_app(self):
        self.prepare()
        self.daemon.wait_until_connected()
        self.device.reboot()
        self.expect_the_daemon()
        self.daemon.wait_until_connected()

    def test_remembers_what_the_settings_were(self):
        self.device.shell("settings", "put", "global", KEY_LIFETIME, "1234567")
        self.prepare()
        expect_setting(self.device, "global", KEY_LIFETIME, "0")
        saved = dict(re.findall(r"(\w+)=(\w+)", self.daemon.drive("originals")))
        self.assertEqual(saved[KEY_LIFETIME], "1234567")
        eventually(expect_setting, self.device, "global", WIRELESS, "1")
