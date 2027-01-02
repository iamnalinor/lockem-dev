"""Reject any request to receive screen events, inspect windows or leak the brand in Accessibility."""

import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

SRC = Path(__file__).resolve().parents[2] / "app/src"
MAIN = SRC / "main"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def _strings(flavor):
    merged = {}
    for folder in (MAIN / "res/values", SRC / flavor / "res/values"):
        if not folder.exists():
            continue
        for xml in sorted(folder.glob("*.xml")):
            for node in ET.parse(xml).getroot().findall("string"):
                merged[node.attrib["name"]] = "".join(node.itertext())
    return merged


def _resolve(value, strings):
    if value and value.startswith("@string/"):
        return strings[value.removeprefix("@string/")]
    return value


class VolumeServiceTest(unittest.TestCase):
    def _service(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml")
        services = [
            service for service in manifest.findall("application/service")
            if service.find(f"intent-filter/action[@{ANDROID}name='android.accessibilityservice.AccessibilityService']")
            is not None
        ]
        self.assertEqual(len(services), 1)
        return manifest, services[0]

    def test_only_android_can_bind_and_only_key_filtering_is_requested(self):
        _, service = self._service()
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

    def test_label_and_description_match_each_flavor_without_leaking_brand(self):
        manifest, service = self._service()
        application = manifest.find("application")
        meta = service.find(f"meta-data[@{ANDROID}name='android.accessibilityservice']")
        resource = meta.attrib[ANDROID + "resource"].removeprefix("@xml/")
        config = ET.parse(MAIN / "res/xml" / f"{resource}.xml").getroot()
        raw_label = service.get(ANDROID + "label") or application.get(ANDROID + "label")
        raw_desc = config.get(ANDROID + "description")
        for flavor, expected_label in (("github", "Quick Gestures"), ("play", "Lockem")):
            strings = _strings(flavor)
            label = _resolve(raw_label, strings)
            description = _resolve(raw_desc, strings)
            self.assertEqual(label, expected_label, f"{flavor} accessibility label")
            self.assertNotIn("lockem", description.lower(), f"{flavor} description must not name the app")
            self.assertIn("light", description.lower(), f"{flavor} description must explain Light recovery")
            self.assertIn("adb", description.lower(), f"{flavor} description must mention ADB")

    def test_vibrate_permission_is_declared_once_in_main_manifest(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml")
        main_perms = {node.get(ANDROID + "name") for node in manifest.findall("uses-permission")}
        self.assertIn("android.permission.VIBRATE", main_perms)
        for flavor in ("github", "play"):
            flavor_manifest = SRC / flavor / "AndroidManifest.xml"
            if flavor_manifest.exists():
                perms = {node.get(ANDROID + "name") for node in ET.parse(flavor_manifest).findall("uses-permission")}
                self.assertNotIn("android.permission.VIBRATE", perms)
