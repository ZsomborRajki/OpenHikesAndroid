#!/usr/bin/env python3
"""Checks the phone's and watch's release bundles for what Google Play would refuse, before upload.

    check_bundles.py --bundletool <jar> --versions build/release/versions.json \
        [--signer-sha256 AB:CD:...] [--map-key <placeholder> ...]

For each bundle (app/ and wear/build/outputs/bundle/release/) it checks:

- bundletool's own validation of the bundle;
- the manifest: package app.openhikes, the version name and code build-logic's ReleaseVersions
  gave this run (build/release/versions.json), a target SDK Play still accepts for the form factor
  (https://developer.android.com/google/play/requirements/target-sdk), not debuggable, not
  test-only, and the watch's Wear OS declarations
  (https://developer.android.com/training/wearables/packaging);
- network trust: the manifest names no network security config and allows no cleartext traffic,
  and nothing in the bundle carries the release journey's test anchor or its config, which only the
  phone's benchmarkRelease build trusts (build-logic's ReleaseJourneyConventionPlugin);
- the upload signature: jarsigner verifies every entry, both bundles carry the same signer, and,
  given --signer-sha256, that it is the upload key Play knows;
- the R8 mapping: the bundle carries it for Play, and it matches the mapping.txt uploaded beside it;
- 16 KB page-size alignment (for any bundle carrying native libraries; native-free bundles are
  explicitly skipped): AAB `BundleConfig` alignment (`PAGE_ALIGNMENT_16K`), 64-bit ELF `PT_LOAD`
  segment alignment (`>= 2**14`, pointing to the exact ABI and library on regression), and
  `zipalign -c -P 16 -v 4` on locally generated installable APK splits (including `arm64-v8a`),
  kept in a private temporary directory;
- given --map-key (the dry run's placeholder map keys, never a real key: a real one would reach this
  step only to be searched for), that the phone's code carries each and the watch's none, as
  AGENTS.md's rule on the map keys says.

It also lists the declared permissions that need a declaration in Play Console's App content
before a release is reviewed (issue #301 tracks them). Those are reported, not failed.

Prints a summary (to $GITHUB_STEP_SUMMARY on GitHub Actions) and exits non-zero on any failure.
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ElementTree
import zipfile
from pathlib import Path

PACKAGE = "app.openhikes"
ANDROID = "{http://schemas.android.com/apk/res/android}"
MAPPING_IN_BUNDLE = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"

# 16 KB page-size alignment constants (https://developer.android.com/guide/practices/page-sizes#elf-alignment)
MIN_PAGE_ALIGNMENT = 1 << 14  # 16384 bytes (2**14)
SIXTY_FOUR_BIT_ABIS = frozenset({"arm64-v8a", "x86_64", "riscv64"})
# The phone draws its map with native code, and testers' phones are arm64: its bundle must carry them.
REQUIRED_NATIVE_ABIS = {"phone": ("arm64-v8a",)}
ELF_MAGIC = b"\x7fELF"
ELFCLASS64 = 2
ELFDATA2LSB = 1
ELFDATA2MSB = 2
PT_LOAD = 1

# Google Play's target API level floor for new apps and updates from August 31, 2026: Android 16
# for phones, Android 15 for Wear OS. Raise these when Play raises its floor.
MIN_TARGET_SDK = {"phone": 36, "watch": 35}

# What the release journey's test anchor and network security config carry, in the build that trusts
# them (benchmarkRelease): the anchor's subject and both resources' names. A shipping bundle holds none.
RELEASE_JOURNEY_MARKERS = (b"OpenHikes release journey test anchor", b"release_journey")

# Declared permissions that Play Console asks about under Policy > App content before it reviews a
# release. The Health apps declaration itself is asked of every app, whatever it declares.
DECLARATIONS = {
    "android.permission.ACCESS_BACKGROUND_LOCATION": "Location permissions: background location",
    "android.permission.ACTIVITY_RECOGNITION": "Health apps and Data safety: physical activity",
    "android.permission.READ_MEDIA_IMAGES": "Photo and video permissions",
    "android.permission.READ_MEDIA_VIDEO": "Photo and video permissions",
    "android.permission.ACCESS_MEDIA_LOCATION": "Photo and video permissions (photo locations)",
    "android.permission.USE_EXACT_ALARM": "Exact alarm permission",
    "android.permission.USE_FULL_SCREEN_INTENT": "Full-screen intent permission",
    "android.permission.MANAGE_EXTERNAL_STORAGE": "All files access permission",
    "android.permission.QUERY_ALL_PACKAGES": "All apps (package visibility) permission",
    "android.permission.REQUEST_INSTALL_PACKAGES": "Request install packages permission",
    "android.permission.READ_SMS": "SMS and Call Log permissions",
    "android.permission.READ_CALL_LOG": "SMS and Call Log permissions",
}
DECLARATION_PREFIXES = {
    "android.permission.FOREGROUND_SERVICE_": "Foreground service permissions",
    "android.permission.health.": "Health apps: Health Connect permissions",
}


class Report:
    def __init__(self):
        self.failures = []
        self.lines = []

    def check(self, condition, label, problem):
        if condition:
            self.lines.append(f"- {label}")
        else:
            self.failures.append(f"{label}: {problem}")
            self.lines.append(f"- **Failed:** {label}: {problem}")
            print(f"::error::{label}: {problem}")
        return condition


def run(command):
    return subprocess.run(command, capture_output=True, text=True, check=False)


def manifest(bundletool, bundle):
    result = run(["java", "-jar", bundletool, "dump", "manifest", "--bundle", str(bundle)])
    if result.returncode != 0:
        raise SystemExit(f"::error::bundletool could not read the manifest of {bundle}:\n{result.stderr}")
    return ElementTree.fromstring(result.stdout)


def signer_sha256(bundle):
    result = run(["keytool", "-printcert", "-jarfile", str(bundle)])
    fingerprints = [
        line.split(":", 1)[1].strip()
        for line in result.stdout.splitlines()
        if line.strip().startswith("SHA256:")
    ]
    return fingerprints


def declared_permissions(root):
    return sorted(
        element.get(f"{ANDROID}name", "")
        for element in root
        if element.tag in ("uses-permission", "uses-permission-sdk-23")
    )


def declarations_needed(permissions):
    needed = {}
    for permission in permissions:
        declaration = DECLARATIONS.get(permission)
        if declaration is None:
            declaration = next(
                (name for prefix, name in DECLARATION_PREFIXES.items() if permission.startswith(prefix)),
                None,
            )
        if declaration is not None:
            needed.setdefault(declaration, []).append(permission)
    return needed


def check_network_trust(report, bundle, application_attributes):
    """Android's own certificate authorities only, over TLS only, and nothing of the release journey's."""
    config = application_attributes.get(f"{ANDROID}networkSecurityConfig")
    report.check(config is None, "names no network security config", f"names {config}")
    report.check(
        application_attributes.get(f"{ANDROID}usesCleartextTraffic", "false") == "false",
        "allows no cleartext traffic",
        "android:usesCleartextTraffic is true",
    )
    with zipfile.ZipFile(bundle) as archive:
        carrying = sorted(
            name
            for name in archive.namelist()
            if not name.startswith("BUNDLE-METADATA/")
            and any(marker in name.encode() or marker in archive.read(name) for marker in RELEASE_JOURNEY_MARKERS)
        )
    report.check(
        not carrying,
        "carries nothing of the release journey's test trust",
        f"found in {', '.join(carrying)}: only benchmarkRelease may trust the journey's anchor",
    )


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def dex_strings_holding(archive, markers):
    """The markers found in the bundle's code: an ASCII string constant sits in a dex file as is."""
    found = set()
    for name in archive.namelist():
        if name.endswith(".dex"):
            code = archive.read(name)
            found.update(marker for marker in markers if marker.encode() in code)
    return found


