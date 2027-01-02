import struct
import unittest

import check_apk

ANDROID = "http://schemas.android.com/apk/res/android"


def manifest(
    package="com.quickgestures",
    application='android:testOnly="true" android:debuggable="true"',
    permission=None,
    extra="",
):
    permission = permission or f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    return f"""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="{ANDROID}" package="{package}">
    <permission android:name="{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="0x2" />
    <uses-permission android:name="{permission}" />
    <application {application}>
        <activity android:name="dev.nalinor.lockem.MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <provider android:name="androidx.startup.InitializationProvider" android:exported="false" />
        <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver"
            android:exported="true" android:permission="android.permission.DUMP" />
        {extra}
    </application>
</manifest>
"""


def badging(system="Quick Gestures", launcher="Lockem"):
    return (
        "package: name='x' versionCode='1'\n"
        f"application-label:'{system}'\n"
        f"application-label-en:'{system}'\n"
        f"launchable-activity: name='dev.nalinor.lockem.MainActivity'  label='{launcher}' icon=''\n"
    )


def elf(align):
    """A 64-bit little-endian ELF header with one loadable segment."""
    header = bytearray(64)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<Q", header, 32, 64)  # program header offset
    struct.pack_into("<HH", header, 54, 56, 1)  # entry size, count
    segment = bytearray(56)
    struct.pack_into("<I", segment, 0, 1)  # PT_LOAD
    struct.pack_into("<Q", segment, 48, align)
    return bytes(header + segment)


def libs(align=0x4000, abis=("arm64-v8a", "x86_64")):
    return {f"lib/{abi}/libpath.so": elf(align) for abi in abis}


def signed(*digests):
    """What apksigner prints about the certificates; it prints nothing like this for an unsigned APK."""
    return "".join(
        f"Signer #{number} certificate DN: CN=x\n"
        f"Signer #{number} certificate SHA-256 digest: {digest}\n"
        f"Signer #{number} certificate SHA-1 digest: {'0' * 40}\n"
        for number, digest in enumerate(digests, 1)
    )


OTHER_CERTIFICATE = "ab" * 32


class ProblemsTest(unittest.TestCase):
    def check(self, flavor="github", build="dev", xml=None, labels=None, native=None, certificates=None):
        if certificates is None:
            certificates = signed(check_apk.DEV_CERTIFICATE) if build == "dev" else ""
        return check_apk.problems(
            flavor,
            build,
            xml if xml is not None else manifest(),
            labels if labels is not None else badging(),
            native if native is not None else libs(),
            certificates,
        )

    def assertOneProblem(self, found, word):
        self.assertEqual(len(found), 1, found)
        self.assertIn(word, found[0])

    def test_accepts_a_correct_github_dev_apk(self):
        self.assertEqual(self.check(), [])

    def test_accepts_a_correct_play_release_apk(self):
        found = self.check(
            "play",
            "release",
            manifest("dev.nalinor.lockem", application=""),
            badging(system="Lockem"),
        )
        self.assertEqual(found, [])

    def test_release_must_not_be_test_only(self):
        found = self.check(build="release", xml=manifest(application='android:testOnly="true"'))
        self.assertOneProblem(found, "testOnly")

    def test_release_must_not_be_debuggable(self):
        found = self.check(build="release", xml=manifest(application='android:debuggable="true"'))
        self.assertOneProblem(found, "debuggable")

    def test_dev_must_be_test_only(self):
        found = self.check(xml=manifest(application='android:debuggable="true"'))
        self.assertOneProblem(found, "testOnly")

    def test_github_package_is_not_the_base_one(self):
        found = self.check(
            xml=manifest(
                "dev.nalinor.lockem",
                permission="dev.nalinor.lockem.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            )
        )
        self.assertTrue(any("package" in problem for problem in found), found)

    def test_android_name_differs_between_flavors(self):
        self.assertOneProblem(self.check(labels=badging(system="Lockem")), "Android name")

    def test_launcher_name_is_lockem_in_both(self):
        self.assertOneProblem(self.check(labels=badging(launcher="Quick Gestures")), "launcher")

    def test_requires_a_launcher_activity(self):
        labels = "application-label:'Quick Gestures'\n"
        self.assertOneProblem(self.check(labels=labels), "launcher")

    def test_rejects_a_new_permission(self):
        xml = manifest(extra="").replace(
            "<application", '<uses-permission android:name="android.permission.INTERNET" />\n<application'
        )
        self.assertOneProblem(self.check(xml=xml), "android.permission.INTERNET")

    def test_rejects_a_new_exported_component(self):
        xml = manifest(extra='<service android:name="dev.nalinor.lockem.Open" android:exported="true" />')
        self.assertOneProblem(self.check(xml=xml), "dev.nalinor.lockem.Open")

    def test_rejects_an_unprotected_profile_receiver(self):
        xml = manifest().replace(' android:permission="android.permission.DUMP"', "")
        found = self.check(xml=xml)
        self.assertTrue(any("ProfileInstallReceiver" in problem for problem in found), found)

    def test_dev_must_be_signed_with_the_committed_key(self):
        self.assertOneProblem(self.check(certificates=signed(OTHER_CERTIFICATE)), OTHER_CERTIFICATE)

    def test_dev_must_be_signed(self):
        self.assertOneProblem(self.check(certificates=""), "dev certificate")

    def test_dev_must_have_no_second_signer(self):
        certificates = signed(check_apk.DEV_CERTIFICATE, OTHER_CERTIFICATE)
        self.assertOneProblem(self.check(certificates=certificates), "dev certificate")

    def test_release_must_not_be_signed_with_the_dev_key(self):
        xml = manifest(application="")
        found = self.check(build="release", xml=xml, certificates=signed(check_apk.DEV_CERTIFICATE))
        self.assertOneProblem(found, "public dev key")

    def test_release_may_be_signed_with_another_key(self):
        xml = manifest(application="")
        found = self.check(build="release", xml=xml, certificates=signed(OTHER_CERTIFICATE))
        self.assertEqual(found, [])

    def test_needs_both_abis(self):
        self.assertOneProblem(self.check(native=libs(abis=("arm64-v8a",))), "x86_64")

    def test_rejects_other_abis(self):
        native = libs(abis=("arm64-v8a", "x86_64", "armeabi-v7a"))
        self.assertOneProblem(self.check(native=native), "armeabi-v7a")

    def test_needs_16_kb_segments(self):
        found = self.check(native=libs(align=0x1000))
        self.assertEqual(len(found), 2, found)
        self.assertIn("16 KB", found[0])


if __name__ == "__main__":
    unittest.main()
