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
        raise NotImplementedError

    def wait_for(self, text=None, description=None, timeout=30):
        """Waits for the one element that fits. Two of them are an error: the test must say which."""
        raise NotImplementedError

    def wait_gone(self, text=None, description=None, timeout=30):
        raise NotImplementedError

    def _wait(self, what, text, description, timeout, wanted):
        raise NotImplementedError

    def tap(self, text=None, description=None, timeout=30):
        """Waits for the element and taps its middle. Then wait for what the tap should bring."""
        raise NotImplementedError
