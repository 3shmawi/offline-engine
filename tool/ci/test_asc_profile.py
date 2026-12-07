"""Tests for asc_profile.py against a fake App Store Connect. Run: python3 -m pytest tool/ci"""
import base64
import datetime
import io
import json
import pathlib
import sys
import urllib.error

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature
from cryptography.x509.oid import NameOID

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import asc_profile as ap  # noqa: E402


def b64d(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def test_jwt_is_valid_es256_for_app_store_connect():
    key = ec.generate_private_key(ec.SECP256R1())
    pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    tok = ap.make_jwt("ABCDEFGHIJ", "issuer-uuid", pem, now=1_000)
    h, p, s = tok.split(".")
    assert json.loads(b64d(h)) == {"alg": "ES256", "kid": "ABCDEFGHIJ", "typ": "JWT"}
    assert json.loads(b64d(p)) == {"iss": "issuer-uuid", "iat": 1_000, "exp": 1_900, "aud": "appstoreconnect-v1"}
    raw = b64d(s)
    assert len(raw) == 64
    sig = encode_dss_signature(int.from_bytes(raw[:32], "big"), int.from_bytes(raw[32:], "big"))
    key.public_key().verify(sig, f"{h}.{p}".encode(), ec.ECDSA(hashes.SHA256()))  # raises if invalid


class FakeAsc:
    """Routes (method, path) to canned responses and records calls."""

    def __init__(self, routes):
        self.routes = routes
        self.calls = []

    def __call__(self, req):
        path = req.full_url.split("/v1", 1)[1].split("?")[0]
        body = json.loads(req.data) if req.data else None
        self.calls.append((req.get_method(), path, body))
        handler = self.routes.get((req.get_method(), path))
        if handler is None:
            raise AssertionError(f"unexpected call {req.get_method()} {path}")
        status, payload = handler(body) if callable(handler) else handler
        if status >= 400:
            raise urllib.error.HTTPError(req.full_url, status, "x", {}, io.BytesIO(json.dumps(payload).encode()))
        return io.BytesIO(json.dumps(payload).encode() if payload is not None else b"")


def base_routes(caps=("HOT_SPOT",), serial="0A1B", bundles=True, old_profile=True):
    return {
        ("GET", "/bundleIds"): (200, {"data": [
            {"id": "B1", "attributes": {"identifier": "com.mohager.oespike"}},
            {"id": "B2", "attributes": {"identifier": "com.mohager.oespike.extra"}},
        ] if bundles else []}),
        ("POST", "/bundleIds"): (201, {"data": {"id": "BNEW"}}),
        ("GET", "/bundleIds/B1/bundleIdCapabilities"): (200, {"data": [{"attributes": {"capabilityType": c}} for c in caps]}),
        ("GET", "/bundleIds/BNEW/bundleIdCapabilities"): (200, {"data": []}),
        ("POST", "/bundleIdCapabilities"): (201, {"data": {"id": "CAP"}}),
        ("GET", "/certificates"): (200, {"data": [
            {"id": "C0", "attributes": {"serialNumber": "FFFF", "name": "Old"}},
            {"id": "C1", "attributes": {"serialNumber": serial, "name": "Apple Distribution: Me"}},
        ]}),
        ("GET", "/profiles"): (200, {"data": [{"id": "P0", "attributes": {"name": ap.PROFILE_NAME}}] if old_profile else []}),
        ("DELETE", "/profiles/P0"): (204, None),
        ("POST", "/profiles"): lambda body: (201, {"data": {"attributes": {
            "name": body["data"]["attributes"]["name"], "uuid": "UUID-1",
            "profileContent": base64.b64encode(b"PROFILE").decode()}}}),
    }


def test_happy_path_reuses_bundle_and_replaces_old_profile(tmp_path):
    fake = FakeAsc(base_routes())
    c = ap.Client("tok", opener=fake)
    bid = ap.ensure_bundle_id(c, "com.mohager.oespike")
    assert bid == "B1", "exact identifier match, not the prefix match"
    cert = ap.find_certificate(c, 0x0A1B)
    assert cert == "C1"
    name, uuid, content = ap.create_profile(c, bid, cert)
    assert (name, uuid, content) == (ap.PROFILE_NAME, "UUID-1", b"PROFILE")
    created = [b for m, p, b in fake.calls if (m, p) == ("POST", "/profiles")][0]
    assert created["data"]["attributes"]["profileType"] == "IOS_APP_STORE"
    assert created["data"]["relationships"]["certificates"]["data"] == [{"type": "certificates", "id": "C1"}]
    assert ("DELETE", "/profiles/P0", None) in fake.calls
    files = ap.install_profile(uuid, content, tmp_path)
    assert all(f.read_bytes() == b"PROFILE" and f.name == "UUID-1.mobileprovision" for f in files)


def test_registers_missing_bundle_and_enables_hotspot():
    fake = FakeAsc(base_routes(bundles=False))
    bid = ap.ensure_bundle_id(ap.Client("t", opener=fake), "com.mohager.oespike")
    assert bid == "BNEW"
    methods = [(m, p) for m, p, _ in fake.calls]
    assert ("POST", "/bundleIds") in methods and ("POST", "/bundleIdCapabilities") in methods
    cap = [b for m, p, b in fake.calls if p == "/bundleIdCapabilities"][0]
    assert cap["data"]["attributes"]["capabilityType"] == "HOT_SPOT"


def test_enables_hotspot_when_missing_on_existing_bundle():
    fake = FakeAsc(base_routes(caps=("PUSH_NOTIFICATIONS",)))
    ap.ensure_bundle_id(ap.Client("t", opener=fake), "com.mohager.oespike")
    assert any(p == "/bundleIdCapabilities" for _, p, _ in fake.calls)


def test_clear_error_when_capability_cannot_be_enabled():
    routes = base_routes(caps=())
    routes[("POST", "/bundleIdCapabilities")] = (403, {"errors": [{"title": "Forbidden", "detail": "not allowed"}]})
    with pytest.raises(ap.AscError, match="Hotspot.*developer.apple.com"):
        ap.ensure_bundle_id(ap.Client("t", opener=FakeAsc(routes)), "com.mohager.oespike")


def test_certificate_not_found_explains_what_to_do():
    with pytest.raises(ap.AscError, match="not among this team's distribution certificates"):
        ap.find_certificate(ap.Client("t", opener=FakeAsc(base_routes())), 0x1234)


def test_http_errors_are_readable():
    routes = {("GET", "/certificates"): (401, {"errors": [{"title": "Unauthorized", "detail": "bad token"}]})}
    with pytest.raises(ap.AscError, match=r"HTTP 401: Unauthorized: bad token"):
        ap.find_certificate(ap.Client("t", opener=FakeAsc(routes)), 1)


def test_cert_serial_reads_pem():
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Apple Distribution: Test")])
    now = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(0x0A1B2C).not_valid_before(now).not_valid_after(now + datetime.timedelta(days=1))
            .sign(key, hashes.SHA256()))
    assert ap.cert_serial(cert.public_bytes(serialization.Encoding.PEM)) == 0x0A1B2C
