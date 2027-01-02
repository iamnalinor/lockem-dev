"""Checks that ask Android itself. Each one looks once and raises AssertionError with what it saw.

Something that takes time is checked with eventually(check, ...).
"""

import enum
import re
from dataclasses import dataclass

from harness.device import TimedOut, wait_until


def eventually(check, *arguments, timeout=30, **named):
    """Repeats the check until it passes. The error at the end is the last one of the check."""
    last = None

    def passes():
        nonlocal last
        try:
            check(*arguments, **named)
        except AssertionError as error:
            last = error
            return False
        return True

    try:
        wait_until(check.__name__, passes, timeout)
    except TimedOut:
        raise AssertionError(f"still after {timeout} s: {last}") from last


class App(enum.Flag):
    """How Android keeps an installed app. Root mode makes it HIDDEN | DISABLED."""

    VISIBLE = 0
    HIDDEN = enum.auto()  # pm hide, setApplicationHidden
    DISABLED = enum.auto()  # pm disable, pm disable-user


def app_state(device, package):
    """The state of an installed app for the main user, or None when it is not installed."""
    found = re.findall(r"^ +User 0: (.*)$", device.shell("dumpsys", "package", package), re.MULTILINE)
    if not found:
        return None
    if len(found) != 1:
        raise AssertionError(f"Android lists {package} {len(found)} times: {found}")
    flags = dict(re.findall(r"(\w+)=(\S+)", found[0]))
    if flags["installed"] != "true":
        return None
    state = App.VISIBLE
    if flags["hidden"] == "true":
        state |= App.HIDDEN
    # 0 and 1 are "default" and "enabled". The rest are three kinds of disabled, and "until used".
    if flags["enabled"] not in ("0", "1"):
        state |= App.DISABLED
    return state


def expect_app(device, package, state):
    """Exactly this state: a hidden app is not a disabled one."""
    actual = app_state(device, package)
    if actual is None:
        raise AssertionError(f"{package} is not installed")
    if actual != state:
        raise AssertionError(f"{package} is {actual!r}, expected {state!r}")


def in_launcher(device, package):
    """Whether the launcher can offer the app, which is what a person sees."""
    listing = device.shell(
        *("cmd", "package", "query-activities", "--brief"),
        *("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"),
    )
    return any(line.strip().startswith(f"{package}/") for line in listing.splitlines())


@dataclass(frozen=True)
class Process:
    pid: int
    parent: int
    user: str
    command: str


def processes(device, command):
    """Live processes with exactly this command line: the path as it was started, and every argument.

    A dead one that nobody collected is not live.
    """
    found = []
    for line in device.shell("ps", "-A", "-o", "PID,PPID,USER,S,CMDLINE").splitlines()[1:]:
        pid, parent, user, status, *arguments = line.split(maxsplit=4)
        if arguments and arguments[0].strip() == command and status != "Z":
            found.append(Process(int(pid), int(parent), user, command))
    return found


def expect_one_process(device, command):
    """Exactly one, because two daemons are as wrong as none. Returns it: compare pid to notice a restart."""
    found = processes(device, command)
    if len(found) != 1:
        raise AssertionError(f"expected one live process {command!r}, found {found}")
    return found[0]


def expect_no_process(device, command):
    found = processes(device, command)
    if found:
        raise AssertionError(f"still running: {found}")


def setting(device, namespace, name):
    """The value of a setting, or None when it is not set. An empty value is "".

    `settings get` prints the word null both for a missing setting and for that very text.
    """
    for line in device.shell("settings", "list", namespace).splitlines():
        key, _, value = line.partition("=")
        if key == name:
            return value
    return None


def expect_setting(device, namespace, name, value):
    """value None: the setting must be absent."""
    actual = setting(device, namespace, name)
    if actual != value:
        raise AssertionError(f"setting {namespace}/{name} is {actual!r}, expected {value!r}")


def notifications(device, package):
    """Keys of the notifications this app shows now: user|package|id|tag|uid."""
    lines = device.shell("cmd", "notification", "list").splitlines()
    return [line.strip() for line in lines if line.strip().split("|")[1:2] == [package]]


def expect_notifications(device, package, count):
    found = notifications(device, package)
    if len(found) != count:
        raise AssertionError(f"{package} shows {len(found)} notifications, expected {count}: {found}")


def expect_no_notifications(device, package):
    expect_notifications(device, package, 0)


def accounts(device, kind):
    """Names of the accounts of this type."""
    found = re.findall(r"Account \{name=(.*?), type=(.*?)\}", device.shell("dumpsys", "account"))
    return sorted({name for name, account_type in found if account_type == kind})


def device_owner(device):
    """Component of the Device Owner, or None."""
    found = re.search(r"Device Owner:\s+admin=ComponentInfo\{(\S+)\}", device.shell("dumpsys", "device_policy"))
    return found and found.group(1)


def is_admin(device, component):
    """Whether this component has active device admin rights."""
    return f"{component}:" in device.shell("dumpsys", "device_policy").split()


def key_is_down(device, key):
    """Whether Android thinks this key of a keyboard is pressed. key: a code from harness.keys.

    Reads the last events of Android's input queue: unplugging a keyboard releases its keys there.
    """
    queue = device.shell("dumpsys", "input").partition("RecentQueue:")[2]
    if not queue:
        raise AssertionError("Android no longer lists recent input events in dumpsys input")
    down_on = None
    for line in queue.splitlines():
        event = re.match(r" +(KeyEvent|DeviceResetEvent)\(deviceId=(-?\d+)", line)
        if not event:
            continue
        kind, keyboard = event.groups()
        if kind == "DeviceResetEvent":
            down_on = None if keyboard == down_on else down_on
        elif f" scanCode={key}," in line:
            down_on = keyboard if " action=DOWN," in line else None
    return down_on is not None
