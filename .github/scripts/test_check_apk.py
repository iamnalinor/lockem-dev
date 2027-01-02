import struct
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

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
    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />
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
        <provider android:name="dev.nalinor.lockem.daemon.LinkProvider"
            android:exported="true" android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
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


def elf(align, machine=62, kind=3, loader="/system/bin/linker64", pie=True, needed=("libc.so",)):
    """A 64-bit little-endian program: one loadable segment with the name of its loader and its libraries."""
    names = b"\0" + b"".join(name.encode() + b"\0" for name in (loader or "", *needed))
    start = 64 + 3 * 56
    dynamic = [(5, 0x10000 + start), (0x6FFFFFFB, 0x08000001 if pie else 1)]
    dynamic += [(1, names.index(b"\0" + name.encode() + b"\0") + 1) for name in needed] + [(0, 0)]
    table = b"".join(struct.pack("<QQ", *entry) for entry in dynamic)
    size = start + len(names) + len(table)

    def segment(what, place, length, alignment=1):
        return struct.pack("<IIQQQQQQ", what, 4, place, 0x10000 + place, 0, length, length, alignment)

    header = bytearray(64)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<HH", header, 16, kind, machine)
    struct.pack_into("<Q", header, 32, 64)  # program header offset
    struct.pack_into("<HH", header, 54, 56, 3)  # entry size, count
    segments = (
        segment(1, 0, size, align)  # PT_LOAD
        + segment(3 if loader else 4, start + 1, len(loader or "") + 1)  # PT_INTERP or PT_NOTE
        + segment(2, start + len(names), len(table))  # PT_DYNAMIC
    )
    return bytes(header + segments + names + table)


MACHINES = {"arm64-v8a": 183, "x86_64": 62}


def libs(align=0x4000, abis=("arm64-v8a", "x86_64")):
    return {f"lib/{abi}/liblockemd.so": elf(align, MACHINES.get(abi, 40)) for abi in abis}


def signed(*digests):
    """What apksigner prints about the certificates of a signed APK."""
    return "".join(
        f"Signer #{number} certificate DN: CN=x\n"
        f"Signer #{number} certificate SHA-256 digest: {digest}\n"
        f"Signer #{number} certificate SHA-1 digest: {'0' * 40}\n"
        for number, digest in enumerate(digests, 1)
    )


OTHER_CERTIFICATE = "ab" * 32


