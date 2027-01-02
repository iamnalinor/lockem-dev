import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import run
from harness import checks
from harness.checks import App, eventually
from harness.device import CommandFailed, TimedOut
from harness.keys import VOLUME_UP, assert_same, click
from harness.scenario import PLAIN, Scenario


class UiTest(Scenario):
    def setUp(self):
        super().setUp()
        self.install(PLAIN)
        self.device.open_app(PLAIN)

    def test_walks_by_text_and_by_description(self):
        self.ui.wait_for("First screen")
        self.ui.tap("Next")
        self.ui.wait_for("Second screen")
        self.ui.wait_gone("First screen")
        self.ui.tap(description="Back arrow")
        self.ui.wait_for("First screen")

    def test_notices_a_wrong_screen(self):
        self.ui.wait_for("First screen")
        with self.assertRaisesRegex(TimedOut, "First screen"):  # says what it saw instead
            self.ui.wait_for("Second screen", timeout=1)
        with self.assertRaises(TimedOut):
            self.ui.wait_gone("First screen", timeout=1)
        with self.assertRaises(TimedOut):
            self.ui.tap("First", timeout=1)  # only the whole text counts


class LockemTest(Scenario):
    def test_installs_opens_and_goes_away(self):
        package = self.install_lockem()
        checks.expect_app(self.device, package, App.VISIBLE)
        self.assertTrue(checks.in_launcher(self.device, package))
        self.device.open_app(package)
        checks.expect_one_process(self.device, package)


class RebootTest(Scenario):
    PROCESS = "sleep 86397"

    def test_everything_works_after_it(self):
        self.install(PLAIN)
        self.addCleanup(self.device.shell, "settings", "delete", "global", "lockem_e2e_reboot")
        self.device.shell("settings", "put", "global", "lockem_e2e_reboot", "1")
        self.device.shell("pm", "disable-user", "--user", "0", PLAIN)
        process = self.device.background(*self.PROCESS.split(), terminal=True)
        self.addCleanup(process.close)
        eventually(checks.expect_one_process, self.device, self.PROCESS)

        self.device.reboot()

        checks.expect_no_process(self.device, self.PROCESS)
        checks.expect_setting(self.device, "global", "lockem_e2e_reboot", "1")
        checks.expect_app(self.device, PLAIN, App.DISABLED)
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        keys.play(click(VOLUME_UP))
        assert_same(click(VOLUME_UP), recorder.steps())
        self.device.shell("pm", "enable", PLAIN)
        self.device.open_app(PLAIN)
        self.ui.wait_for("First screen")


class FailureReportTest(Scenario):
    def test_keeps_the_screen_and_the_logs(self):
        folder = self.config.out / "sample-report"
        self.device.save_state(folder)
        self.assertEqual((folder / "screen.png").read_bytes()[:8], b"\x89PNG\r\n\x1a\n")
        for name, sign in {
            "logcat.txt": "ActivityManager",
            "activities.txt": "ACTIVITY MANAGER",
            "input.txt": "INPUT MANAGER",
            "processes.txt": "system_server",
        }.items():
            with self.subTest(name):
                self.assertIn(sign, (folder / name).read_text(encoding="utf-8", errors="replace"))

    def test_a_failing_command_is_an_error(self):
        with self.assertRaisesRegex(CommandFailed, "returned 3"):
            self.device.shell("sh", "-c", "exit 3")
        with self.assertRaisesRegex(CommandFailed, "did not finish"):
            self.device.shell("sleep", "30", timeout=1)
        self.assertEqual(self.device.shell("echo", "two  words", "$HOME", "'"), "two  words $HOME '\n")


class ResultTest(unittest.TestCase):
    """Checks that Result captures state for failing subTests without colliding. Needs no emulator."""

    def test_subtest_failures_save_separate_folders(self):
        saved = []

        class FakeDevice:
            def save_state(self, folder):
                path = Path(folder)
                path.mkdir(parents=True, exist_ok=True)
                saved.append(path)

        class SampleTest(unittest.TestCase):
            def test_several(self):
                with self.subTest("passing"):
                    self.assertTrue(True)
                with self.subTest("first failure"):
                    self.fail("boom")
                with self.subTest("first error"):
                    raise RuntimeError("kaboom")
                with self.subTest("same/label"):
                    self.fail("collide 1")
                with self.subTest("same label"):
                    self.fail("collide 2")

        with tempfile.TemporaryDirectory() as tmp:
            fake = FakeDevice()

            class LocalResult(run.Result):
                folder = Path(tmp)
                device = fake

            suite = unittest.defaultTestLoader.loadTestsFromTestCase(SampleTest)
            result = unittest.TextTestRunner(stream=io.StringIO(), resultclass=LocalResult).run(suite)
            self.assertFalse(result.wasSuccessful())
            self.assertEqual(len(saved), 4, f"expected 4 saved subTest failures, got {saved}")
            self.assertEqual(len(set(saved)), 4, f"subTest failure folders collided: {saved}")

    def test_long_names_are_cut_by_bytes(self):
        saved = []

        class FakeDevice:
            def save_state(self, folder):
                folder.mkdir(parents=True)
                saved.append(folder)

        class SampleTest(unittest.TestCase):
            def test_long(self):
                # Two bytes a letter, and the difference is past any cut.
                for end in "ab":
                    with self.subTest(gesture="щ" * 300 + end):
                        self.fail("boom")

        with tempfile.TemporaryDirectory() as tmp:

            class LocalResult(run.Result):
                folder = Path(tmp)
                device = FakeDevice()

            suite = unittest.defaultTestLoader.loadTestsFromTestCase(SampleTest)
            result = unittest.TextTestRunner(stream=io.StringIO(), resultclass=LocalResult).run(suite)
        self.assertEqual(len(set(saved)), 2, f"expected two folders, got {saved}, errors {result.errors}")
        for folder in saved:
            self.assertLessEqual(len(folder.name.encode()), 255)


class ArgumentsTest(unittest.TestCase):
    """What run.py accepts. It stops before the emulator: the tools folder does not exist."""

    def _run(self, repeat):
        command = [sys.executable, "-B", run.__file__, "--repeat", repeat, "--tools", "/nonexistent"]
        return subprocess.run([*command, "--lockem", "none.apk", "none"], capture_output=True, text=True, check=False)

    def test_repeat_must_be_a_positive_integer(self):
        for repeat in ("0", "-1", "1.5", "often"):
            with self.subTest(repeat):
                done = self._run(repeat)
                self.assertEqual(done.returncode, 2, done.stdout + done.stderr)
                self.assertIn("--repeat", done.stderr.splitlines()[-1])
                self.assertNotIn("PASS", done.stdout)

    def test_repeat_accepts_a_positive_integer(self):
        self.assertNotIn("argument --repeat", self._run("20").stderr)
