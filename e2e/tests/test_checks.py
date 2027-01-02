"""Every check passes on the state it names and fails on every other one."""

from harness import checks
from harness.checks import App, eventually
from harness.device import CommandFailed, wait_until
from harness.scenario import ACCOUNT, ACCOUNT_TYPE, ADMIN, ADMIN_COMPONENT, PLAIN, Scenario

STATES = (App.VISIBLE, App.HIDDEN, App.DISABLED, App.HIDDEN | App.DISABLED)


class AppStateTest(Scenario):
    def _only(self, state, launcher):
        checks.expect_app(self.device, PLAIN, state)
        for other in STATES:
            if other != state:
                with self.assertRaises(AssertionError, msg=f"{state} passes for {other}"):
                    checks.expect_app(self.device, PLAIN, other)
        # The launcher is a second witness that does not read the same flags.
        self.assertEqual(checks.in_launcher(self.device, PLAIN), launcher)

    def _disable(self):
        self.device.shell("pm", "disable-user", "--user", "0", PLAIN)

    def test_visible_hidden_and_disabled_are_three_states(self):
        self.install(PLAIN)
        self.make_device_owner()
        self._only(App.VISIBLE, launcher=True)
        self._disable()
        self._only(App.DISABLED, launcher=False)
        self.command(ADMIN, "hide", package=PLAIN)
        self._only(App.HIDDEN | App.DISABLED, launcher=False)
        self.command(ADMIN, "show", package=PLAIN)
        self._only(App.DISABLED, launcher=False)
        self.device.shell("pm", "enable", PLAIN)
        self._only(App.VISIBLE, launcher=True)
        self.command(ADMIN, "hide", package=PLAIN)
        self._only(App.HIDDEN, launcher=False)
        self.command(ADMIN, "show", package=PLAIN)
        self._only(App.VISIBLE, launcher=True)

    def test_an_absent_app_has_no_state(self):
        for state in STATES:
            with self.assertRaisesRegex(AssertionError, "not installed"):
                checks.expect_app(self.device, PLAIN, state)
        self.assertFalse(checks.in_launcher(self.device, PLAIN))
        self.assertFalse(self.device.installed(PLAIN))
        self.install(PLAIN)
        self.assertTrue(self.device.installed(PLAIN))

    def test_eventually_waits_but_not_forever(self):
        self.install(PLAIN)
        eventually(checks.expect_app, self.device, PLAIN, App.VISIBLE)
        with self.assertRaisesRegex(AssertionError, "expected"):
            eventually(checks.expect_app, self.device, PLAIN, App.HIDDEN, timeout=1)


class ProcessTest(Scenario):
    COMMAND = "sleep 86399"

    def _start(self):
        process = self.device.background(*self.COMMAND.split(), terminal=True)
        self.addCleanup(process.close)

    def _running(self, count):
        self.assertEqual(len(checks.processes(self.device, self.COMMAND)), count)

    def test_alive_dead_and_doubled(self):
        checks.expect_no_process(self.device, self.COMMAND)
        with self.assertRaises(AssertionError):
            checks.expect_one_process(self.device, self.COMMAND)

        self._start()
        eventually(checks.expect_one_process, self.device, self.COMMAND)
        first = checks.expect_one_process(self.device, self.COMMAND)
        self.assertEqual(first.user, "shell")
        with self.assertRaises(AssertionError):
            checks.expect_no_process(self.device, self.COMMAND)
        # A name that only starts the same is another program.
        checks.expect_no_process(self.device, "sleep 8639")

        self._start()
        eventually(self._running, 2)
        with self.assertRaises(AssertionError):
            checks.expect_one_process(self.device, self.COMMAND)

        self.device.shell("kill", "-9", str(first.pid))
        eventually(checks.expect_one_process, self.device, self.COMMAND)
        second = checks.expect_one_process(self.device, self.COMMAND)
        self.assertNotEqual(first.pid, second.pid)
        self.device.shell("kill", "-9", str(second.pid))
        eventually(checks.expect_no_process, self.device, self.COMMAND)
        with self.assertRaises(AssertionError):
            checks.expect_one_process(self.device, self.COMMAND)

    def test_a_dead_process_that_nobody_collected_is_not_alive(self):
        # The shell becomes a program that never collects its child.
        parent = self.device.background("sh", "-c", f"{self.COMMAND} & echo $!; exec sleep 86398", terminal=True)
        self.addCleanup(parent.close)
        pid = parent.wait_for(r"(\d+)").group(1)
        eventually(checks.expect_one_process, self.device, self.COMMAND)
        eventually(checks.expect_one_process, self.device, "sleep 86398")
        self.device.shell("kill", "-9", pid)
        eventually(checks.expect_no_process, self.device, self.COMMAND)
        self.assertIn("State:\tZ", self.device.shell("cat", f"/proc/{pid}/status"))


