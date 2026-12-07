#!/usr/bin/env python3
"""Create a fresh App Store provisioning profile through the App Store Connect API and install it.

Used by .github/workflows/testflight.yml. This is the same approach flutter-project-kit takes:
the owner's own distribution certificate plus an API-created profile, with manual signing. It
avoids Xcode's cloud signing, which needs an Admin API key.

Steps:
  1. Bundle ID: find it (register it if missing), make sure it has the Hotspot capability.
  2. Certificate: find the distribution certificate matching CERT_PEM (by serial number).
  3. Profile: delete our previous CI profile (same name), create a new IOS_APP_STORE profile.
  4. Install it where Xcode looks; print name and UUID (and write them to GITHUB_OUTPUT).

Environment: ASC_KEY_ID, ASC_ISSUER_ID, ASC_KEY_PATH (.p8), BUNDLE_ID, CERT_PEM (path to the
distribution certificate in PEM). Secrets never appear in the output.
Dependencies: Python 3.9+ standard library + `cryptography` (JWT signing, certificate parsing).
"""
from __future__ import annotations

import base64
import json
import os
import pathlib
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

API = "https://api.appstoreconnect.apple.com/v1"
PROFILE_NAME = "OE Spike AppStore CI"
HOTSPOT = "HOT_SPOT"
DISTRIBUTION_TYPES = ("DISTRIBUTION", "IOS_DISTRIBUTION")


class AscError(RuntimeError):
    pass


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def make_jwt(key_id: str, issuer_id: str, p8_pem: bytes, now: int | None = None) -> str:
    """ES256 JWT for the App Store Connect API (valid 15 minutes)."""
    now = int(time.time()) if now is None else now
    header = {"alg": "ES256", "kid": key_id, "typ": "JWT"}
    payload = {"iss": issuer_id, "iat": now, "exp": now + 15 * 60, "aud": "appstoreconnect-v1"}
    signing_input = f"{b64url(json.dumps(header, separators=(',', ':')).encode())}." \
                    f"{b64url(json.dumps(payload, separators=(',', ':')).encode())}"
    key = serialization.load_pem_private_key(p8_pem, password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey):
        raise AscError("ASC key is not an EC private key")
    r, s = decode_dss_signature(key.sign(signing_input.encode(), ec.ECDSA(hashes.SHA256())))
    return f"{signing_input}.{b64url(r.to_bytes(32, 'big') + s.to_bytes(32, 'big'))}"


class Client:
    def __init__(self, token: str, opener=urllib.request.urlopen):
        self.token = token
        self.opener = opener

    def call(self, method: str, path: str, body: dict | None = None, query: dict | None = None) -> dict:
        url = f"{API}{path}"
        if query:
            url += "?" + urllib.parse.urlencode(query, safe="[],")
        req = urllib.request.Request(url, method=method, data=json.dumps(body).encode() if body else None)
        req.add_header("Authorization", f"Bearer {self.token}")
        req.add_header("Content-Type", "application/json")
        try:
            with self.opener(req) as resp:
                raw = resp.read()
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as e:
            detail = e.read().decode(errors="replace")
            try:
                errors = json.loads(detail).get("errors", [])
                detail = "; ".join(f"{x.get('title')}: {x.get('detail')}" for x in errors) or detail
            except ValueError:
                pass
            raise AscError(f"{method} {path} → HTTP {e.code}: {detail}") from None


def cert_serial(pem: bytes) -> int:
    return x509.load_pem_x509_certificate(pem).serial_number


