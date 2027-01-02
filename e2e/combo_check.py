#!/usr/bin/env python3
"""Checks meaning() of the harness against the compiled recognizer, on daemon/tests/combo_cases.txt.

Usage: combo_check.py LIBRARY, where LIBRARY is daemon/src/combo.c built as a shared library.

After every closed cluster both must hold the same presses in the same order, with the same kind, depth and
pair flag, and drop them after the same pauses. Both must also give what is written by hand in the corpus.

meaning() covers only complete, well-formed gestures of one recording. The text parser, a target and matching
against it, buffer overflow and lost input are not part of it. A case is compared up to the first such line.
"""

import argparse
import ctypes
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from harness.keys import Step, meaning

CORPUS = ROOT.parent / "daemon" / "tests" / "combo_cases.txt"
# From daemon/src/combo.h.
MAX_PRESSES, KEY_MIN, KEY_MAX, RECORDED, TEXT_MAX = 12, 1, 65535, 2, 128


class Press(ctypes.Structure):
    _fields_ = [("key", ctypes.c_int32), ("kind", ctypes.c_int), ("depth", ctypes.c_uint8), ("pair", ctypes.c_bool)]


class Combo(ctypes.Structure):
    _fields_ = [("presses", Press * MAX_PRESSES), ("len", ctypes.c_uint8)]

    def as_tuple(self):
        """In the same shape as a cluster of meaning()."""
        return tuple((p.key, ("click", "hold")[p.kind], p.depth, p.pair) for p in self.presses[: self.len])


class Recognizer:
    def __init__(self, library):
        self._library = ctypes.CDLL(str(Path(library).resolve()))
        self._library.combo_recognizer_feed.argtypes = [
            ctypes.c_void_p,
            ctypes.c_int64,
            ctypes.c_int32,
            ctypes.c_bool,
        ]
        # Larger than combo_recognizer_t, which is not looked into here.
        self._state = ctypes.create_string_buffer(65536)
        self.start()

    def start(self):
        self._library.combo_recognizer_init(self._state)
        self._library.combo_recognizer_start_recording(self._state)

    def reset(self):
        self._library.combo_recognizer_reset(self._state)

    def feed(self, step):
        return self._library.combo_recognizer_feed(self._state, step.at, step.key, step.down)

    def recorded(self):
        combo = Combo()
        self._library.combo_recognizer_recorded(self._state, ctypes.byref(combo))
        return combo.as_tuple()

    def text(self, presses):
        """The canonical text of presses, by combo_format."""
        combo = Combo(len=len(presses))
        for index, (key, kind, depth, pair) in enumerate(presses):
            combo.presses[index] = Press(key, ("click", "hold").index(kind), depth, pair)
        buffer = ctypes.create_string_buffer(TEXT_MAX)
        if self._library.combo_format(ctypes.byref(combo), buffer, TEXT_MAX) < 0:
            return f"not a combo: {presses}"
        return buffer.value.decode()


def python_recordings(steps):
    """What is recorded after each closed cluster, by meaning()."""
    recorded = ()
    after_each = []
    for name, value in meaning(steps):
        if name == "cluster":
            recorded += value
            after_each.append(recorded)
        elif value:  # a pause that ends the combo
            recorded = ()
    return after_each


def written_presses(presses):
    return ",".join(f"{key}:{kind[0]}:{depth}:{int(pair)}" for key, kind, depth, pair in presses) or "empty"


def read_cases(path):
    name, lines = None, []
    for line in path.read_text(encoding="utf-8").splitlines():
        words = line.split()
        if not words or words[0].startswith("#"):
            continue
        if words[0] == "case":
            name, lines = words[1], []
        elif words[0] == "end":
            yield name, lines
            name = None
        elif name is not None:
            lines.append(words)


def why_not_covered(words, down, last_at):
    """Why meaning() cannot follow this line of the corpus, or None."""
    if words[0] == "target":
        return "matches against a target"
    if words[0] not in ("down", "up"):
        return None
    at, key = int(words[1]), int(words[2])
    if words[-1] == "TOO_LONG":
        return "overflows the buffer"
    if not KEY_MIN <= key <= KEY_MAX or (words[0] == "down") == (key in down):
        return "has an invalid, repeated or stray event"
    if last_at is not None and at < last_at:
        return "goes back in time"
    return None


def check_case(recognizer, lines):
    """Returns how many expectations written by hand were compared, why it stopped, and what differs."""
    recognizer.start()
    steps, from_c, down, last_at = [], [], set(), None
    compared, stopped, errors = 0, None, []

    def python_now():
        after_each = python_recordings(steps)
        if after_each != from_c:
            errors.append(f"after each cluster C recorded {from_c}, meaning() {after_each}")
        return after_each[-1] if after_each else ()

    for words in lines:
        stopped = why_not_covered(words, down, last_at)
        if stopped:
            break
        if words[0] in ("down", "up"):
            step = Step(int(words[1]), int(words[2]), words[0] == "down")
            steps.append(step)
            down ^= {step.key}
            last_at = step.at
            if recognizer.feed(step) == RECORDED:
                from_c.append(recognizer.recorded())
        elif words[0] == "reset":
            python_now()
            recognizer.reset()
            steps, from_c, down, last_at = [], [], set(), None
        elif words[0] in ("recorded", "recorded_presses"):
            presses = python_now()
            got = recognizer.text(presses) if words[0] == "recorded" else written_presses(presses)
            expected = "" if words[1] == "empty" and words[0] == "recorded" else words[1]
            compared += 1
            if got != expected:
                errors.append(f"{words[0]} is {words[1]} in the corpus, meaning() gives {got}")
        elif words[0] not in ("mode", "validate_recorded"):
            raise ValueError(f"unknown line in a recording case: {words}")
    python_now()
    return compared, stopped, errors


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("library")
    recognizer = Recognizer(parser.parse_args().library)
    compared, failed, left_out, partly = 0, 0, [], []
    for name, lines in read_cases(CORPUS):
        if ["mode", "record"] not in lines:
            left_out.append(f"{name}: not a recording")
            continue
        expectations, stopped, errors = check_case(recognizer, lines)
        for error in dict.fromkeys(errors):
            print(f"FAIL {name}: {error}")
        failed += bool(errors)
        if not expectations:
            left_out.append(f"{name}: {stopped or 'nothing is expected'}")
            continue
        compared += 1
        if stopped:
            partly.append(f"{name}: up to a line that {stopped}")
    for title, names in (("compared in part", partly), ("left out", left_out)):
        print(f"{title}: {len(names)}", *names, sep="\n  ")
    print(f"compared {compared} cases, {failed} differ")
    return 1 if failed or not compared else 0


if __name__ == "__main__":
    sys.exit(main())
