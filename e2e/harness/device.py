"""The emulator: shell, apps, background commands, screen, reboot, and what to keep after a failure."""

import contextlib
import os
import re
import shlex
import subprocess
import threading
import time
from pathlib import Path

POLL_SECONDS = 0.2


class CommandFailed(Exception):
    """A command on the emulator returned an error."""


class TimedOut(Exception):
    """The expected state never came."""


def wait_until(what, probe, timeout=30):
    """Returns the first truthy answer of probe. Never pauses for a guessed time: only for a state."""
    deadline = time.monotonic() + timeout
    while True:
        answer = probe()
        if answer:
            return answer
        if time.monotonic() >= deadline:
            raise TimedOut(f"not within {timeout} s: {what}")
        time.sleep(POLL_SECONDS)


class Background:
    """A command that keeps running on the emulator, with its output collected line by line."""

    def __init__(self, arguments):
        self._arguments = arguments
        self._lines = []
        self._changed = threading.Condition()
        self._process = subprocess.Popen(
            arguments, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True
        )
        self._reader = threading.Thread(target=self._read, daemon=True)
        self._reader.start()

    def _read(self):
        for line in self._process.stdout:
            with self._changed:
                self._lines.append(line.rstrip("\r\n"))
                self._changed.notify_all()
        with self._changed:
            self._lines.append(None)
            self._changed.notify_all()

    @property
    def lines(self):
        with self._changed:
            return [line for line in self._lines if line is not None]

    def send(self, line):
        self._process.stdin.write(line + "\n")
        self._process.stdin.flush()

    def wait_for(self, pattern, timeout=30):
        """Returns the match of the first line that fits the whole pattern, old lines included."""
        deadline = time.monotonic() + timeout
        seen = 0
        with self._changed:
            while True:
                for line in self._lines[seen:]:
                    if line is None:
                        raise CommandFailed(f"{self._arguments} ended before {pattern!r}: {self._lines[:-1]}")
                    match = re.fullmatch(pattern, line)
                    if match:
                        return match
                seen = len(self._lines)
                if not self._changed.wait(deadline - time.monotonic()):
                    raise TimedOut(f"{self._arguments}: no line {pattern!r} within {timeout} s: {self._lines}")

    def wait_for_exit(self, timeout=60):
        """Returns everything it printed. An error code is an error."""
        try:
            code = self._process.wait(timeout)
        except subprocess.TimeoutExpired as error:
            raise TimedOut(f"{self._arguments} did not finish in {timeout} s: {self.lines}") from error
        self._reader.join(timeout=10)
        if code != 0:
            raise CommandFailed(f"{self._arguments} returned {code}: {self.lines}")
        return self.lines

    def close(self):
        """Closes its input and ends the connection. The command on the emulator gets a hangup."""
        try:
            self._process.stdin.close()
        except BrokenPipeError:
            pass
        self._process.terminate()
        self._process.wait(timeout=10)
        self._reader.join(timeout=10)
        self._process.stdout.close()


