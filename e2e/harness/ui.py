"""Walks through the screens of an app by what a person sees: text and descriptions."""

import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass

from harness.device import CommandFailed, TimedOut, wait_until

DUMP = "/data/local/tmp/lockem-e2e-ui.xml"


@dataclass(frozen=True)
class Element:
    text: str
    description: str
    package: str
    enabled: bool
    bounds: tuple  # left, top, right, bottom


class Ui:
    def __init__(self, device):
        self._device = device

    def elements(self):
        """Everything on the screen now. Waits for the screen to stop moving."""
        self._device.shell("rm", "-f", DUMP)
        # When the screen does not settle it writes no file but still returns success.
        answer = self._device.shell("uiautomator", "dump", DUMP)
        try:
            tree = ET.fromstring(self._device.shell("cat", DUMP))
        except CommandFailed:
            raise CommandFailed(f"uiautomator: {answer.strip()}") from None
        return [
            Element(
                text=node.get("text"),
                description=node.get("content-desc"),
                package=node.get("package"),
                enabled=node.get("enabled") == "true",
                bounds=tuple(map(int, re.findall(r"-?\d+", node.get("bounds")))),
            )
            for node in tree.iter("node")
        ]

    def wait_for(self, text=None, description=None, timeout=30):
        """Waits for the one element that fits. Two of them are an error: the test must say which."""
        found = self._wait(f"on the screen: text={text!r} description={description!r}", text, description, timeout, True)
        if len(found) > 1:
            raise AssertionError(f"{len(found)} elements fit text={text!r} description={description!r}: {found}")
        return found[0]

    def wait_gone(self, text=None, description=None, timeout=30):
        self._wait(f"gone: text={text!r} description={description!r}", text, description, timeout, False)

    def _wait(self, what, text, description, timeout, wanted):
        last = "nothing was read"
        found = []

        def probe():
            nonlocal last, found
            try:
                elements = self.elements()
            except CommandFailed as error:
                last = str(error)
                return False
            last = [element.text or element.description for element in elements if element.text or element.description]
            found = [e for e in elements if text in (None, e.text) and description in (None, e.description)]
            return bool(found) == wanted

        if text is None and description is None:
            raise ValueError("look for a text or a description")
        try:
            wait_until(what, probe, timeout)
        except TimedOut as error:
            raise TimedOut(f"{error}. Last seen: {last}") from None
        return found

    def tap(self, text=None, description=None, timeout=30):
        """Waits for the element and taps its middle. Then wait for what the tap should bring."""
        element = self.wait_for(text, description, timeout)
        if not element.enabled:
            raise AssertionError(f"disabled, so a tap does nothing: {element}")
        left, top, right, bottom = element.bounds
        self._device.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
