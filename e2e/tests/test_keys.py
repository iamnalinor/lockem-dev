import json
import unittest

from harness.checks import key_down_devices, key_is_down, key_released, processes
from harness.device import wait_until
from harness.keys import (
    POWER,
    TOGETHER_DOWN_MS,
    TOGETHER_UP_MS,
    TOLERANCE_MS,
    TOOL,
    VOLUME_DOWN,
    VOLUME_UP,
    BadTiming,
    Step,
    assert_same,
    check_timing,
    click,
    deviations,
    hold,
    meaning,
    nested,
    sequence,
    shift,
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


def report_errors(device, what, errors):
    """One line for the log. Median and worst timing error against the plan, by the time of the kernel."""
    ordered = sorted(errors)
    numbers = {"median_ms": round(ordered[len(ordered) // 2], 3), "worst_ms": round(ordered[-1], 3)}
    print("\naccuracy", json.dumps({"api": device.api, "what": what, "presses": len(ordered), **numbers}), flush=True)


def report_accuracy(device, what, plan, read):
    """One line for the log. How long each press took against its plan, by the time of the kernel."""
    off = deviations(plan, read)
    report_errors(device, what, [abs(off[i + 1] - off[i]) for i in range(0, len(off), 2)])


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

    def test_played_and_read_times_are_on_one_clock(self):
        # Both go to meaning(), which drops fractions of absolute times, as the daemon does with CLOCK_MONOTONIC.
        played = self.keys.play(click(VOLUME_UP))
        for sent, read in zip(played, self.recorder.steps(), strict=True):
            self.assertLess(abs(read.at - sent.at), TOLERANCE_MS, f"played {sent}, read {read}")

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
        # The recognizer tells 500 ms holds, 80 ms pair down-deltas, and 300 ms pair up-deltas apart.
        with self.subTest("hold 500 ms"):
            plan = sequence(*[click(VOLUME_UP, ms=ms) for ms in (480, 520) * 5], gap=70)
            self.keys.play(plan)
            read = self.recorder.steps()
            assert_same(plan, read)
            self.assertEqual(meaning(read), meaning(plan))
            durations = [(read[i + 1].at - read[i].at, plan[i + 1].at - plan[i].at) for i in range(0, len(plan), 2)]
            report_errors(self.device, "hold 500 ms", [abs(actual - planned) for actual, planned in durations])
            for actual, planned in durations:
                self.assertEqual(actual < 500, planned < 500, f"hold {planned} ms came out as {actual:.3f} ms")

        with self.subTest("pair down 80 ms"):
            down_60 = (
                Step(0, VOLUME_UP, True),
                Step(60, VOLUME_DOWN, True),
                Step(200, VOLUME_UP, False),
                Step(220, VOLUME_DOWN, False),
            )
            down_100 = (
                Step(0, VOLUME_UP, True),
                Step(100, VOLUME_DOWN, True),
                Step(220, VOLUME_UP, False),
                Step(240, VOLUME_DOWN, False),
            )
            self.assertNotEqual(meaning(down_60), meaning(down_100))
            plan = sequence(*(down_60, down_100) * 5, gap=70)
            self.keys.play(plan)
            read = self.recorder.steps()
            assert_same(plan, read)
            self.assertEqual(meaning(read), meaning(plan))
            deltas = [(read[i + 1].at - read[i].at, plan[i + 1].at - plan[i].at) for i in range(0, len(plan), 4)]
            report_errors(self.device, "pair down 80 ms", [abs(actual - planned) for actual, planned in deltas])
            for actual, planned in deltas:
                self.assertEqual(
                    actual <= TOGETHER_DOWN_MS,
                    planned <= TOGETHER_DOWN_MS,
                    f"down delta {planned} ms came out as {actual:.3f} ms",
                )

        with self.subTest("pair up 300 ms"):
            up_280 = (
                Step(0, VOLUME_UP, True),
                Step(20, VOLUME_DOWN, True),
                Step(120, VOLUME_UP, False),
                Step(400, VOLUME_DOWN, False),
            )
            up_320 = (
                Step(0, VOLUME_UP, True),
                Step(20, VOLUME_DOWN, True),
                Step(120, VOLUME_UP, False),
                Step(440, VOLUME_DOWN, False),
            )
            self.assertNotEqual(meaning(up_280), meaning(up_320))
            plan = sequence(*(up_280, up_320) * 5, gap=70)
            self.keys.play(plan)
            read = self.recorder.steps()
            assert_same(plan, read)
            self.assertEqual(meaning(read), meaning(plan))
            deltas = [
                (abs(read[i + 3].at - read[i + 2].at), abs(plan[i + 3].at - plan[i + 2].at))
                for i in range(0, len(plan), 4)
            ]
            report_errors(self.device, "pair up 300 ms", [abs(actual - planned) for actual, planned in deltas])
            for actual, planned in deltas:
                self.assertEqual(
                    actual <= TOGETHER_UP_MS,
                    planned <= TOGETHER_UP_MS,
                    f"up delta {planned} ms came out as {actual:.3f} ms",
                )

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
            # Two presses within 300 ms would open the camera instead.
            keys.play(shift(click(POWER), 500))
            report_accuracy(self.device, f"power, screen {reached}", click(POWER), recorder.steps())
            wait_until(f"the screen is {reached}", lambda wanted=target: self.device.screen_is_on() == wanted)

    def test_unplugging_releases_a_key(self):
        keys = self.plug_in_keys()
        keys.start(hold(VOLUME_UP, ms=60_000))
        [keyboard] = wait_until("the key is down", lambda: key_down_devices(self.device, VOLUME_UP))
        self.assertTrue(key_is_down(self.device, VOLUME_UP))
        self.assertFalse(key_is_down(self.device, VOLUME_DOWN))
        self.assertFalse(key_released(self.device, VOLUME_UP, keyboard))
        keys.close()
        wait_until("the key is up", lambda: key_released(self.device, VOLUME_UP, keyboard))
        self.assertFalse(key_is_down(self.device, VOLUME_UP))


class TimingTest(unittest.TestCase):
    """When a delay makes another gesture of it. Needs no emulator."""

    def _check(self, gesture, *times):
        check_timing(gesture, [Step(at, step.key, step.down) for at, step in zip(times, gesture, strict=True)])

    def test_delays_that_change_nothing(self):
        self._check(click(POWER), 5000, 5185)
        self._check(hold(VOLUME_UP), 0, 950)
        self._check(sequence(click(VOLUME_UP), click(VOLUME_UP)), 0, 150, 400, 480)
        self._check(together(click(VOLUME_UP), click(VOLUME_DOWN)), 0, 70, 100, 250)
        # An outer press with a nested child is always a hold in combo.c, even below 500 ms.
        self._check(nested(VOLUME_UP, click(VOLUME_DOWN)), 0, 200, 300, 499.9)
        # A pair's kind comes from the longer of its two keys.
        self._check(together(click(VOLUME_UP, ms=450), hold(VOLUME_DOWN, ms=550)), 0, 0, 510, 550)
        # A pair enclosing a nested child is always a hold regardless of duration.
        enclosing_pair = (
            Step(0, VOLUME_DOWN, True),
            Step(10, VOLUME_UP, True),
            Step(150, POWER, True),
            Step(250, POWER, False),
            Step(350, VOLUME_DOWN, False),
            Step(400, VOLUME_UP, False),
        )
        self._check(enclosing_pair, 0, 10, 150, 250, 350, 510)

    def test_delays_that_make_another_gesture(self):
        pair_pause = (
            Step(0, VOLUME_UP, True),
            Step(10, VOLUME_DOWN, True),
            Step(200, VOLUME_DOWN, False),
            Step(350, VOLUME_UP, False),
            Step(4250, VOLUME_UP, True),
            Step(4350, VOLUME_UP, False),
        )
        enclosing_pair = (
            Step(0, VOLUME_DOWN, True),
            Step(10, VOLUME_UP, True),
            Step(150, POWER, True),
            Step(250, POWER, False),
            Step(350, VOLUME_DOWN, False),
            Step(400, VOLUME_UP, False),
        )
        for name, gesture, times in (
            ("a click became a hold", click(POWER, ms=450), (0, 500)),
            ("a hold became a click", hold(POWER, ms=550), (0, 499)),
            ("not together", together(click(VOLUME_UP), click(VOLUME_DOWN)), (0, 90, 100, 190)),
            ("not released together", together(hold(VOLUME_UP), hold(VOLUME_DOWN)), (0, 0, 800, 1101)),
            ("pair longer key dropped below hold", together(click(VOLUME_UP, ms=450), hold(VOLUME_DOWN, ms=520)), (0, 0, 450, 499)),
            ("the combo ended", sequence(click(VOLUME_UP), click(VOLUME_UP), gap=3900), (0, 100, 4101, 4201)),
            (
                "nested gesture pause ended combo",
                sequence(nested(VOLUME_UP, click(VOLUME_DOWN), lead=200, tail=400), click(VOLUME_DOWN), gap=3900),
                (0, 200, 300, 700, 4800, 4900),
            ),
            ("pair pause ended combo", pair_pause, (0, 10, 200, 350, 4400, 4500)),
            ("nested collapsed into pair", nested(VOLUME_UP, click(VOLUME_DOWN), lead=100, tail=250), (0, 75, 200, 450)),
            ("nested pair split apart", enclosing_pair, (0, 90, 150, 250, 350, 400)),
            ("much too late", hold(VOLUME_UP), (0, 1101)),
        ):
            with self.subTest(name), self.assertRaises(BadTiming):
                self._check(gesture, *times)


class WholeMillisecondsTest(unittest.TestCase):
    """The daemon drops the fraction of every event time before it subtracts two of them. Needs no emulator."""

    def _same_meaning(self, times, whole, gesture):
        steps = [Step(at, step.key, step.down) for at, step in zip(times, gesture, strict=True)]
        plan = [Step(at, step.key, step.down) for at, step in zip(whole, gesture, strict=True)]
        self.assertEqual(meaning(steps), meaning(plan), f"{times} must read as {whole}")

    def test_both_sides_of_every_threshold(self):
        press = click(POWER)
        pair = (
            Step(0, VOLUME_UP, True),
            Step(0, VOLUME_DOWN, True),
            Step(0, VOLUME_UP, False),
            Step(0, VOLUME_DOWN, False),
        )
        two = (*press, *press)
        for name, gesture, times, whole in (
            # 499.3 ms apart, but 500 in whole milliseconds.
            ("499.3 ms is a hold", press, (1000.8, 1500.1), (1000, 1500)),
            ("499.9 ms is a click", press, (1000.0, 1499.9), (1000, 1499)),
            ("80.2 ms down stays apart", pair, (1000.9, 1081.1, 1200.0, 1210.0), (1000, 1081, 1200, 1210)),
            ("80.8 ms down is a pair", pair, (1000.1, 1080.9, 1200.0, 1210.0), (1000, 1080, 1200, 1210)),
            ("300.2 ms up stays apart", pair, (1000.0, 1010.0, 1100.9, 1401.1), (1000, 1010, 1100, 1401)),
            ("300.8 ms up is a pair", pair, (1000.0, 1010.0, 1100.1, 1400.9), (1000, 1010, 1100, 1400)),
            ("4000.2 ms ends the combo", two, (1000.0, 1100.9, 5101.1, 5200.0), (1000, 1100, 5101, 5200)),
            ("4000.8 ms keeps the combo", two, (1000.0, 1100.1, 5100.9, 5200.0), (1000, 1100, 5100, 5200)),
        ):
            with self.subTest(name):
                self._same_meaning(times, whole, gesture)

    def test_a_planned_click_that_the_daemon_sees_as_a_hold(self):
        steps = [Step(1000.8, POWER, True), Step(1500.1, POWER, False)]
        self.assertEqual(meaning(steps), meaning(hold(POWER, ms=500)))
        with self.assertRaises(BadTiming):
            check_timing(click(POWER, ms=499), steps)

    def test_accuracy_keeps_the_fraction(self):
        steps = [Step(1000.8, POWER, True), Step(1500.1, POWER, False)]
        self.assertAlmostEqual(deviations(click(POWER, ms=500), steps)[1], -0.7)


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


