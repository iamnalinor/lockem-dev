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
ABIS = {"arm64-v8a", "x86_64"}
# Every component another app or the shell can reach, with the permission that guards it.
EXPORTED = {
    ("activity", MAIN_ACTIVITY): None,
    # From androidx: lets Android's tools install the compiled-code profile.
    ("receiver", "androidx.profileinstaller.ProfileInstallReceiver"): "android.permission.DUMP",
}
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
    for tag in ("uses-permission", "permission"):
        names = {node.get(ANDROID + "name") for node in root.findall(tag)}
        found += [f"unexpected {tag}: {name}" for name in sorted(names - {own})]
    exported = {
        (node.tag, node.get(ANDROID + "name")): node.get(ANDROID + "permission")
        for node in application
        if node.get(ANDROID + "exported") == "true"
    }
    for component, permission in exported.items():
        if component not in EXPORTED:
            found.append(f"unexpected exported {component[0]}: {component[1]}")
        elif permission != EXPORTED[component]:
            found.append(f"{component[1]} is guarded by {permission}, expected {EXPORTED[component]}")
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
    found += [f"no native libraries for {abi}" for abi in sorted(ABIS - by_abi.keys())]
    found += [f"unexpected ABI: {abi}" for abi in sorted(by_abi.keys() - ABIS)]
    if ABIS <= by_abi.keys() and by_abi["arm64-v8a"] != by_abi["x86_64"]:
        found.append(f"the ABIs ship different libraries: {sorted(by_abi['arm64-v8a'] ^ by_abi['x86_64'])}")
    for path, data in sorted(native_libs.items()):
        alignments = _load_alignments(data)
        if not alignments or min(alignments) < PAGE:
            found.append(f"{path} is not aligned for 16 KB pages: {alignments}")
    return found


def _signature_problems(build, certificates):
    """certificates: what `apksigner verify --print-certs` printed, empty for an unsigned APK."""
    signers = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificates))
    if build == "dev":
        if signers != {DEV_CERTIFICATE}:
            return [f"signed by {sorted(signers)}, expected the dev certificate {DEV_CERTIFICATE}"]
    elif DEV_CERTIFICATE in signers:
        return ["a release is signed with the public dev key"]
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


def _certificates(apksigner, apk):
    # It fails on an unsigned APK, which is what a release is until there is a release key.
    result = subprocess.run([apksigner, "verify", "--print-certs", apk], capture_output=True, text=True)
    print(result.stderr, end="", file=sys.stderr)
    return result.stdout if result.returncode == 0 else ""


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
