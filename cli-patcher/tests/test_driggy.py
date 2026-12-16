"""Автотесты для Driggy (работают без оригинального APK TikTok)."""

from __future__ import annotations

import json
import os
import re
import tempfile
import unittest
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class RegionCatalogTests(unittest.TestCase):
    def test_regions_json_and_java_catalog_match(self) -> None:
        json_path = os.path.join(ROOT, "config", "regions.json")
        java_path = os.path.join(
            os.path.dirname(ROOT), "extension", "src", "main", "java", "dev", "driggy", "tiktok", "RegionCatalog.java"
        )
        with open(json_path, "r", encoding="utf-8") as f:
            data = json.load(f)
        with open(java_path, "r", encoding="utf-8") as f:
            java_src = f.read()

        regions = data["regions"]
        self.assertEqual(data["count"], len(regions))
        self.assertGreaterEqual(len(regions), 200)

        java_rows = re.findall(
            r'new RegionEntry\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\)',
            java_src,
        )
        self.assertEqual(len(java_rows), len(regions))

        seen_iso = set()
        for entry, (j_iso, j_mccmnc, j_carrier, j_name) in zip(regions, java_rows):
            iso = entry["iso"]
            self.assertRegex(iso, r"^[a-z]{2}$")
            self.assertNotIn(iso, ("xx", "aq", "xa", "xp"))
            self.assertNotIn(iso, seen_iso)
            seen_iso.add(iso)

            self.assertEqual(entry["mccmnc"], entry["mcc"] + entry["mnc"])
            self.assertRegex(entry["mccmnc"], r"^\d{5,6}$")
            self.assertEqual((iso, entry["mccmnc"], entry["carrier"], entry["name"]),
                             (j_iso, j_mccmnc, j_carrier, j_name))


class PatchRulesTests(unittest.TestCase):
    def test_region_patch_rewrites_virtual_range_and_static_calls(self) -> None:
        from patches.common import apply_rules_to_dir
        from patches.region_patch import RULES

        smali_sample = """\
.class public final Lcom/example/TestRegion;
.super Ljava/lang/Object;

.method public probe(Landroid/telephony/TelephonyManager;)V
    .registers 3
    invoke-virtual {p1}, Landroid/telephony/TelephonyManager;->getSimCountryIso()Ljava/lang/String;
    move-result-object v0
    invoke-virtual/range {p1 .. p1}, Landroid/telephony/TelephonyManager;->getSimOperator()Ljava/lang/String;
    move-result-object v1
    invoke-static {}, Landroid/telephony/SubscriptionManager;->getDefaultDataSubscriptionId()I
    return-void
.end method
"""
        with tempfile.TemporaryDirectory() as tmp:
            smali_file = os.path.join(tmp, "TestRegion.smali")
            with open(smali_file, "w", encoding="utf-8") as f:
                f.write(smali_sample)

            counts = apply_rules_to_dir(tmp, RULES)
            with open(smali_file, "r", encoding="utf-8") as f:
                updated = f.read()

        self.assertEqual(counts["region:getSimCountryIso"], 1)
        self.assertEqual(counts["region:getSimOperator"], 1)
        self.assertEqual(counts["region:getDefaultDataSubscriptionId"], 1)
        self.assertIn(
            "invoke-static {p1}, Ldev/driggy/tiktok/RegionInterceptor;->getSimCountryIso(Landroid/telephony/TelephonyManager;)Ljava/lang/String;",
            updated,
        )
        self.assertIn(
            "invoke-static/range {p1 .. p1}, Ldev/driggy/tiktok/RegionInterceptor;->getSimOperator(Landroid/telephony/TelephonyManager;)Ljava/lang/String;",
            updated,
        )
        self.assertIn(
            "invoke-static {}, Ldev/driggy/tiktok/RegionInterceptor;->getDefaultDataSubscriptionId()I",
            updated,
        )

    def test_google_auth_patch_forces_false_only_in_target_class(self) -> None:
        from patches.common import apply_rules_to_dir
        from patches.google_auth_patch import RULES

        auth_smali = """\
.class public final Lcom/bytedance/lobby/google/GoogleAuth;
.super Ljava/lang/Object;

.method public final isAvailable()Z
    .registers 2
    const/4 v0, 0x1
    return v0
.end method
"""
        other_smali = """\
.class public final Lcom/example/OtherAuth;
.super Ljava/lang/Object;

.method public final isAvailable()Z
    .registers 2
    const/4 v0, 0x1
    return v0
.end method
"""
        with tempfile.TemporaryDirectory() as tmp:
            auth_file = os.path.join(tmp, "GoogleAuth.smali")
            other_file = os.path.join(tmp, "OtherAuth.smali")
            with open(auth_file, "w", encoding="utf-8") as f:
                f.write(auth_smali)
            with open(other_file, "w", encoding="utf-8") as f:
                f.write(other_smali)

            counts = apply_rules_to_dir(tmp, RULES)
            with open(auth_file, "r", encoding="utf-8") as f:
                auth_after = f.read()
            with open(other_file, "r", encoding="utf-8") as f:
                other_after = f.read()

        self.assertEqual(counts["auth:GoogleAuth.isAvailable=false"], 1)
        self.assertIn("const/4 v0, 0x0", auth_after)
        self.assertEqual(other_after, other_smali)


