"""Checks that ask Android itself. Each one looks once and raises AssertionError with what it saw.

Something that takes time is checked with eventually(check, ...).
"""

import enum
import re
from dataclasses import dataclass

from harness.device import TimedOut, wait_until


def eventually(check, *arguments, timeout=30, **named):
    """Repeats the check until it passes. The error at the end is the last one of the check."""
    raise NotImplementedError


class App(enum.Flag):
    """How Android keeps an installed app. Root mode makes it HIDDEN | DISABLED."""

    VISIBLE = 0
    HIDDEN = enum.auto()  # pm hide, setApplicationHidden
    DISABLED = enum.auto()  # pm disable, pm disable-user


def app_state(device, package):
    """The state of an installed app for the main user, or None when it is not installed."""
    raise NotImplementedError


def expect_app(device, package, state):
    """Exactly this state: a hidden app is not a disabled one."""
    raise NotImplementedError


def in_launcher(device, package):
    """Whether the launcher can offer the app, which is what a person sees."""
    raise NotImplementedError


@dataclass(frozen=True)
class Process:
    pid: int
    user: str
    command: str


def processes(device, command):
    """Live processes whose full command line is exactly this. A dead one that nobody collected is not live."""
    raise NotImplementedError


def expect_one_process(device, command):
    """Exactly one, because two daemons are as wrong as none. Returns it: compare pid to notice a restart."""
    raise NotImplementedError


def expect_no_process(device, command):
    raise NotImplementedError


def setting(device, namespace, name):
    """The value of a setting, or None when it is not set. An empty value is "".

    `settings get` prints the word null both for a missing setting and for that very text.
    """
    raise NotImplementedError


def expect_setting(device, namespace, name, value):
    """value None: the setting must be absent."""
    raise NotImplementedError


def notifications(device, package):
    """Keys of the notifications this app shows now: user|package|id|tag|uid."""
    raise NotImplementedError


def expect_notifications(device, package, count):
    raise NotImplementedError


def expect_no_notifications(device, package):
    raise NotImplementedError


def accounts(device, kind):
    """Names of the accounts of this type."""
    raise NotImplementedError


def device_owner(device):
    """Component of the Device Owner, or None."""
    raise NotImplementedError


def is_admin(device, component):
    """Whether this component has active device admin rights."""
    raise NotImplementedError
