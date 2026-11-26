"""Synthetic HTTPS transport: exercise real urllib redirects and cookie handling."""
import io
from email.message import Message
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.response
import zipfile

from scripts.discover_sources import probe


class AnonymousSharingTest(unittest.TestCase):
    def test_server_cookie_survives_redirect_and_each_attempt_starts_empty(self):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("[Content_Types].xml", "<Types/>")
            archive.writestr("xl/workbook.xml", "<workbook/>")
        package = buffer.getvalue()
        seen = []

        def transport(handler, request):
            headers = Message()
            cookie = request.get_header("Cookie")
            seen.append((request.full_url, cookie))
            if request.full_url.endswith("/public"):
                self.assertIsNone(cookie, "A new probe must not reuse a previous session")
                code, body = 302, b""
                headers["Location"] = "https://synthetic.sharepoint.com/file"
                headers["Set-Cookie"] = "anonymous=synthetic; Path=/; Secure; HttpOnly"
            else:
                self.assertEqual(cookie, "anonymous=synthetic")
                code, body = 200, package
                headers["Content-Type"] = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            response = urllib.response.addinfourl(io.BytesIO(body), headers, request.full_url, code)
            response.msg = "Found" if code == 302 else "OK"
            return response

        with tempfile.TemporaryDirectory() as directory, \
                patch("urllib.request.getproxies", return_value={}), \
                patch("urllib.request.HTTPSHandler.https_open", new=transport):
            output = Path(directory) / "synthetic.xlsx"
            for _ in range(2):
                result = probe("https://synthetic.sharepoint.com/public", output)
                self.assertEqual(result["result"], "xlsx_package")
                self.assertEqual(result["server_issued_cookie_count"], 1)
                self.assertEqual(output.read_bytes(), package)
        self.assertEqual(len(seen), 4)

    def test_public_viewer_sign_in_link_is_not_a_login_requirement(self):
        def transport(handler, request):
            headers = Message()
            headers["Content-Type"] = "text/html"
            body = b'<html>WOPI viewer <a href="https://login.microsoftonline.com/">Sign in</a></html>'
            response = urllib.response.addinfourl(io.BytesIO(body), headers, request.full_url, 200)
            response.msg = "OK"
            return response

        with tempfile.TemporaryDirectory() as directory, \
                patch("urllib.request.getproxies", return_value={}), \
                patch("urllib.request.HTTPSHandler.https_open", new=transport):
            output = Path(directory) / "unused.xlsx"
            result = probe("https://synthetic.sharepoint.com/viewer", output)
            self.assertEqual(result["result"], "sharepoint_viewer")
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
