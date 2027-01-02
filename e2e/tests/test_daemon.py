"""The daemon on a whole Android: trust, sessions, real keys, and what is left when something dies."""

import contextlib
import os
import re
import subprocess
import tempfile
from pathlib import Path

from harness.checks import App, app_state, eventually, expect_app, expect_no_process
from harness.daemon import FAILED, NO_LIST, NOT_ALL, STARTED, UNTRUSTED, USAGE, Daemon, set_up
from harness.device import CommandFailed, wait_until
from harness.keys import POWER, VOLUME_DOWN, VOLUME_UP, click, hold, sequence, shift
from harness.scenario import ACCOUNT, PLAIN, Scenario

# Short presses of one key are also Android's own, so each combo has something Android ignores.
LOCK, LOCK_KEYS = "114c,115c,114c", sequence(click(VOLUME_DOWN), click(VOLUME_UP), click(VOLUME_DOWN))
UNLOCK, UNLOCK_KEYS = "115c,114c,115c", sequence(click(VOLUME_UP), click(VOLUME_DOWN), click(VOLUME_UP))


class DaemonScenario(Scenario):
    mode = "light"
    hidden = App.DISABLED

    def setUp(self):
        super().setUp()
        self.package = self.install_lockem()
        self.daemon = Daemon(self.device, self.package, self.mode)
        self.addCleanup(self.daemon.clean_up)
        self.install(PLAIN)

    def connect(self, **options):
        """Everything is set up, and the daemon waits for the combo that hides PLAIN."""
        set_up(self.daemon, LOCK, UNLOCK, [PLAIN], **options)
        self.daemon.trust()
        self.daemon.start()
        return self.daemon.wait_until_connected()

    def hide(self, keys):
        keys.play(LOCK_KEYS)
        eventually(expect_app, self.device, PLAIN, self.hidden)
        # The app arms the daemon for the way back after the last command.
        eventually(self.daemon.expect_event, f"hide {PLAIN} Done")

    def unhide(self, keys):
        keys.play(shift(UNLOCK_KEYS, 500))
        eventually(expect_app, self.device, PLAIN, App.VISIBLE)

    def block_the_return(self):
        """Another program with more rights hides PLAIN too, so Light cannot bring it back."""
        self.device.shell("su", "0", "pm", "hide", "--user", "0", PLAIN)
        self.addCleanup(self.unblock_the_return)

    def unblock_the_return(self):
        self.device.shell("su", "0", "pm", "unhide", "--user", "0", PLAIN)

    def expect_a_record_of_plain(self):
        self.assertIn(f"held {PLAIN}\n", self.device.shell("cat", f"{self.daemon.folder}/state"))
        self.assertIn("signer", self.daemon.files())