def check_map_keys(report, archive, form_factor, map_keys):
    """The phone's code carries every map key it was built with, and the watch's none."""
    if not map_keys:
        return
    found = dex_strings_holding(archive, map_keys)
    if form_factor == "phone":
        report.check(
            found == set(map_keys),
            f"its code carries the {len(set(map_keys))} map keys it was built with",
            f"{len(set(map_keys) - found)} of them missing: the Play bundle would sell maps it cannot draw",
        )
    else:
        report.check(not found, "its code carries no map key", f"{len(found)} found: only the phone's may")


def native_libraries_in_bundle(archive):
    """Returns a sorted list of (abi, library_name, archive_member) for every .so in the AAB."""
    libraries = []
    for name in archive.namelist():
        parts = name.split("/")
        if len(parts) >= 4 and parts[1] == "lib" and parts[-1].endswith(".so"):
            libraries.append((parts[2], parts[-1], name))
    return sorted(libraries)


def elf64_load_alignments(data):
    """Returns p_align for every PT_LOAD segment in an ELF64 shared library, or raises ValueError."""
    if len(data) < 64 or data[:4] != ELF_MAGIC:
        raise ValueError("not an ELF binary")
    ei_class = data[4]
    if ei_class != ELFCLASS64:
        raise ValueError(f"expected 64-bit ELF (class 2), got class {ei_class}")
    ei_data = data[5]
    if ei_data == ELFDATA2LSB:
        endian = "<"
    elif ei_data == ELFDATA2MSB:
        endian = ">"
    else:
        raise ValueError(f"unknown ELF endianness {ei_data}")

    (e_phoff,) = struct.unpack_from(f"{endian}Q", data, 32)
    e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 54)
    if e_phentsize < 56 or e_phoff + e_phentsize * e_phnum > len(data):
        raise ValueError("truncated ELF64 program header table")

    alignments = []
    for index in range(e_phnum):
        offset = e_phoff + index * e_phentsize
        (p_type,) = struct.unpack_from(f"{endian}I", data, offset)
        if p_type == PT_LOAD:
            (p_align,) = struct.unpack_from(f"{endian}Q", data, offset + 48)
            alignments.append(p_align)
    if not alignments:
        raise ValueError("ELF64 has no PT_LOAD segments")
    return alignments