def ensure_bundle_id(c: Client, identifier: str) -> str:
    res = c.call("GET", "/bundleIds", query={"filter[identifier]": identifier, "limit": "200"})
    matches = [b for b in res.get("data", []) if b["attributes"]["identifier"] == identifier]
    if matches:
        bid = matches[0]["id"]
        print(f"✓ bundle ID {identifier} is registered")
    else:
        try:
            created = c.call("POST", "/bundleIds", {"data": {"type": "bundleIds", "attributes": {
                "identifier": identifier, "name": "OE Spike", "platform": "IOS"}}})
        except AscError as e:
            raise AscError(f"bundle ID {identifier} is not registered and the API key may not register it ({e}). "
                           "Register it at developer.apple.com → Identifiers, with the Hotspot capability.") from None
        bid = created["data"]["id"]
        print(f"✓ registered bundle ID {identifier}")
    caps = c.call("GET", f"/bundleIds/{bid}/bundleIdCapabilities")
    if any(x["attributes"].get("capabilityType") == HOTSPOT for x in caps.get("data", [])):
        print("✓ Hotspot capability is enabled")
    else:
        try:
            c.call("POST", "/bundleIdCapabilities", {"data": {
                "type": "bundleIdCapabilities", "attributes": {"capabilityType": HOTSPOT},
                "relationships": {"bundleId": {"data": {"type": "bundleIds", "id": bid}}}}})
        except AscError as e:
            raise AscError(f"the Hotspot capability is off for {identifier} and could not be enabled ({e}). "
                           "Enable it at developer.apple.com → Identifiers → the App ID → Hotspot.") from None
        print("✓ enabled the Hotspot capability")
    return bid


def find_certificate(c: Client, serial: int) -> str:
    res = c.call("GET", "/certificates", query={
        "filter[certificateType]": ",".join(DISTRIBUTION_TYPES), "limit": "200"})
    for cert in res.get("data", []):
        s = cert["attributes"].get("serialNumber") or ""
        try:
            if int(s, 16) == serial:
                print(f"✓ distribution certificate found ({cert['attributes'].get('name', '?')})")
                return cert["id"]
        except ValueError:
            continue
    raise AscError("the IOS_CERTIFICATE_P12_BASE64 certificate is not among this team's distribution certificates "
                   "(revoked, or from another team?). Export a current Apple Distribution certificate and rerun "
                   "tool/setup_test_distribution.sh --ios.")


def create_profile(c: Client, bundle_resource_id: str, cert_id: str) -> tuple[str, str, bytes]:
    old = c.call("GET", "/profiles", query={"filter[name]": PROFILE_NAME, "limit": "200"})
    for p in old.get("data", []):
        if p["attributes"].get("name") == PROFILE_NAME:
            c.call("DELETE", f"/profiles/{p['id']}")
            print("✓ removed the previous CI profile")
    res = c.call("POST", "/profiles", {"data": {
        "type": "profiles",
        "attributes": {"name": PROFILE_NAME, "profileType": "IOS_APP_STORE"},
        "relationships": {
            "bundleId": {"data": {"type": "bundleIds", "id": bundle_resource_id}},
            "certificates": {"data": [{"type": "certificates", "id": cert_id}]},
        }}})
    attrs = res["data"]["attributes"]
    print(f"✓ created App Store profile '{attrs['name']}' ({attrs['uuid']})")
    return attrs["name"], attrs["uuid"], base64.b64decode(attrs["profileContent"])


def install_profile(uuid: str, content: bytes, home: pathlib.Path) -> list[pathlib.Path]:
    paths = []
    for d in ("Library/MobileDevice/Provisioning Profiles", "Library/Developer/Xcode/UserData/Provisioning Profiles"):
        target = home / d
        target.mkdir(parents=True, exist_ok=True)
        f = target / f"{uuid}.mobileprovision"
        f.write_bytes(content)
        paths.append(f)
    return paths


def main() -> int:
    env = os.environ
    try:
        for k in ("ASC_KEY_ID", "ASC_ISSUER_ID", "ASC_KEY_PATH", "BUNDLE_ID", "CERT_PEM"):
            if not env.get(k):
                raise AscError(f"{k} is not set")
        token = make_jwt(env["ASC_KEY_ID"], env["ASC_ISSUER_ID"], pathlib.Path(env["ASC_KEY_PATH"]).read_bytes())
        c = Client(token)
        bundle = ensure_bundle_id(c, env["BUNDLE_ID"])
        cert = find_certificate(c, cert_serial(pathlib.Path(env["CERT_PEM"]).read_bytes()))
        name, uuid, content = create_profile(c, bundle, cert)
        install_profile(uuid, content, pathlib.Path.home())
    except AscError as e:
        print(f"::error title=App Store Connect::{e}")
        return 1
    if env.get("GITHUB_OUTPUT"):
        with open(env["GITHUB_OUTPUT"], "a") as out:
            out.write(f"profile_name={name}\nprofile_uuid={uuid}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
