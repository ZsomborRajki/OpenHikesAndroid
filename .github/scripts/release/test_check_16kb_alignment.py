#!/usr/bin/env python3
"""Tests check_bundles.py's 16 KB page-size alignment, ELF64 PT_LOAD, and APK split zipalign checks.

Run from the repository root with:

    python3 -m unittest discover -s .github/scripts/release -p 'test_*.py'
"""

import io
import json
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).parent))

import check_bundles  # noqa: E402


def make_elf64(load_alignments, little_endian=True):
    """Builds a minimal valid ELF64 binary with PT_LOAD program headers using the given p_align values."""
    endian = "<" if little_endian else ">"
    ei_data = check_bundles.ELFDATA2LSB if little_endian else check_bundles.ELFDATA2MSB
    e_phoff = 64
    e_phentsize = 56
    e_phnum = len(load_alignments)

    header = bytearray(64)
    header[0:4] = check_bundles.ELF_MAGIC
    header[4] = check_bundles.ELFCLASS64
    header[5] = ei_data
    header[6] = 1  # EV_CURRENT
    struct.pack_into(f"{endian}Q", header, 32, e_phoff)
    struct.pack_into(f"{endian}HH", header, 54, e_phentsize, e_phnum)

    phdrs = bytearray()
    for align in load_alignments:
        phdr = bytearray(56)
        struct.pack_into(f"{endian}I", phdr, 0, check_bundles.PT_LOAD)
        struct.pack_into(f"{endian}Q", phdr, 48, align)
        phdrs.extend(phdr)

    return bytes(header + phdrs)


def make_bundle_zip(path, entries):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("base/manifest/AndroidManifest.xml", b"\x03\x00")
        for name, content in entries.items():
            archive.writestr(name, content)
    return path


def make_apk_bytes(entries):
    """An APK as bundletool writes it: a zip whose entries are the given names."""
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as apk:
        apk.writestr("AndroidManifest.xml", b"\x03\x00")
        for name in entries:
            apk.writestr(name, b"\x7fELF")
    return buffer.getvalue()


def fake_bundletool(apks, seen_commands=None, zipalign_ok=True):
    """A run() stand-in: bundletool writes [apks] ({name: entries}), and zipalign answers [zipalign_ok]."""

    def fake_run(command):
        if seen_commands is not None:
            seen_commands.append(command)
        if "dump" in command and "config" in command:
            payload = {"optimizations": {"uncompressNativeLibraries": {"enabled": True, "alignment": "PAGE_ALIGNMENT_16K"}}}
            return subprocess.CompletedProcess(command, 0, stdout=json.dumps(payload), stderr="")
        if "build-apks" in command:
            out_index = command.index("--output") + 1
            with zipfile.ZipFile(command[out_index], "w") as archive:
                for name, entries in apks.items():
                    archive.writestr(f"splits/{name}", make_apk_bytes(entries))
            return subprocess.CompletedProcess(command, 0, stdout="", stderr="")
        if command[0] == "/fake/zipalign":
            if zipalign_ok:
                return subprocess.CompletedProcess(command, 0, stdout="Verification succesful\n", stderr="")
            return subprocess.CompletedProcess(
                command,
                1,
                stdout="    4096 lib/arm64-v8a/libmaplibre.so (BAD - 4096)\nVerification FAILED\n",
                stderr="",
            )
        raise AssertionError(f"Unexpected command: {command}")

    return fake_run


