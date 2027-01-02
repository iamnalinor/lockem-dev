"""Use the actual dev owner and Android's package state, with no daemon or AdbLink."""

from harness import checks
from harness.checks import App, eventually
from harness.device import wait_until
from harness.scenario import ACCOUNT, ACCOUNT_TYPE, ADMIN, PLAIN, Scenario


class FullTest(Scenario):
    def setUp(self):
        super().setUp()
        self.package = self.install_lockem()
        self.admin = f"{self.package}/dev.nalinor.lockem.owner.LockemAdmin"

    def probe(self, action, expected):
        result = self.device.shell(
            "am", "instrument", "-w", "-e", "action", action,
            f"{self.package}/dev.nalinor.lockem.owner.OwnerProbe",
        )
        self.assertIn(f"INSTRUMENTATION_RESULT: result={expected}", result.splitlines(), result)

    def remove_owner(self):
        if checks.is_admin(self.device, self.admin):
            self.device.shell("dpm", "remove-active-admin", "--user", "0", self.admin)
            wait_until("dev admin removed", lambda: not checks.is_admin(self.device, self.admin))
        self.assertIsNone(checks.device_owner(self.device))

    def test_owner_hides_and_returns_across_processes(self):
        self.install(PLAIN)
        self.device.open_app(PLAIN)
        checks.expect_app(self.device, PLAIN, App.VISIBLE)
        self.probe("hide", "NoAccess")
        self.addCleanup(self.remove_owner)
        self.device.shell("dpm", "set-device-owner", "--user", "0", self.admin)
        self.assertEqual(self.admin, checks.device_owner(self.device))
        self.addCleanup(self.restore_plain)
        self.probe("presence", "VISIBLE")
        self.probe("hide", "Done")
        checks.expect_app(self.device, PLAIN, App.HIDDEN)
        eventually(checks.expect_no_process, self.device, PLAIN)
        self.assertFalse(checks.in_launcher(self.device, PLAIN))
        self.probe("presence", "HIDDEN")
        self.probe("show", "Done")
        checks.expect_app(self.device, PLAIN, App.VISIBLE)
        self.device.open_app(PLAIN)
        self.probe("show", "Done")
        self.probe("missing", "GONE")
        self.remove_owner()
        self.probe("hide", "NoAccess")
        checks.expect_app(self.device, PLAIN, App.VISIBLE)

    def restore_plain(self):
        if checks.device_owner(self.device) == self.admin:
            self.probe("show", "Done")

    def test_other_owner_blocks_before_sign_out(self):
        self.make_device_owner()
        self.add_account()
        self.probe("check", f"owner={ADMIN}")
        self.assertEqual(["test"], checks.accounts(self.device, ACCOUNT_TYPE))

    def test_authenticator_refusal_needs_manual_sign_out(self):
        self.add_account()
        self.command(ACCOUNT, "remove-account")
        self.command(ACCOUNT, "add-refusing-account")
        self.probe("signOut", "OpenSettings/refused")
        self.probe("check", "OpenSettings")
        self.assertEqual(["refuse"], checks.accounts(self.device, ACCOUNT_TYPE))
        self.assertIsNone(checks.device_owner(self.device))

    def test_account_round_trip_before_owner(self):
        self.add_account()
        self.probe("check", "ConfirmSignOut")
        self.assertEqual(["test"], checks.accounts(self.device, ACCOUNT_TYPE))
        self.probe("signOut", "CanAssign/removed")
        self.assertEqual([], checks.accounts(self.device, ACCOUNT_TYPE))
        self.probe("accounts", f"{ACCOUNT}=false")
        self.command(ACCOUNT, "add-account")
        self.probe("accounts", f"{ACCOUNT}=true")

    def test_return_list_clears_only_after_confirmation(self):
        self.add_account()
        self.probe("signOut", "CanAssign/removed")
        self.probe("accounts", f"{ACCOUNT}=false")
        self.probe("finish", "false")
        self.command(ACCOUNT, "add-account")
        self.probe("accounts", f"{ACCOUNT}=true")
        self.probe("count", "1")
        self.probe("finish", "true")
        self.probe("count", "0")

    def test_owner_assignment_stops_at_remaining_account(self):
        self.add_account()
        self.addCleanup(self.remove_owner)
        self.probe("assign", "ConfirmSignOut")
        self.assertIsNone(checks.device_owner(self.device))
        self.assertEqual(["test"], checks.accounts(self.device, ACCOUNT_TYPE))

    def test_assignment_restores_backup_when_enabled(self):
        self.assign_with_backup(True)

    def test_assignment_unlocks_service_without_enabling_user_backup(self):
        self.assign_with_backup(False)

    def backup_enabled(self):
        output = self.device.shell("bmgr", "enabled").strip()
        self.assertIn(output, ("Backup Manager currently enabled", "Backup Manager currently disabled"))
        return output == "Backup Manager currently enabled"

    def set_backup(self, enabled):
        self.device.shell("bmgr", "enable", "true" if enabled else "false")
        self.assertEqual(enabled, self.backup_enabled())

    def assign_with_backup(self, enabled):
        self.addCleanup(self.set_backup, self.backup_enabled())
        self.set_backup(enabled)
        self.addCleanup(self.remove_owner)
        self.probe("assign", "Ready(manualBackup=false)")
        self.assertEqual(self.admin, checks.device_owner(self.device))
        self.probe("service", "true")
        self.assertEqual(enabled, self.backup_enabled())
        self.probe("open", "Ready(manualBackup=false)")
        self.assertEqual(enabled, self.backup_enabled())
