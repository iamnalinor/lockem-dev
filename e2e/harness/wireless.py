"""Wireless debugging, switched on and paired as a person does it in Android's own windows."""

import re

from harness import checks
from harness.device import CommandFailed, TimedOut, wait_until

WIRELESS, USB, KEY_LIFETIME = "adb_wifi_enabled", "adb_enabled", "adb_allowed_connection_time"
PAGE = "Wireless debugging"


class Wireless:
    def __init__(self, device, ui):
        self._device = device
        self._ui = ui

    # Wi-Fi

    def turn_wifi(self, on):
        self._device.shell("svc", "wifi", "enable" if on else "disable")
        wait_until(f"Wi-Fi {'is connected' if on else 'is off'}", lambda: self._wifi_settled() == on, timeout=60)

    def _wifi_settled(self):
        """Android closes its question about the network at every change of Wi-Fi, so wait for the last one."""
        status = self._device.shell("cmd", "wifi", "status")
        if "Wifi is connected" not in status:
            return False
        return re.search(r"WIFI.*VALIDATED", self._device.shell("dumpsys", "connectivity")) is not None

    # The switch and the question about the network

    def enabled(self):
        return checks.setting(self._device, "global", WIRELESS) == "1"

    def switch_on(self):
        """As the switch in Settings does. Android asks about the network only if it is not trusted yet."""
        self._device.shell("settings", "put", "global", WIRELESS, "1")

    def question_is_open(self):
        try:
            return any(element.text.lower() == "allow" for element in self._ui.elements())
        except CommandFailed:
            return False

    def answer(self, allow):
        """Allows this network for good, or refuses it."""
        wait_until("Android asks about the network", self.question_is_open)
        if allow:
            self._tap("Always allow on this network")
        self._tap("Allow" if allow else "Cancel")
        wait_until("the question is closed", lambda: not self.question_is_open())

    def allow_this_network(self):
        """Ends with debugging on and the network trusted."""
        self.turn_wifi(True)
        self.switch_on()
        try:
            wait_until("Android asks about the network", self.question_is_open, timeout=10)
        except TimedOut:
            if not self.enabled():
                raise
            return  # trusted already
        self.answer(allow=True)
        wait_until("wireless debugging is on", self.enabled)

    def forget_everything(self):
        """The button in the developer options: no computer and no network is trusted after it."""
        self._open_developer_options("clear_adb_keys")
        self._scroll_to("Revoke USB debugging authorizations")
        self._tap("OK")
        self._device.shell("input", "keyevent", "KEYCODE_HOME")

    # The window with the code

    def open_pairing_window(self):
        """Returns the code."""
        self._open_developer_options("toggle_adb_wireless")
        self._scroll_to(PAGE)
        self._scroll_to("Pair device with pairing code")
        return wait_until("the code is on the screen", self._code)

    def _code(self):
        try:
            texts = [element.text for element in self._ui.elements()]
        except CommandFailed:
            return None
        return next((text for text in texts if re.fullmatch(r"\d{6}", text)), None)

    def close_settings(self):
        self._device.shell("am", "force-stop", "com.android.settings")

    def _open_developer_options(self, row):
        self.close_settings()
        self._device.shell("settings", "put", "global", "development_settings_enabled", "1")
        # Settings switches its developer page on only when another of its pages opens after that.
        self._device.shell("am", "start", "-a", "android.settings.DEVICE_INFO_SETTINGS")
        page = "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"
        resolve = ("cmd", "package", "resolve-activity", "--brief", "-a", page)
        wait_until(
            "the developer page is switched on",
            lambda: "com.android.settings/" in self._device.shell(*resolve),
        )
        self.close_settings()
        # Without -W: it waits forever for a page that Settings replaces with another one.
        self._device.shell("am", "start", "-a", page, "--es", ":settings:fragment_args_key", row)

    def _scroll_to(self, text):
        """Looks down the page, and back up from its end: the page itself may have jumped past the row."""
        before, ends = None, [("450", "250"), ("250", "450")]

        def probe():
            nonlocal before
            try:
                now = self._ui.elements()
                row = self._find(text)
            except CommandFailed:
                return None
            if row is not None:
                # Tap only what stands still.
                return row if row in now else None
            if now == before:
                ends.reverse()
            before = now
            # Slowly, so that the page does not fly on past a row.
            self._device.shell("input", "swipe", "160", ends[0][0], "160", ends[0][1], "1000")
            return None

        self._tap_element(wait_until(f"{text!r} stands still", probe, timeout=90))

    # Taps by text in any letter case: older versions write buttons in capitals

    def _find(self, text):
        found = [element for element in self._ui.elements() if element.text.lower() == text.lower()]
        return found[0] if found else None

    def _tap(self, text):
        def probe():
            try:
                return self._find(text)
            except CommandFailed:
                return None

        self._tap_element(wait_until(f"on the screen: {text!r}", probe))

    def _tap_element(self, element):
        left, top, right, bottom = element.bounds
        self._device.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    # The notification

    def type_into_notification(self, button, text):
        self._device.shell("cmd", "statusbar", "expand-notifications")
        self._tap(button)
        # The field has the keyboard as soon as the button turns into it.
        wait_until("the field has the focus", lambda: "mInputShown=true" in self._device.shell("dumpsys", "input_method"))
        self._device.shell("input", "text", text)
        self._ui.tap(description="Send")

    def debugging_notification_shown(self):
        """Android's own one about a connected computer."""
        return "Wireless debugging connected" in self._device.shell("dumpsys", "notification", "--noredact")
