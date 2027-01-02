"""Checks what a built APK really declares and ships.

Usage: check_apk.py FLAVOR BUILD APK, with ANDROID_HOME set.
"""

import os
import re
import struct
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID = "{http://schemas.android.com/apk/res/android}"
MAIN_ACTIVITY = "dev.nalinor.lockem.MainActivity"
PACKAGES = {"github": "com.quickgestures", "play": "dev.nalinor.lockem"}
ANDROID_NAMES = {"github": "Quick Gestures", "play": "Lockem"}
LAUNCHER_NAME = "Lockem"
# SHA-256 of the certificate in app/dev-debug.p12. That key is public on purpose, so that a new dev
# build installs over the previous one. It may sign only testOnly dev builds, never a release.
DEV_CERTIFICATE = "d84743d5b7ed211f97dbea6cc520bf80342014ce2b971ea2eb8546e804dad576"
# Each ABI with the machine number in the header of its ELF files.
ABIS = {"arm64-v8a": 183, "x86_64": 62}
# A hidden app looks uninstalled to those who may not see every app.
PERMISSIONS = {
    "android.permission.QUERY_ALL_PACKAGES",
    # Wireless debugging of the phone itself, its code in a notification, and the start after a reboot.
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.INTERNET",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.WRITE_SECURE_SETTINGS",
}
# The daemon is a program under the name of a library: Android unpacks nothing else.
DAEMON = "liblockemd.so"
LOADER = "/system/bin/linker64"
# It runs as root or ADB, so it loads nothing but Android's own libraries.
SYSTEM_LIBRARIES = {"libc.so", "libdl.so", "libm.so"}
# Every component another app or the shell can reach, with the permission that guards it.
EXPORTED = {
    ("activity", MAIN_ACTIVITY): None,
    # From androidx: lets Android's tools install the compiled-code profile.
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver"): "android.permission.DUMP",
    # The daemon's way in. Only ADB and root have this permission.
    ("provider", "dev.nalinor.lockem.daemon.LinkProvider"): "android.permission.INTERACT_ACROSS_USERS_FULL",
}
# Lets the end-to-end tests drive the daemon until the app does it itself. Never in a release.
EXPORTED_IN_DEV = {("provider", "dev.nalinor.lockem.dev.DriverProvider"): "android.permission.DUMP"}
PAGE = 16 * 1024


def _manifest_problems(flavor, build, manifest_xml):
    root = ET.fromstring(manifest_xml)
    package = PACKAGES[flavor]
    found = []
    if root.get("package") != package:
        found.append(f"package is {root.get('package')}, expected {package}")
    application = root.find("application")
    for flag in ("testOnly", "debuggable"):
        value = application.get(ANDROID + flag) == "true"
        if value != (build == "dev"):
            found.append(f"a {build} build has {flag}={str(value).lower()}")
    # androidx declares this one for itself.
    own = f"{root.get('package')}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    # Any form counts: uses-permission-sdk-23 and the like grant the same access.
    for tag in sorted({node.tag for node in root if node.tag.startswith(("uses-permission", "permission"))}):
        names = {node.get(ANDROID + "name") for node in root.findall(tag)}
        found += [f"unexpected {tag}: {name}" for name in sorted(names - {own} - (PERMISSIONS if tag == "uses-permission" else set()))]
    exported = {
        (node.tag, node.get(ANDROID + "name")): node.get(ANDROID + "permission")
        for node in application
        if node.get(ANDROID + "exported") == "true"
    }
    expected = EXPORTED | (EXPORTED_IN_DEV if build == "dev" else {})
    for component, permission in exported.items():
        if component not in expected:
            found.append(f"unexpected exported {component[0]}: {component[1]}")
        elif permission != expected[component]:
            found.append(f"{component[1]} is guarded by {permission}, expected {expected[component]}")
    return found


def _label_problems(flavor, badging):
    found = []
    names = set(re.findall(r"^application-label(?:-[\w-]+)?:'(.*)'$", badging, re.MULTILINE))
    if names != {ANDROID_NAMES[flavor]}:
        found.append(f"Android name is {sorted(names)}, expected {ANDROID_NAMES[flavor]}")
    launchers = re.findall(r"^launchable-activity: name='([^']*)'\s+label='([^']*)'", badging, re.MULTILINE)
    if launchers != [(MAIN_ACTIVITY, LAUNCHER_NAME)]:
        found.append(f"launcher entries are {launchers}, expected {MAIN_ACTIVITY} named {LAUNCHER_NAME}")
    return found


def _segments(data):
    """(type, place in the file, address, size in the file) of each segment."""
    (offset,) = struct.unpack_from("<Q", data, 32)
    size, count = struct.unpack_from("<HH", data, 54)
    for start in range(offset, offset + size * count, size):
        kind, _, place, address, _, length = struct.unpack_from("<IIQQQQ", data, start)
        yield kind, place, address, length


def _text(data, start):
    return data[start : data.index(b"\0", start)].decode("ascii", "replace")