def check_aab_alignment_config(report, config):
    """Checks BundleConfig.pb requests uncompressed 16 KB-aligned native libraries."""
    uncompress = config.get("optimizations", {}).get("uncompressNativeLibraries", {})
    enabled = uncompress.get("enabled", False)
    alignment = uncompress.get("alignment", "PAGE_ALIGNMENT_UNSPECIFIED")
    report.check(
        enabled is True and alignment == "PAGE_ALIGNMENT_16K",
        "AAB alignment config is PAGE_ALIGNMENT_16K (uncompressed native libraries)",
        f"uncompressNativeLibraries has enabled={enabled!r}, alignment={alignment!r}",
    )


def check_elf_alignment_in_bundle(report, archive, libraries):
    """Checks every 64-bit .so in the AAB has PT_LOAD segments aligned to at least 2**14 (16 KB)."""
    by_abi = {}
    problems = []
    for abi, lib_name, member in libraries:
        if abi not in SIXTY_FOUR_BIT_ABIS:
            continue
        by_abi.setdefault(abi, []).append(lib_name)
        try:
            alignments = elf64_load_alignments(archive.read(member))
        except ValueError as error:
            problems.append(f"{abi}/{lib_name}: {error}")
            continue
        for seg_index, align in enumerate(alignments):
            is_power_of_two = align > 0 and (align & (align - 1)) == 0
            if align < MIN_PAGE_ALIGNMENT or not is_power_of_two:
                problems.append(
                    f"{abi}/{lib_name}: PT_LOAD[{seg_index}] p_align={align} (needs power of 2 >= {MIN_PAGE_ALIGNMENT})"
                )

    if not by_abi:
        report.lines.append("- 64-bit ELF alignment: skipped (no 64-bit ABIs in bundle)")
        return []

    abi_summary = ", ".join(f"{abi}: {len(libs)} lib(s)" for abi, libs in sorted(by_abi.items()))
    report.check(
        not problems,
        f"64-bit ELF PT_LOAD alignment >= 16 KB ({abi_summary})",
        "; ".join(problems),
    )
    return sorted(by_abi.keys())


def find_zipalign(explicit_path=None):
    """Locates zipalign from an explicit path, PATH, or the newest Android SDK build-tools."""
    if explicit_path:
        return str(explicit_path)
    candidates = []
    for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk_root = os.environ.get(env_var)
        if not sdk_root:
            continue
        build_tools = Path(sdk_root) / "build-tools"
        if not build_tools.is_dir():
            continue
        for version_dir in build_tools.iterdir():
            binary = version_dir / "zipalign"
            if binary.is_file() and os.access(binary, os.X_OK):
                version_key = tuple(int(part) for part in re.findall(r"\d+", version_dir.name))
                candidates.append((version_key, str(binary)))
    if candidates:
        candidates.sort(key=lambda item: item[0], reverse=True)
        return candidates[0][1]
    return shutil.which("zipalign")


