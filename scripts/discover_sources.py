"""Phase 00: anonymous, bounded HTTPS probe; no imported sessions or credentials.

Run from the repository root: python scripts/discover_sources.py
Private inputs, reports and any validated XLSX stay under private/.
Only ordinal source identifiers and safe result categories are printed.
"""
import io
import http.cookiejar
import json
from pathlib import Path
import socket
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from datetime import datetime, timezone

ROOT = Path(__file__).resolve().parents[1]
LIMIT = 32 * 1024 * 1024


def host_kind(url):
    host = (urllib.parse.urlsplit(url).hostname or "").lower()
    if host.endswith(".sharepoint.com") or host == "1drv.ms":
        return "sharepoint"
    if host in {"login.microsoftonline.com", "login.live.com"}:
        return "microsoft-login"
    return "other"


class SafeRedirect(urllib.request.HTTPRedirectHandler):
    def __init__(self):
        self.hops = []

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        parsed = urllib.parse.urlsplit(newurl)
        if parsed.scheme != "https" or parsed.username or parsed.password:
            raise ValueError("unsafe_redirect")
        self.hops.append({"status": code, "destination": host_kind(newurl)})
        if len(self.hops) > 8:
            raise ValueError("redirect_limit")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def probe(url, output):
    redirects = SafeRedirect()
    # Public sharing links can issue anonymous access cookies before redirecting.
    # Start empty for every attempt; never load browser/HAR cookies or persist them.
    jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(redirects, urllib.request.HTTPCookieProcessor(jar))
    result = {"redirects": redirects.hops, "session": "fresh_anonymous"}
    try:
        parsed = urllib.parse.urlsplit(url)
        if (parsed.scheme != "https" or parsed.username or parsed.password
                or host_kind(url) != "sharepoint"):
            result["result"] = "unsupported_source_url"
            return result
        req = urllib.request.Request(url, headers={"User-Agent": "Escala-Phase00/1.0"})
        with opener.open(req, timeout=20) as response:
            result.update(status=response.status,
                          content_type=response.headers.get_content_type(),
                          final_host_kind=host_kind(response.url))
            body = response.read(LIMIT + 1)
        if len(body) > LIMIT:
            result["result"] = "size_limit"
        elif zipfile.is_zipfile(io.BytesIO(body)):
            with zipfile.ZipFile(io.BytesIO(body)) as archive:
                names = set(archive.namelist())
                valid = {"[Content_Types].xml", "xl/workbook.xml"} <= names
            result["result"] = "xlsx_package" if valid else "other_zip"
            if valid:
                output.write_bytes(body)
                result["bytes"] = len(body)
        else:
            html = body[:2 * 1024 * 1024].decode("utf-8", errors="ignore").lower()
            # A public viewer may contain sign-in links; these do not imply login.
            if result["final_host_kind"] == "microsoft-login":
                result["result"] = "authentication_page"
            elif "wopi" in html and result["final_host_kind"] == "sharepoint":
                result["result"] = "sharepoint_viewer"
            else:
                result["result"] = "non_xlsx_response"
    except urllib.error.HTTPError as exc:
        body = exc.read(256 * 1024).decode("utf-8", errors="ignore").lower()
        block_reason = exc.headers.get("X-Mitmproxy-Blocked-Reason", "").upper()
        result.update(status=exc.code, result="http_error",
                      content_type=exc.headers.get_content_type(),
                      authentication_challenge=bool(exc.headers.get("WWW-Authenticate")),
                      intermediary_block=block_reason if block_reason in {
                          "ROBOTS_DENIED", "BLOCK_LIST", "HTTPS_ONLY", "INTERNAL"} else None,
                      generic_forbidden_body=body.strip() == "forbidden",
                      response_markers=[marker for marker in (
                          "access denied", "accessdenied", "sign in", "login.microsoftonline.com",
                          "conditional access", "organization", "blocked", "expired") if marker in body])
    except (urllib.error.URLError, TimeoutError, socket.timeout) as exc:
        result.update(result="network_error", error_type=type(exc).__name__)
    except Exception as exc:
        # Never print exception messages: they may contain a sharing URL.
        result.update(result="probe_error", error_type=type(exc).__name__)
    result["server_issued_cookie_count"] = len(jar)
    return result


def main():
    config = json.loads((ROOT / "private/sources.local.json").read_text(encoding="utf-8-sig"))
    report = {"checked_at_utc": datetime.now(timezone.utc).isoformat(),
              "method": "anonymous HTTPS GET; fresh in-memory server-issued cookies; no imported credentials; 20s socket timeout; 32MiB cap",
              "sources": []}
    for ordinal, source in enumerate(config["sources"], 1):
        url = source["shareUrl"]
        parsed = urllib.parse.urlsplit(url)
        entry = {"source": ordinal, "link_kind": host_kind(url),
                 "path_kind": "excel-sharing" if parsed.path.startswith("/:x:/") else "other",
                 "attempts": []}
        query = urllib.parse.parse_qsl(parsed.query, keep_blank_values=True)
        download_url = urllib.parse.urlunsplit(parsed._replace(query=urllib.parse.urlencode(
            [(k, v) for k, v in query if k.lower() != "download"] + [("download", "1")])))
        for mode, candidate in (("original", url), ("download=1", download_url)):
            outcome = probe(candidate, ROOT / f"private/source-{ordinal}.xlsx")
            entry["attempts"].append({"mode": mode, **outcome})
            print(json.dumps({"source": ordinal, "mode": mode, **outcome}))
            if outcome["result"] == "xlsx_package":
                break
        report["sources"].append(entry)
    (ROOT / "private/discovery-report.local.json").write_text(
        json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
