"""Real accessibility binding and input events, with the step 7 test daemon inside instrumentation."""

from harness.device import wait_until
from harness.keys import VOLUME_DOWN, VOLUME_UP, click, hold, sequence, shift
from harness.scenario import PLAIN, Scenario

ACCESS = "dev.nalinor.lockem.access"
DOWN = click(VOLUME_DOWN)
UP = click(VOLUME_UP)


class VolumeTest(Scenario):
    def setUp(self):
        super().setUp()
        self.package = self.install_lockem()
        self.device.install(self.config.test_apps[PLAIN].parents[2] / "volume-test.apk")
        self.addCleanup(self.device.uninstall, self.package + ".test")

    def enable_service(self):
        service = f"{self.package}/{ACCESS}.VolumeService"
        for key, value in (("enabled_accessibility_services", service), ("accessibility_enabled", "1")):
            before = self.device.shell("settings", "get", "secure", key).strip()
            restore = ("delete", "secure", key) if before == "null" else ("put", "secure", key, before)
            self.addCleanup(self.device.shell, "settings", *restore)
            self.device.shell("settings", "put", "secure", key, value)
        return service

    def start_probe(self, scenario, *, enable=True):
        self.buttons = self.plug_in_keys()
        component = f"{self.package}.test/{ACCESS}.VolumeProbe"
        self.probe = self.device.background("am", "instrument", "-w", "-r", "-e", "scenario", scenario, component)
        self.addCleanup(self.probe.close)
        if enable:
            self.phase("enable")
            self.enable_service()
        self.phase("bound")

    def phase(self, name):
        self.probe.wait_for("INSTRUMENTATION_STATUS: phase=" + name)

    def verify(self):
        code = self.probe.wait_for(r"INSTRUMENTATION_CODE: (-?\d+)").group(1)
        self.assertEqual("-1", code, self.probe.lines)

    def test_press_in_fifth_second_can_finish_after_sixth(self):
        self.start_probe("early")
        self.buttons.play(shift(sequence(hold(VOLUME_DOWN, 3300), UP), 4500))
        self.verify()

    def test_press_in_seventh_second_is_too_late(self):
        self.start_probe("late")
        self.buttons.play(shift(sequence(hold(VOLUME_DOWN, 3300), UP), 6500))
        self.verify()

    def test_short_hold_does_not_recover(self):
        self.start_probe("short")
        self.buttons.play(sequence(hold(VOLUME_DOWN, 2500), UP, gap=1000))
        self.verify()

    def test_interrupt_does_not_cancel_hold(self):
        self.start_probe("interrupt")
        self.buttons.play(sequence(hold(VOLUME_DOWN, 3300), UP))
        self.verify()

    def test_no_press_during_window(self):
        component = f"{self.package}.test/{ACCESS}.VolumeProbe"
        seed = self.device.shell("am", "instrument", "-w", "-r", "-e", "scenario", "seed", component)
        self.assertIn("INSTRUMENTATION_CODE: -1", seed)
        self.device.reboot()
        self.start_probe("idle")
        self.buttons.play(shift(UP, 9100))
        self.verify()

    def test_enabled_service_recovers_after_reboot(self):
        component = f"{self.package}.test/{ACCESS}.VolumeProbe"
        seed = self.device.shell("am", "instrument", "-w", "-r", "-e", "scenario", "seed", component)
        self.assertIn("INSTRUMENTATION_CODE: -1", seed)
        service = self.enable_service()
        self.device.reboot()
        self.assertIn(service, self.device.shell("settings", "get", "secure", "enabled_accessibility_services"))
        self.start_probe("reboot", enable=False)
        self.buttons.play(sequence(hold(VOLUME_DOWN, 3300), UP))
        self.verify()

    def test_only_screen_on_volume_without_a_daemon_reaches_the_engine(self):
        self.start_probe("combo")
        self.buttons.play(sequence(DOWN, DOWN))
        self.phase("daemon")
        self.buttons.play(sequence(DOWN, DOWN, DOWN))
        self.addCleanup(self.device.wake_and_unlock)
        self.device.shell("input", "keyevent", "KEYCODE_SLEEP")
        wait_until("screen is off", lambda: not self.device.screen_is_on())
        self.phase("offline")
        self.buttons.play(sequence(DOWN, DOWN, DOWN))
        self.assertFalse(self.device.screen_is_on())
        self.device.wake_and_unlock()
        self.device.shell("input", "keyevent", "KEYCODE_A")
        self.buttons.play(sequence(UP, DOWN, DOWN, DOWN))
        self.verify()