def apk_native_libraries(apk_path):
    """Returns {abi: {library_name}} for every lib/<abi>/*.so entry inside a generated APK."""
    found = {}
    with zipfile.ZipFile(apk_path) as apk:
        for name in apk.namelist():
            parts = name.split("/")
            if len(parts) == 3 and parts[0] == "lib" and parts[2].endswith(".so"):
                found.setdefault(parts[1], set()).add(parts[2])
    return found


def check_apk_splits_zipalign(report, bundletool, bundle, expected_libraries, zipalign_bin=None):
    """Generates local installable APK splits in a private temp dir, checks they carry every 64-bit
    library of [expected_libraries] ({abi: {library_name}}), and runs zipalign -c -P 16 -v 4 on them."""
    zipalign = find_zipalign(zipalign_bin)
    if not report.check(zipalign is not None, "zipalign available for 16 KB APK split check", "zipalign not found"):
        return
    abis = sorted(expected_libraries)

    with tempfile.TemporaryDirectory(prefix="openhikes-16kb-splits-") as tmp_dir:
        apks_archive = Path(tmp_dir) / "splits.apks"
        build = run(
            [
                "java",
                "-jar",
                str(bundletool),
                "build-apks",
                "--bundle",
                str(bundle),
                "--output",
                str(apks_archive),
                "--mode=default",
            ]
        )
        if not report.check(
            build.returncode == 0 and apks_archive.is_file(),
            "bundletool builds local installable APK splits",
            (build.stderr or build.stdout).strip()[-500:] or "bundletool build-apks failed",
        ):
            return

        apk_paths = []
        with zipfile.ZipFile(apks_archive) as apks_zip:
            for member in sorted(apks_zip.namelist()):
                if member.endswith(".apk"):
                    target = Path(tmp_dir) / Path(member).name
                    target.write_bytes(apks_zip.read(member))
                    apk_paths.append(target)

        # The APKs' own entries, not their file names, show which ABI's libraries a tester receives.
        in_apks = {}
        unreadable = []
        for apk_path in apk_paths:
            try:
                for abi, names in apk_native_libraries(apk_path).items():
                    in_apks.setdefault(abi, set()).update(names)
            except zipfile.BadZipFile:
                unreadable.append(apk_path.name)
        missing = [
            f"{abi}: {', '.join(sorted(libs - in_apks.get(abi, set())))}"
            for abi, libs in sorted(expected_libraries.items())
            if libs - in_apks.get(abi, set())
        ]
        problems = [f"unreadable APK(s): {', '.join(unreadable)}"] if unreadable else []
        if missing:
            problems.append("APK splits lack the bundle's libraries for " + "; ".join(missing))
        report.check(
            bool(apk_paths) and not problems,
            f"generated {len(apk_paths)} installable APK split(s) carrying the bundle's libraries for {', '.join(abis)}",
            "; ".join(problems) or "no APKs",
        )

        failed_splits = []
        for apk_path in apk_paths:
            result = run([zipalign, "-c", "-P", "16", "-v", "4", str(apk_path)])
            if result.returncode != 0:
                bad_lines = [
                    line.strip()
                    for line in (result.stdout + "\n" + result.stderr).splitlines()
                    if "BAD" in line or "FAILED" in line
                ]
                detail = "; ".join(bad_lines[:3]) or f"exit {result.returncode}"
                failed_splits.append(f"{apk_path.name} ({detail})")

        report.check(
            not failed_splits,
            f"zipalign -c -P 16 -v 4 passes on all {len(apk_paths)} APK split(s)",
            "; ".join(failed_splits),
        )