class StartTest(DaemonScenario):
    def test_trusted_daemon_connects_and_stays_alone(self):
        session = self.connect()
        self.assertIn("FULL APP", self.daemon.state())
        self.assertEqual(self.daemon.files(), ["courier.apk", "lock", "signer", "state"])
        modes = self.device.shell("stat", "-c", "%a %U", self.daemon.folder, f"{self.daemon.folder}/courier.apk")
        self.assertEqual(modes.split(), ["700", "shell", "400", "shell"])
        pid = self.daemon.pid()
        self.daemon.start()
        self.assertEqual(self.daemon.pid(), pid)
        self.assertEqual(self.daemon.session(), session)
        self.daemon.start("replace")
        self.assertNotEqual(self.daemon.pid(), pid)
        self.daemon.wait_until_connected(after=session)

    def test_nothing_runs_before_the_person_trusts_it(self):
        code, _ = self.daemon.run("daemon", "light", self.package, "app")
        self.assertEqual(code, UNTRUSTED)
        self.daemon.expect_gone()
        self.assertIsNone(self.daemon.files())

    def test_files_that_somebody_else_could_change_stop_everything(self):
        session = self.connect()
        keys = self.plug_in_keys()
        self.hide(keys)
        self.daemon.kill()
        state = f"{self.daemon.folder}/state"
        self.device.shell("chmod", "644", state)
        for command in (("daemon", self.mode, self.package, "app"), ("trust", self.package)):
            self.assertEqual(self.daemon.run(*command)[0], FAILED)
        expect_app(self.device, PLAIN, self.hidden)
        self.assertEqual(self.device.shell("stat", "-c", "%a", state).strip(), "644")
        self.device.shell("chmod", "600", state)
        self.daemon.start()
        self.daemon.wait_until_connected(after=session)
        self.unhide(keys)

    def test_second_trust_returns_everything_first(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.daemon.trust()
        expect_app(self.device, PLAIN, App.VISIBLE)
        self.daemon.expect_gone()
        self.assertEqual(self.daemon.files(), ["courier.apk", "lock", "signer"])

    def test_wrong_arguments_change_nothing(self):
        for arguments in (
            ("daemon", "light", self.package),
            ("daemon", "root", self.package, "app"),
            ("daemon", "light", "../evil", "app"),
            ("daemon", "light", self.package, "app", "now"),
            ("trust",),
            ("recover", "full", self.package),
        ):
            with self.subTest(arguments):
                self.assertEqual(self.daemon.run(*arguments)[0], USAGE)
        self.assertIsNone(self.daemon.files())

    def test_two_starts_at_once_give_one_daemon(self):
        set_up(self.daemon, LOCK, UNLOCK, [PLAIN])
        self.daemon.trust()
        program = self.daemon.program

        def start_two():
            both = [self.device.background(program, "daemon", "light", self.package, "app") for _ in range(2)]
            for command in both:
                self.addCleanup(command.close)
                self.assertEqual(command.wait_for_exit(), [])
            return self.daemon.pid()

        start_two()
        session = self.daemon.wait_until_connected()
        # Now the lock file names a dead daemon.
        self.daemon.kill()
        start_two()
        self.daemon.wait_until_connected(after=session)

    def test_start_survives_the_end_of_adb(self):
        set_up(self.daemon, LOCK, UNLOCK, [PLAIN])
        self.daemon.trust()
        command = self.device.background(
            self.daemon.program, "daemon", "light", self.package, "app", terminal=True
        )
        wait_until("the daemon runs", self.daemon.processes)
        command.close()
        self.daemon.wait_until_connected()
        self.daemon.pid()


class TrustTest(DaemonScenario):
    def test_trust_forgets_nobody_who_did_not_come_back(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.block_the_return()
        for options in ((), ("forget",), ()):
            code, output = self.daemon.run("trust", self.package, *options)
            self.assertEqual(code, NOT_ALL, output)
            self.assertIn(PLAIN, output)
            self.expect_a_record_of_plain()
        self.unblock_the_return()
        self.daemon.trust()
        expect_app(self.device, PLAIN, App.VISIBLE)

    def _with_another_signature(self, folder):
        """Lockem's own APK, signed with a key made for this test."""
        store, apk = Path(folder) / "other.p12", Path(folder) / "other.apk"
        tools = max(
            (Path(os.environ["ANDROID_HOME"]) / "build-tools").iterdir(),
            key=lambda path: [int(number) for number in re.findall(r"\d+", path.name)],
        )
        secret = ("-storepass", "lockem-e2e", "-keypass", "lockem-e2e")
        subprocess.run(
            ["keytool", "-genkeypair", "-keystore", store, "-storetype", "PKCS12", *secret, "-alias", "other"]
            + ["-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=other"],
            check=True,
            capture_output=True,
        )
        subprocess.run(
            [tools / "apksigner", "sign", "--ks", store, "--ks-pass", "pass:lockem-e2e"]
            + ["--out", apk, self.config.lockem_apk],
            check=True,
            capture_output=True,
        )
        return apk

    def test_lockem_with_another_signature_gets_nothing(self):
        self.connect()
        keys = self.plug_in_keys()
        self.hide(keys)
        self.block_the_return()
        with tempfile.TemporaryDirectory() as folder:
            other = self._with_another_signature(folder)
            self.daemon.kill()
            self.device.uninstall(self.package)
            self.device.install(other)
        code, _ = self.daemon.run("daemon", "light", self.package, "app")
        self.assertEqual(code, UNTRUSTED)
        self.expect_a_record_of_plain()
        self.unblock_the_return()
        code, _ = self.daemon.run("daemon", "light", self.package, "app")
        self.assertEqual(code, UNTRUSTED)
        self.daemon.expect_gone()
        # The app of the person comes back, and the one who asked learns nothing.
        expect_app(self.device, PLAIN, App.VISIBLE)
        self.assertEqual(self.daemon.state(), "off")
        set_up(self.daemon, LOCK, UNLOCK, [PLAIN])
        self.daemon.trust()
        self.daemon.start()
        self.daemon.wait_until_connected()


class SessionTest(DaemonScenario):
    def test_combos_hide_and_return(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.assertEqual(self.daemon.drive("presence", PLAIN), "HIDDEN")
        self.unhide(keys)
        self.assertEqual(self.daemon.drive("presence", PLAIN), "VISIBLE")
        self.assertEqual(self.daemon.drive("presence", "lockem.test.missing"), "GONE")

    def test_stopped_app_is_woken_by_the_combo(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.device.shell("am", "force-stop", self.package)
        self.unhide(keys)

    def test_apps_return_when_the_app_does_not_answer(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.daemon.drive("answers", "no")
        self.unhide(keys)
        # Every greeting says it until the app answers.
        eventually(lambda: self.assertIn("alone=COMBO", self.daemon.state()))
        self.assertEqual(self.daemon.drive("held"), PLAIN)
        self.daemon.drive("answers", "yes")
        self.device.shell("am", "force-stop", self.package)
        self.daemon.start()
        eventually(lambda: self.assertEqual(self.daemon.drive("held"), ""))

    def test_killed_daemon_remembers_what_to_return(self):
        keys = self.plug_in_keys()
        session = self.connect()
        self.hide(keys)
        self.daemon.kill()
        expect_app(self.device, PLAIN, self.hidden)
        self.daemon.start()
        self.daemon.wait_until_connected(after=session)
        self.assertIn(f"held=[{PLAIN}]", self.daemon.state())
        expect_app(self.device, PLAIN, self.hidden)
        self.unhide(keys)

    def test_settings_changed_without_a_daemon(self):
        keys = self.plug_in_keys()
        session = self.connect()
        self.daemon.kill()
        set_up(self.daemon, UNLOCK, LOCK, [PLAIN])
        self.daemon.start()
        self.daemon.wait_until_connected(after=session)
        keys.play(LOCK_KEYS)
        # The old combo does nothing. By the time the new one works, it would have.
        keys.play(shift(UNLOCK_KEYS, 4500))
        eventually(expect_app, self.device, PLAIN, self.hidden)
        eventually(self.daemon.expect_event, f"hide {PLAIN} Done")
        found = [event for event in self.daemon.events() if event.startswith("trigger")]
        self.assertEqual(len(found), 1, found)

    def test_update_of_lockem_replaces_the_daemon(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        pid, old = self.daemon.pid(), self.daemon.program
        self.device.install(self.config.lockem_apk)
        self.assertNotEqual(self.daemon.program, old)
        self.assertEqual(self.daemon.pid(), pid)
        self.daemon.start()
        self.assertNotEqual(self.daemon.pid(), pid)
        self.daemon.wait_until_connected()
        self.unhide(keys)

    def test_uninstalled_lockem_leaves_nothing_hidden(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.device.uninstall(self.package)
        self.addCleanup(self.device.install, self.config.lockem_apk)
        # Nobody is there to start the daemon again, so it looks by itself.
        keys.play(shift(UNLOCK_KEYS, 500))
        eventually(expect_app, self.device, PLAIN, App.VISIBLE)
        eventually(self.daemon.expect_gone)
        self.assertIsNone(self.daemon.files())

    def test_uninstalled_lockem_leaves_a_record_of_what_did_not_come_back(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.block_the_return()
        self.device.uninstall(self.package)
        self.addCleanup(self.device.install, self.config.lockem_apk)
        keys.play(shift(UNLOCK_KEYS, 500))
        eventually(self.daemon.expect_gone)
        self.expect_a_record_of_plain()
        self.unblock_the_return()
        self.device.install(self.config.lockem_apk)
        self.daemon.trust()
        expect_app(self.device, PLAIN, App.VISIBLE)

    def test_hidden_app_is_closed_and_not_in_recents(self):
        keys = self.plug_in_keys()
        self.connect()
        self.device.open_app(PLAIN)

        def expect_in_recents(wanted):
            self.assertEqual(f"{PLAIN}/" in self.device.shell("dumpsys", "activity", "recents"), wanted)

        eventually(expect_in_recents, True)
        self.hide(keys)
        eventually(expect_no_process, self.device, PLAIN)
        eventually(expect_in_recents, False)

    def test_daemon_that_is_not_needed_cleans_up(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        self.assertEqual(self.daemon.drive("stop"), "Stopped")
        expect_app(self.device, PLAIN, App.VISIBLE)
        eventually(self.daemon.expect_gone)
        self.assertIsNone(self.daemon.files())

    def test_screen_off_locks(self):
        keys = self.plug_in_keys()
        self.connect(auto_lock="SCREEN_OFF")
        keys.play(shift(click(POWER), 500))
        eventually(expect_app, self.device, PLAIN, self.hidden)
        self.daemon.expect_event("trigger LOCK AUTO")

    def test_combo_works_with_the_screen_off(self):
        keys = self.plug_in_keys()
        self.connect()
        keys.play(shift(click(POWER), 500))
        wait_until("the screen is off", lambda: not self.device.screen_is_on())
        self.hide(keys)


class RecoveryTest(DaemonScenario):
    def _recover(self):
        return self.daemon.run("recover", "light", self.package, timeout=120)

    def test_command_from_a_computer(self):
        keys = self.plug_in_keys()
        self.connect()
        self.hide(keys)
        with self.subTest("the daemon runs"):
            self.assertEqual(self._recover()[0], STARTED)
            expect_app(self.device, PLAIN, App.VISIBLE)
            eventually(lambda: self.assertNotIn("recover", self.daemon.files()))
        with self.subTest("nothing runs, and somebody else hid the app"):
            self.daemon.kill()
            self.device.shell("am", "force-stop", self.package)
            self.device.shell("pm", "disable-user", "--user", "0", PLAIN)
            self.assertEqual(self._recover()[0], STARTED)
            expect_app(self.device, PLAIN, App.VISIBLE)

    def test_computer_without_a_list_says_so(self):
        self.daemon.drive("mode", "LIGHT")
        self.daemon.trust()
        self.assertEqual(self._recover()[0], NO_LIST)
        # An empty list is an answer too.
        set_up(self.daemon, LOCK, UNLOCK, [])
        self.assertEqual(self._recover()[0], STARTED)

    def test_computer_uses_the_last_list_after_lockem_lost_its_data(self):
        self.connect()
        self.device.shell("pm", "disable-user", "--user", "0", PLAIN)
        self.device.shell("pm", "clear", self.package)
        code, output = self._recover()
        self.assertEqual(code, STARTED, output)
        self.assertIn("its last list", output)
        expect_app(self.device, PLAIN, App.VISIBLE)

    def test_computer_uses_the_last_list_when_lockem_does_not_answer(self):
        self.connect()
        self.daemon.drive("answers", "no")
        self.device.shell("pm", "disable-user", "--user", "0", PLAIN)
        code, output = self._recover()
        self.assertEqual(code, STARTED, output)
        self.assertIn("its last list", output)
        expect_app(self.device, PLAIN, App.VISIBLE)

    def test_restore_takes_the_list_from_the_computer(self):
        self.install(ACCOUNT)
        for package in (PLAIN, ACCOUNT):
            self.device.shell("pm", "disable-user", "--user", "0", package)
        command = f"printf '{PLAIN}\\nbad name\\n{ACCOUNT}' | '{self.daemon.program}' restore light {self.package}"
        self.device.shell("sh", "-c", command)
        for package in (PLAIN, ACCOUNT):
            expect_app(self.device, package, App.VISIBLE)


class KeysTest(DaemonScenario):
    def _volume(self):
        found = re.search(r"- STREAM_MUSIC:.*?streamVolume:(\d+)", self.device.shell("dumpsys", "audio"), re.DOTALL)
        if not found:
            raise AssertionError("Android no longer reports the volume in dumpsys audio")
        return int(found.group(1))

    def _silence(self, keys):
        """Leaves room to turn the volume up. Android 17 sometimes ignores the command that sets it."""
        keys.play(hold(VOLUME_DOWN, 2000))
        wait_until("the volume is at its lowest", lambda: self._volume() == 0)

    def test_keys_plugged_in_later_work(self):
        self.connect()
        keys = self.plug_in_keys()
        self.hide(keys)
        keys.close()
        self.unhide(self.plug_in_keys())

    def _change_volume(self, keys):
        """The first press only shows the slider."""
        keys.play(sequence(click(VOLUME_UP), click(VOLUME_UP), gap=1000))

    def _grab(self, recorder):
        self.daemon.drive("feed", "GRAB")
        wait_until("only the daemon has the keys", lambda: not recorder.sees_the_keys())

    def test_grabbed_keys_reach_only_the_app(self):
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        self._silence(keys)
        self.connect()
        self._grab(recorder)
        self._change_volume(keys)
        eventually(self.daemon.expect_event, "key VOLUME_UP false")
        self.assertEqual(self._volume(), 0)
        self.daemon.drive("feed", "OFF")
        wait_until("Android has the keys", recorder.sees_the_keys)
        self._change_volume(keys)
        wait_until("the volume changed", lambda: self._volume() != 0)

    def test_stopped_daemon_gives_the_keys_back(self):
        """A stopped process gets no signal but SIGKILL, so another one has to watch it."""
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        self._silence(keys)
        self.connect()
        self._grab(recorder)
        self.device.shell("kill", "-STOP", str(self.daemon.pid()))
        wait_until("Android has the keys", recorder.sees_the_keys)
        eventually(self.daemon.expect_gone)
        self._change_volume(keys)
        wait_until("the volume changed", lambda: self._volume() != 0)
        keys.play(shift(click(POWER), 500))
        wait_until("the power key works", lambda: not self.device.screen_is_on())

    def test_dead_daemon_gives_the_keys_back(self):
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        self.connect()
        self._grab(recorder)
        keys.play(shift(click(POWER), 500))
        self.assertTrue(self.device.screen_is_on())
        self.daemon.kill()
        keys.play(shift(click(POWER), 500))
        wait_until("the power key works", lambda: not self.device.screen_is_on())


class ModeTest(DaemonScenario):
    """Light and Full share a folder, and what Light has hidden only Light returns."""

    def test_other_mode_neither_returns_nor_forgets_what_light_has_hidden(self):
        keys = self.plug_in_keys()
        session = self.connect()
        self.hide(keys)
        self.daemon.kill()

        full = Daemon(self.device, self.package, "full")
        self.daemon.drive("mode", "FULL")
        full.start()
        session = full.wait_until_connected(after=session)
        self.assertIn(" FULL FULL ", full.state())
        self.assertIn("state", full.files())
        expect_app(self.device, PLAIN, self.hidden)

        self.daemon.start()
        session = self.daemon.wait_until_connected(after=session)
        self.assertIn(" LIGHT RETURN_ONLY ", self.daemon.state())
        self.assertIn(f"held=[{PLAIN}]", self.daemon.state())
        full.start()  # has to wait, because Light is not done yet
        self.assertIn(" light ", self.daemon.command())
        # It does not know the combos: settings are only for the mode in use.
        self.assertEqual(self.daemon.drive("show", PLAIN), "Done")
        expect_app(self.device, PLAIN, App.VISIBLE)
        eventually(self.daemon.expect_gone)
        full.start()
        full.wait_until_connected(after=session)
        self.assertIn(" FULL FULL ", full.state())
        # In Full the daemon only listens, and the app does the rest.
        eventually(self._expect_a_trigger, keys)

    def _expect_a_trigger(self, keys):
        keys.play(shift(LOCK_KEYS, 3000))
        eventually(self.daemon.expect_event, "trigger LOCK COMBO", timeout=5)


class RootTest(DaemonScenario):
    """The same program as root. Root managers and their own rules are step 13."""

    mode = "root"
    hidden = App.DISABLED | App.HIDDEN

    def setUp(self):
        self._become("root")
        self.addCleanup(self._become, "unroot")
        super().setUp()

    def _become(self, who):
        device = self.config.device
        uid = "0" if who == "root" else "2000"
        if device.shell("id", "-u").strip() == uid:
            return
        # adbd restarts at once and may close the connection before it answers.
        with contextlib.suppress(CommandFailed):
            device.adb(who)

        def ready():
            with contextlib.suppress(Exception):
                return device.shell("id", "-u", timeout=10).strip() == uid
            return False

        wait_until(f"adb came back after {who}", ready)

    def test_combos_hide_and_return(self):
        keys = self.plug_in_keys()
        self.connect()
        self.assertEqual(self.daemon.files(), ["courier.apk", "lock", "lockemd", "signer", "state"])
        self.hide(keys)
        self.assertEqual(self.daemon.drive("presence", PLAIN), "HIDDEN")
        self.unhide(keys)

    def test_copy_of_the_program_starts_without_the_app(self):
        keys = self.plug_in_keys()
        session = self.connect()
        self.hide(keys)
        self.daemon.kill()
        code, output = self.daemon.run_program(
            f"{self.daemon.folder}/lockemd", "daemon", "root", self.package, "boot"
        )
        self.assertEqual(code, STARTED, output)
        self.unhide(keys)
        self.daemon.wait_until_connected(after=session)
        self.assertEqual(app_state(self.device, PLAIN), App.VISIBLE)
