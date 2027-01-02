"""The stand itself: Magisk gives root to an app only when the person says so, and survives a reboot."""

from harness import magisk
from harness.checks import eventually
from harness.scenario import PLAIN, Scenario

SCRIPT = "/data/adb/service.d/lockem-e2e.sh"
MARKER = "/data/local/tmp/lockem-e2e-service"


class StandTest(Scenario):
    def setUp(self):
        super().setUp()
        magisk.install_manager(self)
        self.install(PLAIN)

    def test_app_gets_root_after_the_person_grants_it(self):
        magisk.expect_refused(self, PLAIN)
        magisk.grant(self, PLAIN)
        magisk.expect_root(self, PLAIN)

    def test_app_gets_no_root_after_the_person_denies_it(self):
        magisk.grant(self, PLAIN)
        magisk.expect_root(self, PLAIN)
        magisk.deny(self, PLAIN)
        magisk.expect_refused(self, PLAIN)

    def test_boot_script_runs_after_a_reboot(self):
        self.addCleanup(magisk.run_as_root, self.device, f"rm -f {SCRIPT} {MARKER}")
        magisk.run_as_root(
            self.device,
            "mkdir -p /data/adb/service.d && "
            f"printf '#!/system/bin/sh\\nid -u > {MARKER}\\nchmod 644 {MARKER}\\n' > {SCRIPT} && "
            f"chmod 755 {SCRIPT}",
        )
        self.assertEqual(self.device.shell("ls", "/data/local/tmp").split().count(MARKER.rsplit("/", 1)[1]), 0)

        self.device.reboot()

        self.assertEqual(magisk.version(self.device), magisk.VERSION)
        eventually(self.expect_script_ran)

    def expect_script_ran(self):
        answer = self.device.shell("sh", "-c", f"cat {MARKER} 2>&1 || true").strip()
        self.assertEqual(answer, "0")
