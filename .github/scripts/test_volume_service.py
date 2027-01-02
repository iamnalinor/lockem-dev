"""Reject any request to receive screen events, inspect windows or filter keys without system binding."""

import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

MAIN = Path(__file__).resolve().parents[2] / "app/src/main"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class VolumeServiceTest(unittest.TestCase):
    def test_only_android_can_bind_and_only_key_filtering_is_requested(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml")
        services = [
            service for service in manifest.findall("application/service")
            if service.find(f"intent-filter/action[@{ANDROID}name='android.accessibilityservice.AccessibilityService']")
            is not None
        ]
        self.assertEqual(len(services), 1)
        service = services[0]
        self.assertEqual(service.get(ANDROID + "permission"), "android.permission.BIND_ACCESSIBILITY_SERVICE")
        self.assertNotEqual(service.get(ANDROID + "directBootAware"), "true")
        meta = service.find(f"meta-data[@{ANDROID}name='android.accessibilityservice']")
        self.assertIsNotNone(meta)
        resource = meta.attrib[ANDROID + "resource"].removeprefix("@xml/")
        config = ET.parse(MAIN / "res/xml" / f"{resource}.xml").getroot()
        self.assertEqual(config.tag, "accessibility-service")
        self.assertEqual(config.get(ANDROID + "canRequestFilterKeyEvents"), "true")
        self.assertEqual(config.get(ANDROID + "accessibilityFlags"), "flagRequestFilterKeyEvents")
        allowed = {"canRequestFilterKeyEvents", "accessibilityFlags", "description", "summary"}
        self.assertFalse(set(config.attrib) - {ANDROID + name for name in allowed})
