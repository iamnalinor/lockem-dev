"""Root mode with Magisk: what the app itself does, without the rights of adb."""

from harness import magisk
from harness.checks import App, eventually, expect_app
from harness.daemon import Daemon, set_up
from harness.device import wait_until
from harness.keys import VOLUME_DOWN, VOLUME_UP, click, hold, sequence, shift
from harness.scenario import PLAIN, Scenario

LOCK, LOCK_KEYS = "114c,115c,114c", sequence(click(VOLUME_DOWN), click(VOLUME_UP), click(VOLUME_DOWN))
UNLOCK, UNLOCK_KEYS = "115c,114c,115c", sequence(click(VOLUME_UP), click(VOLUME_DOWN), click(VOLUME_UP))
HIDDEN = App.DISABLED | App.HIDDEN
PIN = "1234"


class RootScenario(Scenario):
    def setUp(self):
        super().setUp()
        magisk.install_manager(self)
        self.package = self.install_lockem()
        self.install(PLAIN)
        self.everything = (PLAIN, magisk.PACKAGE, self.package)
        self.daemon = Daemon(self.device, self.package, "root")
        self.addCleanup(self._clean_up)

    def _clean_up(self):
        self.device.run_adbd_as("root")
        try:
            self.device.shell("pm", "disable-user", "--user", "0", self.package)
            self.daemon.clean_up()
            for package in self.everything:
                self.device.shell("pm", "unhide", "--user", "0", package)
                self.device.shell("pm", "enable", "--user", "0", package)
        finally:
            self.device.run_adbd_as("unroot")

    def connect(self, *apps):
        """The setup is over, and the daemon waits for the combo that hides these apps."""
        magisk.grant(self, self.package)
        set_up(self.daemon, LOCK, UNLOCK, apps)
        self.assertEqual(self.daemon.drive("trust"), "ok")
        self.daemon.drive("keeper", "on")
        return self.daemon.wait_until_connected()

    def expect_all(self, state):
        for package in self.everything:
            expect_app(self.device, package, state)

    def hide_everything(self):
        self.plug_in_keys().play(LOCK_KEYS)
        eventually(self.expect_all, HIDDEN)

    def return_everything(self):
        self.plug_in_keys().play(shift(UNLOCK_KEYS, 500))
        eventually(self.expect_all, App.VISIBLE)

    def wait_for_the_boot_script(self):
        wait_until("the daemon runs", lambda: len(self.daemon.processes()) == 1, timeout=60)


class AccessTest(RootScenario):
    def test_root_is_refused_until_the_person_allows_it(self):
        set_up(self.daemon, LOCK, UNLOCK, [PLAIN])
        self.assertEqual(self.daemon.drive("trust"), "ROOT_DENIED")
        self.daemon.expect_gone()
        session = self.connect(PLAIN)
        self.assertIn("ROOT FULL APP", self.daemon.state())
        self.assertEqual(self.daemon.drive("autostart"), "false")

        # Once it runs, the daemon needs nobody's permission.
        magisk.deny(self, self.package)
        keys = self.plug_in_keys()
        keys.play(LOCK_KEYS)
        eventually(expect_app, self.device, PLAIN, HIDDEN)
        eventually(self.daemon.expect_event, f"hide {PLAIN} Done")
        keys.play(shift(UNLOCK_KEYS, 500))
        eventually(expect_app, self.device, PLAIN, App.VISIBLE)

        magisk.run_as_root(self.device, f"kill -9 {self.daemon.pid()}")
        wait_until("the reason is known", lambda: self.daemon.drive("problem") == "ROOT_DENIED", timeout=60)
        magisk.grant(self, self.package)
        self.daemon.drive("keeper", "on")
        self.daemon.wait_until_connected(after=session)


class RebootTest(RootScenario):
    def test_returns_everything_when_lockem_is_hidden_too(self):
        self.connect(*self.everything)
        self.hide_everything()
        self.device.reboot()
        self.expect_all(HIDDEN)
        self.wait_for_the_boot_script()
        self.return_everything()
        wait_until("the app knows that the script works", lambda: self.daemon.drive("autostart") == "true")

    def test_update_of_hidden_lockem_loses_nothing(self):
        self.connect(*self.everything)
        self.hide_everything()
        self.device.install(self.config.lockem_apk)
        self.device.reboot()
        self.wait_for_the_boot_script()
        self.return_everything()
        self.assertEqual(self.daemon.drive("trust"), "ok")

    def test_safe_mode_changes_nothing(self):
        self.connect(*self.everything)
        self.hide_everything()
        magisk.run_as_root(self.device, "setprop persist.sys.safemode 1")
        self.device.reboot()
        self.assertEqual(self.device.property("ro.sys.safemode"), "1")
        self.device.reboot()
        self.assertNotEqual(self.device.property("ro.sys.safemode"), "1")
        self.expect_all(HIDDEN)
        self.wait_for_the_boot_script()
        self.return_everything()

    def test_volume_down_after_a_reboot_returns_everything(self):
        self.connect(*self.everything)
        self.hide_everything()
        self.device.shell("locksettings", "set-pin", PIN)
        self.addCleanup(self.device.shell, "locksettings", "clear", "--old", PIN)
        self.device.reboot(pin=True)
        keys = self.plug_in_keys()
        self.wait_for_the_boot_script()
        self.device.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.device.shell("wm", "dismiss-keyguard")
        self.ui.wait_for("1")  # the key of the PIN pad
        self.device.shell("input", "text", PIN)
        self.device.shell("input", "keyevent", "KEYCODE_ENTER")
        keys.play(hold(VOLUME_DOWN, 8000))
        eventually(self.expect_all, App.VISIBLE)
