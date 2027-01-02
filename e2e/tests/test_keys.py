import json

from harness.checks import processes
from harness.device import wait_until
from harness.keys import (
    POWER,
    TOOL,
    VOLUME_DOWN,
    VOLUME_UP,
    BadTiming,
    Step,
    assert_same,
    click,
    deviations,
    hold,
    nested,
    sequence,
    together,
)
from harness.scenario import Scenario

# Written by hand, so that a mistake in the builders does not agree with itself.
GESTURES = {
    "click": (click(VOLUME_UP), (Step(0, VOLUME_UP, True), Step(100, VOLUME_UP, False))),
    "hold": (hold(POWER), (Step(0, POWER, True), Step(800, POWER, False))),
    "sequence": (
        sequence(click(VOLUME_UP), hold(VOLUME_DOWN)),
        (
            Step(0, VOLUME_UP, True),
            Step(100, VOLUME_UP, False),
            Step(300, VOLUME_DOWN, True),
            Step(1100, VOLUME_DOWN, False),
        ),
    ),
    "together": (
        together(click(VOLUME_UP), click(VOLUME_DOWN, ms=150)),
        (
            Step(0, VOLUME_UP, True),
            Step(0, VOLUME_DOWN, True),
            Step(100, VOLUME_UP, False),
            Step(150, VOLUME_DOWN, False),
        ),
    ),
    "nested": (
        nested(VOLUME_UP, click(VOLUME_DOWN), hold(VOLUME_DOWN)),
        (
            Step(0, VOLUME_UP, True),
            Step(200, VOLUME_DOWN, True),
            Step(300, VOLUME_DOWN, False),
            Step(500, VOLUME_DOWN, True),
            Step(1300, VOLUME_DOWN, False),
            Step(1500, VOLUME_UP, False),
        ),
    ),
}


def report_accuracy(device, what, plan, read):
    """One line for the log. How long each press took against its plan, by the time of the kernel."""
    off = deviations(plan, read)
    errors = sorted(abs(off[i + 1] - off[i]) for i in range(0, len(off), 2))
    numbers = {"median_ms": round(errors[len(errors) // 2], 3), "worst_ms": round(errors[-1], 3)}
    print("\naccuracy", json.dumps({"api": device.api, "what": what, "presses": len(errors), **numbers}), flush=True)


class GesturesArriveTest(Scenario):
    """What was played against what Android's own getevent read from /dev/input."""

    def setUp(self):
        super().setUp()
        self.keys = self.plug_in_keys()
        self.recorder = self.record(self.keys)

    def test_every_kind_of_gesture(self):
        for name, (gesture, expected) in GESTURES.items():
            with self.subTest(name):
                self.keys.play(gesture)
                assert_same(expected, self.recorder.steps())

    def test_comparison_notices_every_difference(self):
        self.keys.play(hold(VOLUME_UP, ms=560))
        read = self.recorder.steps()
        assert_same(hold(VOLUME_UP, ms=560), read)
        for name, wrong in {
            "shorter": click(VOLUME_UP, ms=500),
            "longer": hold(VOLUME_UP, ms=620),
            "another key": hold(VOLUME_DOWN, ms=560),
            "one more press": sequence(hold(VOLUME_UP, ms=560), click(VOLUME_UP)),
            "released at once": (Step(0, VOLUME_UP, True), Step(0, VOLUME_UP, True)),
        }.items():
            with self.subTest(name), self.assertRaises(AssertionError):
                assert_same(wrong, read)
        self.assertEqual(self.recorder.steps(), [], "nothing was pressed since")

    def test_lands_on_the_right_side_of_every_threshold(self):
        # The recognizer tells 80, 300 and 500 ms apart. Five rounds on both sides of each.
        plan = sequence(*[click(VOLUME_UP, ms=ms) for ms in (60, 100, 280, 320, 480, 520) * 5], gap=70)
        self.keys.play(plan)
        read = self.recorder.steps()
        durations = [(read[i + 1].at - read[i].at, plan[i + 1].at - plan[i].at) for i in range(0, len(plan), 2)]
        report_accuracy(self.device, "volume", plan, read)
        for actual, planned in durations:
            for threshold in (80, 300, 500):
                self.assertEqual(actual < threshold, planned < threshold, f"{planned} ms came out as {actual} ms")

    def _uptime(self):
        return float(self.device.shell("cat", "/proc/uptime").split()[0])

    def test_reports_a_gesture_that_the_emulator_delayed(self):
        playing = self.keys.start(hold(VOLUME_UP, ms=1000))
        wait_until("the key is down", lambda: len(self.recorder.pressed_so_far()) == 1)
        # The program stops with the key down and comes back after the planned release.
        [program] = processes(self.device, TOOL)
        self.device.shell("kill", "-STOP", str(program.pid))
        until = self._uptime() + 1.5
        wait_until("the release is late", lambda: self._uptime() > until)
        self.device.shell("kill", "-CONT", str(program.pid))
        with self.assertRaises(BadTiming):
            playing.wait()


class AndroidReactsTest(Scenario):
    def test_power_turns_the_screen_off_and_on(self):
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        self.assertTrue(self.device.screen_is_on())
        # Android is busiest here, so this is the hardest place to press on time.
        for reached, target in (("off", False), ("on", True)):
            keys.play(click(POWER))
            report_accuracy(self.device, f"power, screen {reached}", click(POWER), recorder.steps())
            wait_until(f"the screen is {reached}", lambda wanted=target: self.device.screen_is_on() == wanted)

    def test_unplugging_releases_a_key(self):
        keys = self.plug_in_keys()
        recorder = self.record(keys)
        keys.start(hold(VOLUME_UP, ms=60_000))
        wait_until("the key is down", lambda: len(recorder.pressed_so_far()) == 1)
        keys.close()
        wait_until("the key is up", lambda: [step.down for step in recorder.pressed_so_far()] == [True, False])


class ImpossibleGesturesTest(Scenario):
    def test_refuses_them(self):
        keys = self.plug_in_keys()
        down, up = Step(0, POWER, True), Step(100, POWER, False)
        for name, gesture in {
            "nothing": (),
            "never released": (down,),
            "never pressed": (up,),
            "pressed twice": (down, Step(50, POWER, True), up),
            "back in time": (down, Step(100, VOLUME_UP, True), Step(50, VOLUME_UP, False), up),
        }.items():
            with self.subTest(name), self.assertRaises(ValueError):
                keys.start(gesture)


