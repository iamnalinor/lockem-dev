"""Presses volume and power on a virtual input device, and reads what really came out of /dev/input."""

import re
from dataclasses import dataclass

from harness.device import CommandFailed, TimedOut, wait_until

DEVICE_NAME = "lockem-e2e-keys"
TOOL = "/data/local/tmp/lockem-e2e-keys"
# Codes from linux/input-event-codes.h.
VOLUME_DOWN, VOLUME_UP, POWER = 114, 115, 116
NAMES = {VOLUME_DOWN: "volume down", VOLUME_UP: "volume up", POWER: "power"}
# A gesture that came out further from its plan than this is useless: see context/e2e.md.
TOLERANCE_MS = 20


@dataclass(frozen=True)
class Step:
    at: float  # milliseconds from the first step
    key: int
    down: bool

    def __str__(self):
        return f"{self.at:g} ms {NAMES[self.key]} {'down' if self.down else 'up'}"


# Gestures are tuples of steps. These build them.


def click(key, ms=100):
    return (Step(0, key, True), Step(ms, key, False))


def hold(key, ms=800):
    return click(key, ms)


def shift(gesture, ms):
    return tuple(Step(step.at + ms, step.key, step.down) for step in gesture)


def sequence(*gestures, gap=200):
    """One after another, with gap milliseconds from the last release to the next press."""
    steps = ()
    for gesture in gestures:
        steps += shift(gesture, steps[-1].at + gap if steps else 0)
    return steps


def together(first, second):
    """Both start at the same moment."""
    return tuple(sorted(first + second, key=lambda step: step.at))


def nested(key, *inside, lead=200, tail=200):
    """key goes down, everything inside happens, key goes up."""
    steps = shift(sequence(*inside), lead)
    return (Step(0, key, True), *steps, Step(steps[-1].at + tail, key, False))


class BadTiming(Exception):
    """The emulator was too slow to press as planned. Says nothing about Lockem."""


def _validate(gesture):
    raise NotImplementedError


def deviations(gesture, steps):
    """How many milliseconds each step is away from the plan, both counted from their first step."""
    raise NotImplementedError


def assert_same(gesture, steps, tolerance=TOLERANCE_MS):
    """The same keys in the same order at the same moments."""
    raise NotImplementedError


class Playing:
    """A gesture that is being played."""

    def __init__(self, tool, marker, gesture):
        raise NotImplementedError

    def wait(self):
        """Returns the steps as the device wrote them, or raises BadTiming."""
        raise NotImplementedError


class Keys:
    """The virtual keyboard. Plug it in before starting a program that lists /dev/input once."""

    def __init__(self, device):
        raise NotImplementedError

    def _find_node(self):
        raise NotImplementedError

    def _send(self, steps):
        raise NotImplementedError

    def start(self, gesture):
        """Starts pressing and returns at once, to do something while keys are down."""
        raise NotImplementedError

    def play(self, gesture):
        raise NotImplementedError

    def mark(self):
        """Puts a mark on the device that only a Recorder sees."""
        raise NotImplementedError

    def close(self):
        """Unplugs the keyboard. Android releases any key that is still down."""
        raise NotImplementedError


class Recorder:
    """Reads the keys with Android's own getevent, as any other program would.

    Sees nothing while another program holds the device with EVIOCGRAB.
    """

    _LINE = re.compile(r"\[\s*(\d+)\.(\d{6})\]\s+(?:\S+:\s+)?([0-9a-f]{4}) ([0-9a-f]{4}) ([0-9a-f]{8})")
    _EV_KEY, _EV_MSC = 1, 4

    def __init__(self, device, keys):
        raise NotImplementedError

    def _parsed(self):
        raise NotImplementedError

    def _mark_arrives(self):
        raise NotImplementedError

    def _wait_for_mark(self, mark, timeout=30):
        raise NotImplementedError

    def steps(self):
        """The key events since the last call. Everything played before the call is already in."""
        raise NotImplementedError

    def pressed_so_far(self):
        """Key events since the last steps(), while a gesture is still going on."""
        raise NotImplementedError

    def close(self):
        raise NotImplementedError
