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


def _normalize_cluster(raw):
    """Mirrors normalize_cluster in daemon/src/combo.c."""
    # Each raw entry is [key, down_ms, up_ms, down_seq, up_seq].
    units = []

    def find_enclosing(raw_idx):
        up_seq = raw[raw_idx][4]
        for index in range(len(units) - 1, -1, -1):
            first, second = units[index][0], units[index][1]
            if up_seq < raw[first][4]:
                return index
            if second is not None and up_seq < raw[second][4]:
                return index
        return -1

    i = 0
    while i < len(raw):
        parent = find_enclosing(i)
        can_pair = False
        if i + 1 < len(raw):
            nxt = i + 1
            if (
                find_enclosing(nxt) == parent
                and raw[nxt][3] < raw[i][4]
                and max(0, raw[nxt][1] - raw[i][1]) <= TOGETHER_DOWN_MS
                and abs(raw[nxt][2] - raw[i][2]) <= TOGETHER_UP_MS
            ):
                can_pair = True
        if can_pair:
            nxt = i + 1
            ascending = raw[i][0] < raw[nxt][0]
            units.append([i, nxt, i if ascending else nxt, nxt if ascending else i, parent, False, None])
            i += 2
        else:
            units.append([i, None, i, None, parent, False, None])
            i += 1

    for unit in units:
        if unit[4] >= 0:
            units[unit[4]][5] = True

    for unit in units:
        first, second = unit[0], unit[1]
        duration = max(0, raw[first][2] - raw[first][1])
        if second is not None:
            duration = max(duration, max(0, raw[second][2] - raw[second][1]))
        unit[6] = "hold" if (unit[5] or duration >= HOLD_MS) else "click"

    out = []

    def emit(unit_index, depth):
        _, _, canon_first, canon_second, _, _, kind = units[unit_index]
        out.append((raw[canon_first][0], kind, depth, False))
        if canon_second is not None:
            out.append((raw[canon_second][0], kind, depth, True))
        for child in range(unit_index + 1, len(units)):
            if units[child][4] == unit_index:
                emit(child, depth + 1)

    for index in range(len(units)):
        if units[index][4] < 0:
            emit(index, 0)
    return tuple(out)


def meaning(steps):
    """Everything the recognizer looks at, so equal meanings are the same combo for it.

    Matches cluster boundaries, pairing, nesting, hold duration, and pause resets in daemon/src/combo.c,
    which e2e/combo_check.py checks in CI. Only for complete, well-formed gestures of one recording: no
    text parser, no target and matching against it, no buffer overflow (too many presses or keys), no lost
    input, stray or repeated events, or time going backwards.
    """
    facts = []
    active = {}
    raw = []
    seq = 0
    last_release = None
    for step in steps:
        # daemon/src/input.c drops the fraction of every event time before combo.c subtracts two of them.
        at = int(step.at)
        if step.down:
            if not active:
                if last_release is not None:
                    facts.append(("pause", max(0, at - last_release) > PAUSE_MS))
                raw = []
                seq = 0
            active[step.key] = len(raw)
            raw.append([step.key, at, None, seq, None])
            seq += 1
        else:
            raw_idx = active.pop(step.key)
            raw[raw_idx][2] = at
            raw[raw_idx][4] = seq
            seq += 1
            if not active:
                last_release = at
                facts.append(("cluster", _normalize_cluster(raw)))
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
            wait_until("getevent reads the keys", self._mark_arrives)
        except Exception:
            self._events.close()
            raise

    def _parsed(self):
        for line in self._events.lines:
            match = self._LINE.fullmatch(line.strip())
            if match:
                seconds, micros, *numbers = match.groups()
                yield int(seconds) * 1000 + int(micros) / 1000, *(int(number, 16) for number in numbers)

    def _mark_arrives(self):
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