class ApkZipAndBuildHelpersTests(unittest.TestCase):
    def test_apk_archive_preserves_stored_alignment_and_drops_signatures(self) -> None:
        from patcher.apkzip import ApkArchive, STORED
        from patcher.build import next_dex_name

        with tempfile.TemporaryDirectory() as tmp:
            src_apk = os.path.join(tmp, "in.apk")
            dst_apk = os.path.join(tmp, "out.apk")
            with zipfile.ZipFile(src_apk, "w") as zf:
                zf.writestr("AndroidManifest.xml", b"manifest", compress_type=zipfile.ZIP_DEFLATED)
                zf.writestr("classes.dex", b"dex\n035\x00", compress_type=zipfile.ZIP_DEFLATED)
                zf.writestr("resources.arsc", b"ARSC1234", compress_type=zipfile.ZIP_STORED)
                zf.writestr("lib/arm64-v8a/libdemo.so", b"\x7fELFdemo", compress_type=zipfile.ZIP_STORED)
                zf.writestr("META-INF/MANIFEST.MF", b"mf", compress_type=zipfile.ZIP_DEFLATED)
                zf.writestr("META-INF/CERT.SF", b"sf", compress_type=zipfile.ZIP_DEFLATED)
                zf.writestr("META-INF/CERT.RSA", b"rsa", compress_type=zipfile.ZIP_DEFLATED)

            with ApkArchive(src_apk) as apk:
                removed = apk.drop_signature_entries()
                self.assertEqual(len(removed), 3)
                next_name = next_dex_name(apk.names())
                self.assertEqual(next_name, "classes2.dex")
                apk.add(next_name, b"dex\n035\x00new")
                apk.write(dst_apk)

            with zipfile.ZipFile(dst_apk, "r") as out_zf:
                names = set(out_zf.namelist())
                self.assertNotIn("META-INF/CERT.SF", names)
                self.assertNotIn("META-INF/CERT.RSA", names)
                self.assertIn("classes2.dex", names)
                self.assertEqual(out_zf.getinfo("resources.arsc").compress_type, STORED)
                self.assertEqual(out_zf.getinfo("lib/arm64-v8a/libdemo.so").compress_type, STORED)
                self.assertEqual(out_zf.read("resources.arsc"), b"ARSC1234")
                self.assertEqual(out_zf.read("lib/arm64-v8a/libdemo.so"), b"\x7fELFdemo")

                # Verify 4-byte / 4096-byte data start alignment for STORED entries
                arsc_info = out_zf.getinfo("resources.arsc")
                so_info = out_zf.getinfo("lib/arm64-v8a/libdemo.so")
                with open(dst_apk, "rb") as raw:
                    for info, align in ((arsc_info, 4), (so_info, 4096)):
                        raw.seek(info.header_offset + 26)
                        nlen = int.from_bytes(raw.read(2), "little")
                        elen = int.from_bytes(raw.read(2), "little")
                        data_offset = info.header_offset + 30 + nlen + elen
                        self.assertEqual(data_offset % align, 0)

    def test_build_passes_extension_stubs_directory(self) -> None:
        build_py = os.path.join(ROOT, "patcher", "build.py")
        stubs_dir = os.path.join(os.path.dirname(ROOT), "extension", "src", "stubs", "java")
        self.assertTrue(os.path.isdir(stubs_dir))
        with open(build_py, "r", encoding="utf-8") as f:
            src = f.read()
        self.assertIn('"extension", "src", "stubs", "java"', src)
        self.assertNotIn("stubs_dir=None,", src)


class IsolationAndPrivacyTests(unittest.TestCase):
    def test_extension_has_no_network_apis(self) -> None:
        import re

        ext_root = os.path.join(os.path.dirname(ROOT), "extension")
        network_clients_allowlist = {
            "badgesyncclient.java",
            "updatechecker.java",
            "adaiclient.java",
            "adcliptrimmer.java",
        }
        forbidden_always = (
            "serversocket",
            "okhttp",
            "retrofit",
        )
        forbidden_outside_sync = (
            "httpurlconnection",
            "java.net.",
            "new url(",
        )
        allowed_urls = (
            "https://driggy-api.vercel.app",
            "https://br-steep-meadow-bgyc3zkw-api.compute.c-9.eu-central-1.aws.neon.tech",
            "https://git.narez.xyz/narezany/margyt",
            "https://api.github.com/repos",
            "https://github.com",
            "https://tiktok.com",
            "https://m.tiktok.com",
            "https://www.tiktok.com",
            "http://schemas.android.com/apk/res/android",
        )
        url_re = re.compile(r"https?://[^\s\"'<>)\],;]+")
        checked = 0
        for dirpath, dirs, files in os.walk(ext_root):
            dirs[:] = [d for d in dirs if d != "build"]
            for name in files:
                if not name.endswith((".java", ".kt", ".kts", ".xml", ".properties")):
                    continue
                path = os.path.join(dirpath, name)
                with open(path, "r", encoding="utf-8") as f:
                    content = f.read().lower()
                checked += 1
                for token in forbidden_always:
                    self.assertNotIn(token, content, f"{token} found in {path}")
                if name.lower() not in network_clients_allowlist:
                    for token in forbidden_outside_sync:
                        self.assertNotIn(token, content, f"{token} found in {path}")
                for match in url_re.findall(content):
                    self.assertTrue(
                        any(match == a or match.startswith(a + "/") for a in allowed_urls),
                        f"unexpected URL {match} found in {path}",
                    )
        self.assertGreater(checked, 0)


if __name__ == "__main__":
    unittest.main()