def check_16kb_page_alignment(report, bundletool, bundle, archive, zipalign_bin=None, required_abis=()):
    """Verifies 16 KB page-size alignment for bundles with native code; explicitly skips native-free
    ones unless [required_abis] says the bundle must carry libraries for those ABIs."""
    libraries = native_libraries_in_bundle(archive)
    if not libraries:
        if required_abis:
            report.check(
                False,
                "16 KB page alignment",
                f"bundle carries no native libraries, but it must ship {', '.join(required_abis)}",
            )
        else:
            report.lines.append("- 16 KB page alignment: skipped (bundle carries no native libraries)")
        return

    config_result = run(["java", "-jar", str(bundletool), "dump", "config", "--bundle", str(bundle)])
    if report.check(
        config_result.returncode == 0,
        "bundletool reads BundleConfig",
        (config_result.stderr or config_result.stdout).strip()[-500:] or "bundletool dump config failed",
    ):
        check_aab_alignment_config(report, json.loads(config_result.stdout))

    checked_abis = check_elf_alignment_in_bundle(report, archive, libraries)
    missing_required = [abi for abi in required_abis if abi not in checked_abis]
    if required_abis:
        report.check(
            not missing_required,
            f"carries native libraries for {', '.join(required_abis)}",
            f"no native libraries for {', '.join(missing_required)}: testers' phones would get none",
        )
    if checked_abis:
        expected = {}
        for abi, lib_name, _ in libraries:
            if abi in checked_abis:
                expected.setdefault(abi, set()).add(lib_name)
        check_apk_splits_zipalign(report, bundletool, bundle, expected, zipalign_bin=zipalign_bin)