class Device:
    def __init__(self, serial):
        # These tests install apps and reboot, so a phone plugged in by someone must be out of reach.
        if os.environ.get("GITHUB_ACTIONS") != "true":
            raise SystemExit("only for CI emulators: the tests install apps and reboot")
        if not re.fullmatch(r"emulator-\d+", serial):
            raise SystemExit(f"{serial} is not an emulator")
        self._adb = ["adb", "-s", serial]
        if "1" not in (self.property("ro.boot.qemu"), self.property("ro.kernel.qemu")):
            raise SystemExit(f"{serial} says it is not an emulator")
        self.api = int(self.property("ro.build.version.sdk"))

    def adb(self, *arguments, timeout=60, binary=False):
        command = [*self._adb, *arguments]
        try:
            done = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired as error:
            raise CommandFailed(f"{shlex.join(command)} did not finish in {timeout} s") from error
        output = done.stdout.decode(errors="replace")
        if done.returncode != 0:
            raise CommandFailed(
                f"{shlex.join(command)} returned {done.returncode}: {output}{done.stderr.decode(errors='replace')}"
            )
        return done.stdout if binary else output

    def shell(self, *arguments, timeout=60):
        """Runs one command as the shell user. Every argument arrives as it is, spaces included."""
        return self.adb("shell", "-T", shlex.join(arguments), timeout=timeout)

    def run_adbd_as(self, who):
        """"root" restarts adbd as root, "unroot" as the shell user again. The emulator's image allows it."""
        uid = "0" if who == "root" else "2000"
        if self.shell("id", "-u").strip() == uid:
            return
        # adbd restarts at once and may close the connection before it answers.
        with contextlib.suppress(CommandFailed):
            self.adb(who)

        def ready():
            try:
                return self.shell("id", "-u", timeout=10).strip() == uid
            except CommandFailed:
                return False

        wait_until(f"adb came back after {who}", ready)

    def background(self, *arguments, terminal=False):
        """terminal: for commands that hold their output back when nobody reads it on a terminal."""
        return Background([*self._adb, "shell", "-tt" if terminal else "-T", shlex.join(arguments)])

    def property(self, name):
        return self.shell("getprop", name).strip()

    # Apps

    def install(self, apk):
        # -t: dev builds and the test apps are testOnly.
        self.adb("install", "-t", str(apk), timeout=180)

    def uninstall(self, package):
        self.adb("uninstall", package)

    def installed(self, package):
        return f"package:{package}" in self.shell("pm", "list", "packages", "-u", package).splitlines()

    def open_app(self, package):
        launcher = self.shell(
            *("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN"),
            *("-c", "android.intent.category.LAUNCHER", package),
        )
        component = launcher.splitlines()[-1]
        answer = self.shell("am", "start", "-W", "-n", component)
        if "Status: ok" not in answer:
            raise CommandFailed(f"{package} did not open: {answer}")

    # Screen

    def screen_is_on(self):
        return "mWakefulness=Awake" in self.shell("dumpsys", "power")

    def wake_and_unlock(self):
        """Ends with the screen on and no lock screen over it."""
        self.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.shell("wm", "dismiss-keyguard")
        wait_until("the screen is on and unlocked", lambda: self.screen_is_on() and not self._lock_screen_shown())

    def _lock_screen_shown(self):
        states = re.findall(r"KeyguardShowing=(true|false)", self.shell("dumpsys", "activity", "activities"))
        if not states:
            raise CommandFailed("Android no longer reports the lock screen in dumpsys activity")
        return "true" in states

    # Reboot

    def _boot_id(self):
        return self.shell("cat", "/proc/sys/kernel/random/boot_id", timeout=10).strip()

    def _started(self, previous_boot, user):
        try:
            return (
                self._boot_id() != previous_boot
                and self.property("sys.boot_completed") == "1"
                and user in self.shell("am", "get-started-user-state", "0", timeout=10)
                and "mCurrentFocus=Window{" in self.shell("dumpsys", "window", timeout=10)
            )
        except CommandFailed:
            return False  # adb has no connection while Android starts

    def reboot(self, pin=False):
        """Restarts Android as its own menu does, and returns when it is ready for use.

        Not `adb reboot`: that one cuts Android off before it writes down which apps are disabled.
        With a PIN it returns while Android waits for it.
        """
        previous_boot = self._boot_id()
        user = "RUNNING_LOCKED" if pin else "RUNNING_UNLOCKED"
        try:
            self.shell("svc", "power", "reboot")
        except CommandFailed:
            pass  # the connection breaks at some point, and the new boot is checked below
        wait_until("Android started again", lambda: self._started(previous_boot, user), timeout=300)
        if not pin:
            self.wake_and_unlock()

    # After a failure

    def save_state(self, folder):
        """Everything that helps to read a failure. One broken source does not lose the others."""
        sources = {
            "screen.png": lambda: self.adb("exec-out", "screencap", "-p", binary=True),
            "logcat.txt": lambda: self.adb("logcat", "-d", "-b", "all", binary=True),
            "activities.txt": lambda: self.adb("shell", "dumpsys", "activity", "activities", binary=True),
            "input.txt": lambda: self.adb("shell", "dumpsys", "input", binary=True),
            "processes.txt": lambda: self.adb("shell", "ps", "-A", "-o", "PID,PPID,USER,S,CMDLINE", binary=True),
        }
        folder = Path(folder)
        folder.mkdir(parents=True, exist_ok=True)
        for name, read in sources.items():
            try:
                (folder / name).write_bytes(read())
            except CommandFailed as error:
                (folder / f"{name}.error").write_text(str(error), encoding="utf-8")
