"""Tests the media permission gate on the bundled release manifest."""

import io
import unittest
import xml.etree.ElementTree as ET
from contextlib import redirect_stdout

import check_bundles


class CheckMediaPermissionsTest(unittest.TestCase):
    def check(self, manifest_body):
        manifest = ET.fromstring(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
            f"{manifest_body}</manifest>"
        )
        report = check_bundles.Report()
        with redirect_stdout(io.StringIO()):
            check_bundles.check_media_permissions(report, check_bundles.declared_permissions(manifest))
        return report

    def test_picking_images_requires_no_storage_permission(self):
        report = self.check('<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />')
        self.assertEqual(report.failures, [])

    def test_media_permissions_from_either_manifest_tag_fail(self):
        broad = "android.permission.READ_MEDIA_IMAGES"
        selected = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
        report = self.check(
            f'<uses-permission android:name="{broad}" />'
            f'<uses-permission-sdk-23 android:name="{selected}" />'
        )
        self.assertEqual(len(report.failures), 1)
        self.assertIn(broad, report.failures[0])
        self.assertIn(selected, report.failures[0])

    def test_audio_or_media_management_alone_fails_from_either_manifest_tag(self):
        for permission in ("android.permission.READ_MEDIA_AUDIO", "android.permission.MANAGE_MEDIA"):
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                with self.subTest(permission=permission, tag=tag):
                    report = self.check(f'<{tag} android:name="{permission}" />')
                    self.assertEqual(len(report.failures), 1)
                    self.assertIn(permission, report.failures[0])
