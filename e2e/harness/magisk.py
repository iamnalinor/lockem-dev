"""Magisk on the emulator of e2e/magisk.sh, used the way a person uses it.

Magisk 31.1 has no window that asks: an app that nobody allowed is refused at once. A person allows it
beforehand in the Magisk app and takes that back there too. Magisk's database is never read.
"""

import os

PACKAGE = "com.topjohnwu.magisk"
VERSION = 31100
# What `su` of Magisk prints and returns to an app it does not allow.
REFUSED = "exit=13 Permission denied"


def version(device):
    """The version code of the running Magisk."""
    return int(device.shell("magisk", "-V"))


def install_manager(scenario):
    """Installs the Magisk app until the end of the test."""
    scenario.install_apk(os.environ["MAGISK_APK"], PACKAGE)
    # Else its first start asks about notifications, over its own screens.
    scenario.device.shell("pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")


def grant(scenario, package):
    """The person allows the app: Superuser tab, the + button, a tick next to the app."""
    ui = scenario.ui
    _open_superuser_tab(scenario)
    ui.tap(description="Grant Superuser")
    box = ui.wait_switch(package)
    if not box.checked:
        ui.tap_element(box)
        ui.wait_switch(package, checked=True)
    ui.tap(description="Back")
    # The tab lists the app only after Magisk has saved the rule.
    ui.wait_switch(package, checked=True)
    _forget_last_answer(scenario.device)


def deny(scenario, package):
    """The person switches the app off on the Superuser tab. It must have been allowed before."""
    ui = scenario.ui
    _open_superuser_tab(scenario)
    ui.tap_element(ui.wait_switch(package, checked=True))
    ui.wait_switch(package, checked=False)
    # The switch moves before the rule is saved. A fresh start of the app shows what was saved.
    _open_superuser_tab(scenario)
    ui.wait_switch(package, checked=False)
    _forget_last_answer(scenario.device)


def ask_for_root(scenario, package):
    """Has a test app run `su -c id` from its own process. Returns "exit=<code> <output>"."""
    return scenario.ask(package, "su")


def expect_root(scenario, package):
    answer = ask_for_root(scenario, package)
    if not answer.startswith("exit=0 uid=0("):
        raise AssertionError(f"{package} did not get root: {answer}")


def expect_refused(scenario, package):
    answer = ask_for_root(scenario, package)
    if answer != REFUSED:
        raise AssertionError(f"{package} was not refused by Magisk: {answer}")


def run_as_root(device, script):
    """Runs a shell script as root through adb, not through Magisk: for setting a test up."""
    device.run_adbd_as("root")
    try:
        return device.shell("sh", "-c", script)
    finally:
        device.run_adbd_as("unroot")


def _open_superuser_tab(scenario):
    scenario.device.shell("am", "force-stop", PACKAGE)
    scenario.device.open_app(PACKAGE)
    scenario.ui.tap("Superuser")


def _forget_last_answer(device):
    # magiskd keeps the rule of the uid that asked last and uses it for 3 s after each request, even
    # when the rule has changed. A request from another uid, the adb shell, makes it look again.
    device.shell("sh", "-c", "su -c true || true")
