"""Presses volume and power on a virtual input device, and reads what really came out of /dev/input."""

import re
from dataclasses import dataclass

from harness.device import CommandFailed, TimedOut, wait_until

DEVICE_NAME = "lockem-e2e-keys"
TOOL = "/data/local/tmp/lockem-e2e-keys"
# Codes from linux/input-event-codes.h.
VOLUME_DOWN, VOLUME_UP, POWER = 114, 115, 116
NAMES = {VOLUME_DOWN: "volume down", VOLUME_UP: "volume up", POWER: "power"}
# How far any interval may be from the plan when a test compares times.
TOLERANCE_MS = 40
# What the recognizer tells apart, from daemon/src/combo.h: two keys pressed and released together, a hold,
# and a pause that ends the combo.
TOGETHER_DOWN_MS, TOGETHER_UP_MS, HOLD_MS, PAUSE_MS = 80, 300, 500, 4000
# A busy emulator delays a step now and then, mostly while the screen turns on. That is fine as long as the
# gesture means the same. Further off than this it is not the planned gesture any more.
LATE_MS = 300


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
    down = set()
    previous = 0
    for step in gesture:
        if step.at < previous or step.down == (step.key in down):
            raise ValueError(f"impossible gesture at: {step}")
        previous = step.at
        down ^= {step.key}
    if down or not gesture:
        raise ValueError("a gesture needs at least one press and a release of every key")


def deviations(gesture, steps):
    """How many milliseconds each step is away from the plan, both counted from their first step."""
    if [(s.key, s.down) for s in gesture] != [(s.key, s.down) for s in steps]:
        raise AssertionError(f"expected {[str(s) for s in gesture]}, got {[str(s) for s in steps]}")
    return [(got.at - steps[0].at) - (planned.at - gesture[0].at) for planned, got in zip(gesture, steps, strict=True)]


def assert_same(gesture, steps, tolerance=TOLERANCE_MS):
    """The same keys in the same order, and the time between any two steps is right."""
    off = deviations(gesture, steps)
    worst = max(off) - min(off)
    if worst > tolerance:
        raise AssertionError(
            f"an interval is {worst:.1f} ms off, allowed {tolerance}: "
            f"expected {[str(s) for s in gesture]}, got {[str(s) for s in steps]}"
        )


def _presses(steps):
    """Pairs of times, in the order of pressing."""
    found, open_keys = [], {}
    for step in steps:
        if step.down:
            open_keys[step.key] = len(found)
            found.append([step.at, None])
        else:
            found[open_keys.pop(step.key)][1] = step.at
    return found


def meaning(steps):
    """Everything the recognizer looks at, so equal meanings are the same combo for it."""
    presses = _presses(steps)
    facts = [("hold", up - down >= HOLD_MS) for down, up in presses]
    for (down, up), (next_down, next_up) in zip(presses, presses[1:]):
        if next_down < up:
            facts.append(("together", next_down - down <= TOGETHER_DOWN_MS, abs(next_up - up) <= TOGETHER_UP_MS))
        else:
            facts.append(("pause", next_down - up > PAUSE_MS))
    return facts


def check_timing(gesture, steps):
    """Raises BadTiming when what was pressed is not the planned gesture."""
    off = deviations(gesture, steps)
    if meaning(gesture) != meaning(steps) or max(off) - min(off) > LATE_MS:
        raise BadTiming(f"planned {[str(s) for s in gesture]}, pressed {[str(s) for s in steps]}")


class Playing:
    """A gesture that is being played."""

    def __init__(self, tool, marker, gesture):
        self._tool, self._marker, self._gesture = tool, marker, gesture

    def wait(self):
        """Returns the steps as the device wrote them, or raises BadTiming."""
        seconds = 30 + self._gesture[-1].at / 1000
        times = self._tool.wait_for(rf"done {self._marker}((?: \d+)*)", seconds).group(1).split()
        steps = [
            Step(int(time) / 1000, step.key, step.down) for time, step in zip(times, self._gesture, strict=True)
        ]
        check_timing(self._gesture, steps)
        return steps


class Keys:
    """The virtual keyboard. Plug it in before starting a program that lists /dev/input once."""

    def __init__(self, device):
        self._device = device
        self._marker = 0
        self._tool = device.background(TOOL)
        try:
            self._tool.wait_for("ready")
            self.node = self._find_node()
            wait_until("Android sees the keys", lambda: DEVICE_NAME in device.shell("dumpsys", "input"))
        except Exception:
            self._tool.close()
            raise

    def _find_node(self):
        listing = self._device.shell("getevent", "-p")
        nodes = re.findall(rf"add device \d+: (\S+)\n\s*name:\s*\"{DEVICE_NAME}\"", listing)
        if len(nodes) != 1:
            raise CommandFailed(f"expected one {DEVICE_NAME}, found {nodes} in: {listing}")
        return nodes[0]

    def _send(self, steps):
        self._marker += 1
        words = [f"{round(step.at * 1000)}:{step.key}:{int(step.down)}" for step in steps]
        self._tool.send(" ".join([str(self._marker), *words]))
        return self._marker

    def start(self, gesture):
        """Starts pressing and returns at once, to do something while keys are down."""
        _validate(gesture)
        return Playing(self._tool, self._send(gesture), gesture)

    def play(self, gesture):
        return self.start(gesture).wait()

    def mark(self):
        """Puts a mark on the device that only a Recorder sees."""
        return self._send(())

    def close(self):
        """Unplugs the keyboard. Android releases any key that is still down."""
        self._tool.close()
        wait_until(f"{DEVICE_NAME} is unplugged", lambda: DEVICE_NAME not in self._device.shell("getevent", "-p"))


class Recorder:
    """Reads the keys with Android's own getevent, as any other program would.

    Sees nothing while another program holds the device with EVIOCGRAB, and may miss what happens at the
    very moment the keyboard is unplugged: then ask Android with checks.key_is_down.
    """

    _LINE = re.compile(r"\[\s*(\d+)\.(\d{6})\]\s+(?:\S+:\s+)?([0-9a-f]{4}) ([0-9a-f]{4}) ([0-9a-f]{8})")
    _EV_KEY, _EV_MSC = 1, 4

    def __init__(self, device, keys):
        self._keys = keys
        self._events = device.background("getevent", "-t", keys.node, terminal=True)
        self._from = 0
        try:
            wait_until("getevent reads the keys", self.sees_the_keys)
        except Exception:
            self._events.close()
            raise

    def _parsed(self):
        for line in self._events.lines:
            match = self._LINE.fullmatch(line.strip())
            if match:
                seconds, micros, *numbers = match.groups()
                yield int(seconds) * 1000 + int(micros) / 1000, *(int(number, 16) for number in numbers)

    def sees_the_keys(self):
        """False while another program holds them."""
        mark = self._keys.mark()
        try:
            self._wait_for_mark(mark, timeout=2)
        except TimedOut:
            return False
        return True

    def _wait_for_mark(self, mark, timeout=30):
        self._events.wait_for(rf"\[.*\b0004 0000 {mark:08x}\s*", timeout)

    def steps(self):
        """The key events since the last call. Everything played before the call is already in."""
        self._wait_for_mark(self._keys.mark())
        new = self.pressed_so_far()
        self._from += len(new)
        return new

    def pressed_so_far(self):
        """Key events since the last steps(), while a gesture is still going on."""
        steps = [Step(at, code, bool(value)) for at, kind, code, value in self._parsed() if kind == self._EV_KEY]
        return steps[self._from :]

    def close(self):
        self._events.close()