class Check16KbAlignmentTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def test_native_free_bundle_is_explicitly_skipped(self):
        bundle_path = make_bundle_zip(self.directory / "wear-release.aab", {"base/dex/classes.dex": b"dex\n039\x00"})
        report = check_bundles.Report()
        with zipfile.ZipFile(bundle_path) as archive:
            with redirect_stdout(io.StringIO()):
                check_bundles.check_16kb_page_alignment(report, "bundletool.jar", bundle_path, archive)

        self.assertEqual(report.failures, [])
        self.assertIn("- 16 KB page alignment: skipped (bundle carries no native libraries)", report.lines)

    def test_elf64_load_alignment_passes_at_16kb_and_64kb(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {
                "base/lib/arm64-v8a/libmaplibre.so": make_elf64([16384, 65536]),
                "base/lib/x86_64/libmaplibre.so": make_elf64([16384]),
            },
        )
        report = check_bundles.Report()
        with zipfile.ZipFile(bundle_path) as archive:
            libraries = check_bundles.native_libraries_in_bundle(archive)
            with redirect_stdout(io.StringIO()):
                abis = check_bundles.check_elf_alignment_in_bundle(report, archive, libraries)

        self.assertEqual(report.failures, [])
        self.assertEqual(abis, ["arm64-v8a", "x86_64"])

    def test_misaligned_elf64_points_to_exact_abi_and_library(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {
                "base/lib/arm64-v8a/libmaplibre.so": make_elf64([16384, 4096]),
                "base/lib/x86_64/libmaplibre.so": make_elf64([16384]),
            },
        )
        report = check_bundles.Report()
        with zipfile.ZipFile(bundle_path) as archive:
            libraries = check_bundles.native_libraries_in_bundle(archive)
            with redirect_stdout(io.StringIO()):
                check_bundles.check_elf_alignment_in_bundle(report, archive, libraries)

        self.assertEqual(len(report.failures), 1)
        self.assertIn("arm64-v8a/libmaplibre.so", report.failures[0])
        self.assertIn("p_align=4096", report.failures[0])

    def test_aab_config_alignment_passes_only_for_uncompressed_16k(self):
        ok_report = check_bundles.Report()
        with redirect_stdout(io.StringIO()):
            check_bundles.check_aab_alignment_config(
                ok_report,
                {"optimizations": {"uncompressNativeLibraries": {"enabled": True, "alignment": "PAGE_ALIGNMENT_16K"}}},
            )
        self.assertEqual(ok_report.failures, [])

        bad_report = check_bundles.Report()
        with redirect_stdout(io.StringIO()):
            check_bundles.check_aab_alignment_config(
                bad_report,
                {"optimizations": {"uncompressNativeLibraries": {"enabled": True, "alignment": "PAGE_ALIGNMENT_4K"}}},
            )
        self.assertEqual(len(bad_report.failures), 1)
        self.assertIn("PAGE_ALIGNMENT_4K", bad_report.failures[0])

    def test_apk_splits_are_zipaligned_with_page_size_16_and_never_the_aab(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {
                "base/lib/arm64-v8a/libmaplibre.so": make_elf64([16384]),
                "base/lib/x86_64/libmaplibre.so": make_elf64([16384]),
            },
        )
        seen_commands = []
        fake_run = fake_bundletool(
            {
                "base-master.apk": [],
                "base-arm64_v8a.apk": ["lib/arm64-v8a/libmaplibre.so"],
                "base-x86_64.apk": ["lib/x86_64/libmaplibre.so"],
            },
            seen_commands,
        )

        report = check_bundles.Report()
        with mock.patch.object(check_bundles, "run", side_effect=fake_run):
            with zipfile.ZipFile(bundle_path) as archive:
                with redirect_stdout(io.StringIO()):
                    check_bundles.check_16kb_page_alignment(
                        report,
                        "bundletool.jar",
                        bundle_path,
                        archive,
                        zipalign_bin="/fake/zipalign",
                        required_abis=("arm64-v8a",),
                    )

        self.assertEqual(report.failures, [])
        zipalign_calls = [cmd for cmd in seen_commands if cmd[0] == "/fake/zipalign"]
        self.assertEqual(len(zipalign_calls), 3)
        for cmd in zipalign_calls:
            self.assertEqual(cmd[:6], ["/fake/zipalign", "-c", "-P", "16", "-v", "4"])
            self.assertTrue(cmd[6].endswith(".apk"))
            self.assertFalse(cmd[6].endswith(".aab"))

    def test_phone_bundle_without_arm64_libraries_fails_even_when_aligned(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {"base/lib/x86_64/libmaplibre.so": make_elf64([16384])},
        )
        fake_run = fake_bundletool({"base-x86_64.apk": ["lib/x86_64/libmaplibre.so"]})

        report = check_bundles.Report()
        with mock.patch.object(check_bundles, "run", side_effect=fake_run):
            with zipfile.ZipFile(bundle_path) as archive:
                with redirect_stdout(io.StringIO()):
                    check_bundles.check_16kb_page_alignment(
                        report,
                        "bundletool.jar",
                        bundle_path,
                        archive,
                        zipalign_bin="/fake/zipalign",
                        required_abis=("arm64-v8a",),
                    )

        self.assertEqual(len(report.failures), 1)
        self.assertIn("no native libraries for arm64-v8a", report.failures[0])

    def test_phone_bundle_without_any_native_library_fails(self):
        bundle_path = make_bundle_zip(self.directory / "app-release.aab", {"base/dex/classes.dex": b"dex\n039\x00"})
        report = check_bundles.Report()
        with zipfile.ZipFile(bundle_path) as archive:
            with redirect_stdout(io.StringIO()):
                check_bundles.check_16kb_page_alignment(
                    report, "bundletool.jar", bundle_path, archive, required_abis=("arm64-v8a",)
                )

        self.assertEqual(len(report.failures), 1)
        self.assertIn("arm64-v8a", report.failures[0])

    def test_split_named_for_arm64_without_its_libraries_fails(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {"base/lib/arm64-v8a/libmaplibre.so": make_elf64([16384])},
        )
        fake_run = fake_bundletool({"base-arm64_v8a.apk": []})

        report = check_bundles.Report()
        with mock.patch.object(check_bundles, "run", side_effect=fake_run):
            with zipfile.ZipFile(bundle_path) as archive:
                with redirect_stdout(io.StringIO()):
                    check_bundles.check_16kb_page_alignment(
                        report,
                        "bundletool.jar",
                        bundle_path,
                        archive,
                        zipalign_bin="/fake/zipalign",
                        required_abis=("arm64-v8a",),
                    )

        self.assertEqual(len(report.failures), 1)
        self.assertIn("arm64-v8a: libmaplibre.so", report.failures[0])

    def test_zipalign_failure_names_the_failing_split_apk(self):
        bundle_path = make_bundle_zip(
            self.directory / "app-release.aab",
            {"base/lib/arm64-v8a/libmaplibre.so": make_elf64([16384])},
        )
        fake_run = fake_bundletool({"base-arm64_v8a.apk": ["lib/arm64-v8a/libmaplibre.so"]}, zipalign_ok=False)

        report = check_bundles.Report()
        with mock.patch.object(check_bundles, "run", side_effect=fake_run):
            with redirect_stdout(io.StringIO()):
                check_bundles.check_apk_splits_zipalign(
                    report,
                    "bundletool.jar",
                    bundle_path,
                    {"arm64-v8a": {"libmaplibre.so"}},
                    zipalign_bin="/fake/zipalign",
                )

        self.assertEqual(len(report.failures), 1)
        self.assertIn("base-arm64_v8a.apk", report.failures[0])
        self.assertIn("BAD", report.failures[0])


if __name__ == "__main__":
    unittest.main()