class ProblemsTest(unittest.TestCase):
    def check(self, flavor="github", build="dev", xml=None, labels=None, native=None, certificates=None):
        if certificates is None and build == "dev":
            certificates = signed(check_apk.DEV_CERTIFICATE)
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

    def test_rejects_a_new_permission_in_any_form(self):
        for tag in ("uses-permission-sdk-23", "uses-permission-sdk-m", "permission-tree"):
            added = f'<{tag} android:name="android.permission.INTERNET" />'
            xml = manifest().replace("<application", f"{added}\n<application")
            self.assertOneProblem(self.check(xml=xml), "android.permission.INTERNET")

    def test_rejects_a_new_exported_component(self):
        xml = manifest(extra='<service android:name="dev.nalinor.lockem.Open" android:exported="true" />')
        self.assertOneProblem(self.check(xml=xml), "dev.nalinor.lockem.Open")

    def test_rejects_an_unprotected_profile_receiver(self):
        xml = manifest().replace(' android:permission="android.permission.DUMP"', "")
        found = self.check(xml=xml)
        self.assertTrue(any("ProfileInstallReceiver" in problem for problem in found), found)

    def test_rejects_a_link_without_its_guard(self):
        xml = manifest().replace("INTERACT_ACROSS_USERS_FULL", "INTERNET")
        self.assertOneProblem(self.check(xml=xml), "LinkProvider is guarded by android.permission.INTERNET")

    def test_driver_of_the_tests_is_only_in_dev(self):
        driver = (
            '<provider android:name="dev.nalinor.lockem.dev.DriverProvider"'
            ' android:exported="true" android:permission="android.permission.DUMP" />'
        )
        self.assertEqual(self.check(xml=manifest(extra=driver)), [])
        found = self.check(build="release", xml=manifest(application="", extra=driver))
        self.assertOneProblem(found, "DriverProvider")

    def test_needs_the_daemon(self):
        native = {path.replace("lockemd", "other"): data for path, data in libs().items()}
        found = self.check(native=native)
        self.assertEqual(found, ["no daemon for arm64-v8a", "no daemon for x86_64"])

    def test_daemon_must_be_a_position_independent_program(self):
        for wrong, word in (
            ({"kind": 2}, "is not a program"),
            ({"loader": None}, "is not a program"),
            ({"pie": False}, "is a library, not a program"),
            ({"loader": "/data/local/tmp/linker"}, "wants the loader /data/local/tmp/linker"),
            ({"needed": ("libc.so", "libevil.so")}, "needs ['libevil.so']"),
        ):
            with self.subTest(wrong):
                native = libs() | {"lib/x86_64/liblockemd.so": elf(0x4000, MACHINES["x86_64"], **wrong)}
                self.assertOneProblem(self.check(native=native), f"the daemon for x86_64 {word}")

    def test_dev_must_be_signed_with_the_committed_key(self):
        self.assertOneProblem(self.check(certificates=signed(OTHER_CERTIFICATE)), OTHER_CERTIFICATE)

    def test_dev_must_be_signed(self):
        found = check_apk.problems("github", "dev", manifest(), badging(), libs(), None)
        self.assertOneProblem(found, "dev certificate")

    def test_dev_must_have_no_second_signer(self):
        certificates = signed(check_apk.DEV_CERTIFICATE, OTHER_CERTIFICATE)
        self.assertOneProblem(self.check(certificates=certificates), "dev certificate")

    def test_release_must_be_unsigned_until_there_is_a_release_key(self):
        xml = manifest(application="")
        for certificates in (signed(check_apk.DEV_CERTIFICATE), signed(OTHER_CERTIFICATE), "unknown output"):
            found = self.check(build="release", xml=xml, certificates=certificates)
            self.assertOneProblem(found, "must be unsigned")

    def test_needs_both_abis(self):
        self.assertOneProblem(self.check(native=libs(abis=("arm64-v8a",))), "x86_64")

    def test_rejects_other_abis(self):
        native = libs(abis=("arm64-v8a", "x86_64", "armeabi-v7a"))
        self.assertOneProblem(self.check(native=native), "armeabi-v7a")

    def test_rejects_a_library_built_for_the_other_abi(self):
        native = libs() | {"lib/arm64-v8a/liblockemd.so": elf(0x4000, MACHINES["x86_64"])}
        self.assertOneProblem(self.check(native=native), "arm64-v8a")

    def test_needs_16_kb_segments(self):
        found = self.check(native=libs(align=0x1000))
        self.assertEqual(len(found), 2, found)
        self.assertIn("16 KB", found[0])


class SignatureTest(unittest.TestCase):
    """Real ZIP files, so that a failing tool is never mistaken for a missing signature."""

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.apk = Path(directory.name) / "app.apk"

    def write(self, *names):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for name in names:
                archive.writestr(name, "x")

    def add_signing_block(self):
        data = self.apk.read_bytes()
        end = data.rindex(b"PK\x05\x06")
        start = struct.unpack_from("<I", data, end + 16)[0]
        block = b"\0" * 16 + b"APK Sig Block 42"
        tail = bytearray(data[start:])
        struct.pack_into("<I", tail, end - start + 16, start + len(block))
        self.apk.write_bytes(data[:start] + block + tail)

    def test_an_unsigned_apk_needs_no_tool(self):
        self.write("classes.dex")
        self.assertIsNone(check_apk._certificates("/bin/false", str(self.apk)))

    def test_a_tool_failure_on_a_signed_apk_is_an_error(self):
        self.write("classes.dex")
        self.add_signing_block()
        with self.assertRaises(subprocess.CalledProcessError):
            check_apk._certificates("/bin/false", str(self.apk))

    def test_an_old_style_signature_counts(self):
        self.write("classes.dex", "META-INF/CERT.RSA")
        with self.assertRaises(subprocess.CalledProcessError):
            check_apk._certificates("/bin/false", str(self.apk))


if __name__ == "__main__":
    unittest.main()
