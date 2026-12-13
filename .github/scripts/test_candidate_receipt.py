"""Verify that the packed production Web receipt excludes local Next dev output."""
from contextlib import chdir
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from candidate_receipt import WEB_UPSTREAM, checked_web, web_identity


class WebReceiptTest(unittest.TestCase):
    def test_hosted_tar_contains_production_build_without_dev_output(self):
        env = {"TAXIDO_BACKEND_ORIGIN": WEB_UPSTREAM, "NEXT_PUBLIC_BACKEND_ENABLED": "true",
               "NEXT_PUBLIC_CUSTOMER_SSE_ENABLED": "false", "NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED": "false",
               "TAXIDO_WEB_PREVIEW": "false"}
        with (
            tempfile.TemporaryDirectory() as work,
            chdir(work),
            patch("candidate_receipt.os", SimpleNamespace(environ=env)),
        ):
            files = {
                ".next/BUILD_ID": "fixture",
                ".next/routes-manifest.json": json.dumps({"rewrites": [{"destination": WEB_UPSTREAM + "/api/v1/quotes"}]}),
                ".next/dev/cache/development-only": "fixture",
                "public/map-config.json": json.dumps({"enabled": False, "browserApiKey": "", "mapId": ""}),
                "package.json": json.dumps({"version": "0.1.0", "dependencies": {"next": "16.4.6"}}),
                "node_modules/next/package.json": json.dumps({"version": "16.4.6"}),
                "package-lock.json": "{}",
                "next.config.ts": "",
                "tsconfig.json": "{}",
            }
            for name, content in files.items():
                path = Path(name)
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content, encoding="utf-8")
            payload = Path("web-build.tar.gz")
            identity = web_identity(payload, {"android": "https://android.hosted.demo", "web": "https://web.hosted.demo"})
            self.assertEqual(WEB_UPSTREAM, identity["backend_origin"])
            with checked_web(payload) as (_, entries):
                self.assertIn(".next/BUILD_ID", entries)
                self.assertFalse(any(name.startswith(".next/dev/") for name in entries))