def _program_problem(data):
    """Position-independent, as Android demands, for the system's loader, and with only its own libraries."""
    if data[:6] != b"\x7fELF\x02\x01":
        return "is not a program"
    segments = list(_segments(data))
    loaders = [_text(data, place) for kind, place, _, _ in segments if kind == 3]  # PT_INTERP
    if struct.unpack_from("<H", data, 16)[0] != 3 or not loaders:  # ET_DYN
        return "is not a program"
    if loaders != [LOADER]:
        return f"wants the loader {loaders[0]}"
    dynamic = []
    for kind, place, _, length in segments:
        if kind == 2:  # PT_DYNAMIC
            dynamic += struct.iter_unpack("<QQ", data[place : place + length - length % 16])
    # A library has neither flag, even one with a loader.
    if not any(tag == 0x6FFFFFFB and value & 0x08000000 for tag, value in dynamic):  # DT_FLAGS_1, DF_1_PIE
        return "is a library, not a program"
    names = next((value for tag, value in dynamic if tag == 5), 0)  # DT_STRTAB
    base = next((place - at for kind, place, at, length in segments if kind == 1 and at <= names < at + length), 0)
    needed = {_text(data, base + names + value) for tag, value in dynamic if tag == 1}  # DT_NEEDED
    return f"needs {sorted(needed - SYSTEM_LIBRARIES)}" if needed - SYSTEM_LIBRARIES else None


def _load_alignments(data):
    """Alignment of each loadable segment of a 64-bit little-endian ELF file."""
    if data[:6] != b"\x7fELF\x02\x01":
        return []
    (offset,) = struct.unpack_from("<Q", data, 32)
    size, count = struct.unpack_from("<HH", data, 54)
    alignments = []
    for index in range(count):
        start = offset + index * size
        if struct.unpack_from("<I", data, start)[0] == 1:
            alignments.append(struct.unpack_from("<Q", data, start + 48)[0])
    return alignments


def _native_problems(native_libs):
    found = []
    by_abi = {}
    for path in native_libs:
        _, abi, name = path.split("/", 2)
        by_abi.setdefault(abi, set()).add(name)
    found += [f"no native libraries for {abi}" for abi in sorted(ABIS.keys() - by_abi.keys())]
    found += [f"unexpected ABI: {abi}" for abi in sorted(by_abi.keys() - ABIS.keys())]
    if ABIS.keys() <= by_abi.keys() and by_abi["arm64-v8a"] != by_abi["x86_64"]:
        found.append(f"the ABIs ship different libraries: {sorted(by_abi['arm64-v8a'] ^ by_abi['x86_64'])}")
    for abi, names in sorted(by_abi.items()):
        if DAEMON not in names:
            found.append(f"no daemon for {abi}")
        elif problem := _program_problem(native_libs[f"lib/{abi}/{DAEMON}"]):
            found.append(f"the daemon for {abi} {problem}")
    for path, data in sorted(native_libs.items()):
        alignments = _load_alignments(data)
        if not alignments or min(alignments) < PAGE:
            found.append(f"{path} is not aligned for 16 KB pages: {alignments}")
        abi = path.split("/", 2)[1]
        if alignments and abi in ABIS and struct.unpack_from("<H", data, 18)[0] != ABIS[abi]:
            found.append(f"{path} is not built for {abi}")
    return found


def _signature_problems(build, certificates):
    """certificates: what `apksigner verify --print-certs` printed, None for an unsigned APK."""
    signers = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificates or ""))
    if build == "dev":
        if signers != {DEV_CERTIFICATE}:
            return [f"signed by {sorted(signers)}, expected the dev certificate {DEV_CERTIFICATE}"]
    elif certificates is not None:
        # Step 28 of the plan adds the release key and replaces this with its certificate.
        return [f"a release must be unsigned for now, but it is signed by {sorted(signers)}"]
    return []


def problems(flavor, build, manifest_xml, badging, native_libs, certificates):
    return (
        _manifest_problems(flavor, build, manifest_xml)
        + _label_problems(flavor, badging)
        + _native_problems(native_libs)
        + _signature_problems(build, certificates)
    )


def _run(*command):
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout


def _is_signed(apk):
    """Looks for a signature in the file itself: apksigner fails the same way on a missing and a broken one."""
    with zipfile.ZipFile(apk) as archive:
        if any(re.fullmatch(r"META-INF/[^/]+\.(SF|RSA|DSA|EC)", name, re.IGNORECASE) for name in archive.namelist()):
            return True
        directory = archive.start_dir
    # Newer signatures sit right before the ZIP directory and end with this mark.
    return Path(apk).read_bytes()[:directory].endswith(b"APK Sig Block 42")


def _certificates(apksigner, apk):
    return _run(apksigner, "verify", "--print-certs", apk) if _is_signed(apk) else None


def main(flavor, build, apk):
    sdk = Path(os.environ["ANDROID_HOME"])
    tools = max((sdk / "build-tools").iterdir(), key=lambda d: [int(n) for n in re.findall(r"\d+", d.name)])
    manifest_xml = _run(str(sdk / "cmdline-tools/latest/bin/apkanalyzer"), "manifest", "print", apk)
    badging = _run(str(tools / "aapt2"), "dump", "badging", apk)
    with zipfile.ZipFile(apk) as archive:
        native_libs = {n: archive.read(n) for n in archive.namelist() if n.startswith("lib/")}
    certificates = _certificates(str(tools / "apksigner"), apk)
    found = problems(flavor, build, manifest_xml, badging, native_libs, certificates)
    # Libraries stored inside the APK must also start on a 16 KB boundary.
    if subprocess.run([str(tools / "zipalign"), "-c", "-P", "16", "4", apk]).returncode != 0:
        found.append("zipalign: libraries are not aligned to 16 KB inside the APK")
    for problem in found:
        print(f"::error::{flavor} {build}: {problem}")
    print(f"{flavor} {build}: {len(found)} problem(s), {len(native_libs)} native libraries")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