def check_bundle(report, bundletool, form_factor, bundle, mapping, expected, map_keys=(), zipalign_bin=None):
    report.lines += ["", f"### The {form_factor}'s bundle (`{bundle}`)", ""]
    if not report.check(bundle.is_file(), "bundle built", "no file"):
        return None, []

    validation = run(["java", "-jar", bundletool, "validate", "--bundle", str(bundle)])
    if not report.check(validation.returncode == 0, "bundletool validates it", "see the log"):
        print(validation.stdout[-4000:], validation.stderr[-4000:], sep="\n")

    root = manifest(bundletool, bundle)
    code = root.get(f"{ANDROID}versionCode")
    name = root.get(f"{ANDROID}versionName")
    report.check(root.get("package") == PACKAGE, f"package {PACKAGE}", f"is {root.get('package')}")
    report.check(
        code == str(expected["code"]),
        f"version code {expected['code']}",
        f"is {code}",
    )
    report.check(name == expected["name"], f"version name {expected['name']}", f"is {name}")

    uses_sdk = root.find("uses-sdk")
    target = int(uses_sdk.get(f"{ANDROID}targetSdkVersion", "0")) if uses_sdk is not None else 0
    floor = MIN_TARGET_SDK[form_factor]
    report.check(target >= floor, f"target SDK {target} (Play's floor {floor})", f"is below {floor}")

    application = root.find("application")
    attributes = application.attrib if application is not None else {}
    report.check(
        attributes.get(f"{ANDROID}debuggable", "false") == "false",
        "not debuggable",
        "android:debuggable is true",
    )
    report.check(
        attributes.get(f"{ANDROID}testOnly", "false") == "false",
        "not test-only",
        "android:testOnly is true",
    )
    check_network_trust(report, bundle, attributes)

    watch_features = [
        element
        for element in root.findall("uses-feature")
        if element.get(f"{ANDROID}name") == "android.hardware.type.watch"
    ]
    if form_factor == "watch":
        report.check(
            len(watch_features) == 1 and watch_features[0].get(f"{ANDROID}required", "true") == "true",
            "declares android.hardware.type.watch, required",
            "Play would not take it for a Wear OS app",
        )
        standalone = [
            element
            for element in (application.findall("meta-data") if application is not None else [])
            if element.get(f"{ANDROID}name") == "com.google.android.wearable.standalone"
        ]
        report.check(len(standalone) == 1, "says whether it is standalone", "no com.google.android.wearable.standalone")
    else:
        report.check(not watch_features, "declares no watch feature", "a phone app must not")

    with zipfile.ZipFile(bundle) as archive:
        names = set(archive.namelist())
        report.check(MAPPING_IN_BUNDLE in names, "carries its R8 mapping for Play", f"no {MAPPING_IN_BUNDLE}")
        if MAPPING_IN_BUNDLE in names and mapping.is_file():
            inside = hashlib.sha256(archive.read(MAPPING_IN_BUNDLE)).hexdigest()
            report.check(inside == sha256_of(mapping), f"`{mapping}` is the bundle's own mapping", "they differ")
        else:
            report.check(mapping.is_file(), f"`{mapping}` exists", "no file")
        check_map_keys(report, archive, form_factor, map_keys)
        check_16kb_page_alignment(
            report,
            bundletool,
            bundle,
            archive,
            zipalign_bin=zipalign_bin,
            required_abis=REQUIRED_NATIVE_ABIS.get(form_factor, ()),
        )

    verification = run(["jarsigner", "-verify", str(bundle)])
    output = verification.stdout + verification.stderr
    report.check(
        verification.returncode == 0 and "jar verified." in output and "unsigned entries" not in output,
        "signed, every entry verified by jarsigner",
        "jarsigner says: " + ("jar is unsigned" if "jar is unsigned" in output else "see the log"),
    )
    signers = signer_sha256(bundle)
    report.check(len(signers) == 1, "one signer", f"{len(signers)} signers")
    return (signers[0] if len(signers) == 1 else None), declared_permissions(root)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--bundletool", required=True)
    parser.add_argument("--versions", required=True, type=Path)
    parser.add_argument("--signer-sha256", default="")
    parser.add_argument("--zipalign", default=None, help="path to zipalign (default: auto-discover from SDK/PATH)")
    parser.add_argument("--map-key", action="append", default=[], help="a placeholder map key the phone's build was given")
    parser.add_argument("--phone-bundle", type=Path, default=Path("app/build/outputs/bundle/release/app-release.aab"))
    parser.add_argument("--phone-mapping", type=Path, default=Path("app/build/outputs/mapping/release/mapping.txt"))
    parser.add_argument("--watch-bundle", type=Path, default=Path("wear/build/outputs/bundle/release/wear-release.aab"))
    parser.add_argument("--watch-mapping", type=Path, default=Path("wear/build/outputs/mapping/release/mapping.txt"))
    arguments = parser.parse_args()

    versions = json.loads(arguments.versions.read_text())
    report = Report()
    report.lines += [f"## Release bundles: {versions['versionName']}"]
    phone_signer, phone_permissions = check_bundle(
        report,
        arguments.bundletool,
        "phone",
        arguments.phone_bundle,
        arguments.phone_mapping,
        {"name": versions["versionName"], "code": versions["phoneVersionCode"]},
        arguments.map_key,
        zipalign_bin=arguments.zipalign,
    )
    watch_signer, watch_permissions = check_bundle(
        report,
        arguments.bundletool,
        "watch",
        arguments.watch_bundle,
        arguments.watch_mapping,
        {"name": versions["versionName"], "code": versions["watchVersionCode"]},
        arguments.map_key,
        zipalign_bin=arguments.zipalign,
    )

    report.lines += ["", "### Both", ""]
    report.check(
        versions["phoneVersionCode"] != versions["watchVersionCode"],
        "the two version codes differ",
        "Play refuses a second artifact with one code",
    )
    report.check(
        phone_signer is not None and phone_signer == watch_signer,
        f"one upload key signs both (`{phone_signer}`)",
        f"the phone's is {phone_signer}, the watch's {watch_signer}",
    )
    expected_signer = arguments.signer_sha256.strip().upper()
    if expected_signer:
        report.check(
            phone_signer == expected_signer,
            "it is the expected upload key",
            f"expected {expected_signer}",
        )

    needed = {}
    for form_factor, permissions in (("phone", phone_permissions), ("watch", watch_permissions)):
        for declaration, names in declarations_needed(permissions).items():
            for permission in names:
                needed.setdefault(declaration, set()).add(f"{permission} ({form_factor})")
    report.lines += ["", "### Play Console declarations these permissions need (issue #301)", ""]
    if needed:
        report.lines += ["| Declaration | Permissions |", "|---|---|"]
        for declaration in sorted(needed):
            report.lines.append(f"| {declaration} | {', '.join(sorted(needed[declaration]))} |")
            print(f"::notice::Declare in Play Console, App content: {declaration} ({', '.join(sorted(needed[declaration]))})")
    else:
        report.lines.append("None.")

    summary = "\n".join(report.lines) + "\n"
    print(summary)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write(summary)
    if report.failures:
        print(f"{len(report.failures)} check(s) failed.", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
