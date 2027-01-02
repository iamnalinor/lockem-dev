"""The daemon, started the way Lockem will start it, and the app's side of it.

Until step 7 the app has no engine of its own. `DriverProvider` of the dev build stands in its place: it
answers the daemon as the engine will, and these methods set it up and read what it saw.
"""

import re

from harness import checks
from harness.device import CommandFailed, wait_until

# Exit codes of the program, from daemon/src/protocol.h.
STARTED, FAILED, USAGE, UNTRUSTED, NOT_ALL, NO_LIST = range(6)


class Daemon:
    def __init__(self, device, package, mode="light"):
        self.device = device
        self.package = package
        self.mode = mode
        root = mode == "root"
        self.script = f"/data/adb/service.d/lockem-{package}.sh"  # root only
        self.folder = f"/data/adb/lockem/{package}" if root else f"/data/local/tmp/.lockem-{package}"

    # The program

    @property
    def program(self):
        """Android unpacks it to another folder with every installation."""
        apk = self.device.shell("pm", "path", self.package).strip().removeprefix("package:")
        return f"{apk.removesuffix('/base.apk')}/lib/x86_64/liblockemd.so"

    def run(self, *arguments, timeout=60):
        """Runs one command of the program. Returns its exit code and what it printed."""
        return self.run_program(self.program, *arguments, timeout=timeout)

    def run_program(self, program, *arguments, timeout=60):
        # adb gives one exit code for its own failures and the program's, so the code is printed.
        answer = self.device.shell("sh", "-c", '"$@" 2>&1; echo "exit=$?"', "sh", program, *arguments, timeout=timeout)
        output, _, code = answer.rpartition("exit=")
        return int(code), output

    def trust(self):
        code, output = self.run("trust", self.package)
        if code != STARTED:
            raise AssertionError(f"trust returned {code}: {output}")

    def start(self, *options):
        code, output = self.run("daemon", self.mode, self.package, "app", *options)
        if code != STARTED:
            raise AssertionError(f"the daemon did not start, {code}: {output}")

    def _commands(self):
        """By PID, daemons only. A command it waits for runs in a child with the same name.

        The one that `recover` starts keeps the command line of `recover`.
        """
        found = re.findall(
            r"^ *(\d+) +1 +\S+ +[^Z] +(\S*(?:liblockemd\.so|lockemd) (?:daemon|recover) .*)$",
            self.device.shell("ps", "-A", "-o", "PID,PPID,USER,S,CMDLINE"),
            re.MULTILINE,
        )
        return {int(pid): command for pid, command in found if f" {self.package} " in command}

    def processes(self):
        return list(self._commands())

    def command(self):
        """The command line of the only one."""
        return self._commands()[self.pid()]

    def pid(self):
        """Exactly one, because two daemons are as wrong as none."""
        found = self.processes()
        if len(found) != 1:
            raise AssertionError(f"expected one daemon, found {found}")
        return found[0]

    def expect_gone(self):
        found = self.processes()
        if found:
            raise AssertionError(f"still running: {found}")

    def kill(self):
        """Without any warning, as Android does when memory is short."""
        self.device.shell("kill", "-9", str(self.pid()))
        wait_until("the daemon is dead", lambda: not self.processes())

    def files(self):
        """Without the previous copy of the state, which is there from the second change on."""
        try:
            return sorted(set(self.device.shell("ls", "-A", self.folder).split()) - {"state.old"})
        except CommandFailed:
            return None

    # The app's side

    def drive(self, method, argument=""):
        """Asks the driver in the app. Starts the app when it is not running."""
        answer = self.device.shell(
            *("content", "call", "--uri", f"content://{self.package}.driver"),
            *("--method", method),
            *(("--arg", argument) if argument else ()),
            timeout=90,
        )
        found = re.search(r"Result: Bundle\[\{answer=(.*)\}\]", answer, re.DOTALL)
        if not found:
            raise AssertionError(f"the app did not answer {method}: {answer}")
        return found.group(1)

    def state(self):
        return self.drive("state")

    def wait_until_connected(self, after=0):
        """Returns the number of the session, which grows with every new one."""

        def session():
            found = re.match(r"ready (\d+)", self.state())
            return int(found.group(1)) if found and int(found.group(1)) > after else None

        return wait_until("the daemon connected to the app", session)

    def session(self):
        return self.wait_until_connected()

    def events(self):
        return [event for event in self.drive("events").split("; ") if event]

    def expect_event(self, start):
        found = self.events()
        if not any(event.startswith(start) for event in found):
            raise AssertionError(f"no {start!r} in {found}")

    def clean_up(self):
        """Ends every daemon and deletes its files."""
        for pid in self.processes():
            try:
                self.device.shell("kill", "-9", str(pid))
            except CommandFailed:
                pass  # it has just ended by itself
        wait_until("no daemon is left", lambda: not self.processes())
        self.device.shell("rm", "-rf", self.folder)
        if self.mode == "root":
            self.device.shell("rm", "-f", self.script)


def set_up(daemon, lock, unlock, apps, auto_lock="NEVER"):
    """What the person chose: the mode, two combos and the apps."""
    daemon.drive("mode", daemon.mode.upper())
    daemon.drive("apps", ",".join(apps))
    daemon.drive("config", f"1 {lock} {unlock} {auto_lock}")


def expect_apps(device, packages, state):
    for package in packages:
        checks.expect_app(device, package, state)