class SettingTest(Scenario):
    NAME = "lockem_e2e"

    def test_value_empty_and_absent_are_different(self):
        self.addCleanup(self.device.shell, "settings", "delete", "global", self.NAME)
        # "null" is what `settings get` prints for an absent one.
        values = ("1", "", "null", "a=b c", None)
        for value in values:
            if value is None:
                self.device.shell("settings", "delete", "global", self.NAME)
            else:
                self.device.shell("settings", "put", "global", self.NAME, value)
            with self.subTest(value):
                checks.expect_setting(self.device, "global", self.NAME, value)
                for other in values:
                    if other != value:
                        with self.assertRaises(AssertionError, msg=f"{value!r} passes for {other!r}"):
                            checks.expect_setting(self.device, "global", self.NAME, other)

    def test_namespaces_are_separate(self):
        self.addCleanup(self.device.shell, "settings", "delete", "secure", self.NAME)
        self.device.shell("settings", "put", "secure", self.NAME, "1")
        checks.expect_setting(self.device, "secure", self.NAME, "1")
        checks.expect_setting(self.device, "global", self.NAME, None)


class NotificationTest(Scenario):
    def setUp(self):
        super().setUp()
        for package in (PLAIN, ACCOUNT):
            self.install(package)
            if self.device.api >= 33:
                self.device.shell("pm", "grant", package, "android.permission.POST_NOTIFICATIONS")

    def test_shown_and_gone(self):
        checks.expect_no_notifications(self.device, PLAIN)
        self.command(PLAIN, "notify")
        eventually(checks.expect_notifications, self.device, PLAIN, 1)
        with self.assertRaises(AssertionError):
            checks.expect_no_notifications(self.device, PLAIN)
        # One app's notification is not another's.
        checks.expect_no_notifications(self.device, ACCOUNT)
        self.command(PLAIN, "cancel")
        eventually(checks.expect_no_notifications, self.device, PLAIN)
        with self.assertRaises(AssertionError):
            checks.expect_notifications(self.device, PLAIN, 1)


class AccountAndAdminTest(Scenario):
    def test_account_comes_and_goes(self):
        self.assertEqual(checks.accounts(self.device, ACCOUNT_TYPE), [])
        self.add_account()
        self.assertEqual(checks.accounts(self.device, ACCOUNT_TYPE), ["test"])
        self.assertEqual(checks.accounts(self.device, "another.type"), [])
        self.command(ACCOUNT, "remove-account")
        self.assertEqual(checks.accounts(self.device, ACCOUNT_TYPE), [])

    def test_an_account_keeps_device_owner_away(self):
        self.add_account()
        with self.assertRaises(CommandFailed):
            self.make_device_owner()
        self.assertIsNone(checks.device_owner(self.device))
        # Android takes the admin rights of the refused app back a moment later.
        wait_until("no admin", lambda: not checks.is_admin(self.device, ADMIN_COMPONENT))
        self.command(ACCOUNT, "remove-account")
        self.device.shell("dpm", "set-device-owner", "--user", "0", ADMIN_COMPONENT)
        self.assertEqual(checks.device_owner(self.device), ADMIN_COMPONENT)

    def test_admin_is_not_an_owner(self):
        self.assertFalse(checks.is_admin(self.device, ADMIN_COMPONENT))
        self.make_admin()
        self.assertTrue(checks.is_admin(self.device, ADMIN_COMPONENT))
        self.assertIsNone(checks.device_owner(self.device))

    def test_a_refused_command_is_an_error(self):
        # Not a Device Owner, so Android refuses, and the test must not go on as if it worked.
        self.install(ADMIN)
        with self.assertRaises(AssertionError):
            self.command(ADMIN, "hide", package=PLAIN)
