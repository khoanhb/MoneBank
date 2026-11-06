import os
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4
from unittest.mock import patch

import httpx
import pytest
from firebase_admin import auth
from google.api_core.exceptions import ServiceUnavailable

from backend.services import customer_service


def headers(tokens, role="officer"):
    return {"Authorization": "Bearer " + tokens[role]}


def payload():
    return dict(
        requestId=uuid4().hex,
        email=uuid4().hex + "@test.invalid",
        password="emulator-only-customer-123!",
        displayName="Khách hàng thử",
        phone="09" + str(int(uuid4().hex[:12], 16) % 100_000_000).zfill(8),
        contactAddress="Địa chỉ demo",
        type="CHECKING",
        dateOfBirth="2000-01-15",
        identityType="NATIONAL_ID",
        identityNumber="000000000002",
    )


def login(email, password):
    r = httpx.post(
        "http://"
        + os.environ["FIREBASE_AUTH_EMULATOR_HOST"]
        + "/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=emulator-key",
        json=dict(email=email, password=password, returnSecureToken=True),
        timeout=10,
    )
    return r


def test_p01_p02_end_to_end_and_replay(emulator, identities):
    client, app, db = emulator
    p = payload()
    h = headers(identities)
    r = client.post("/api/v1/officer/customers", json=p, headers=h)
    assert r.status_code == 200, r.text
    result = r.json()
    assert result["state"] == "DONE"
    assert client.post("/api/v1/officer/customers", json=p, headers=h).json() == result
    changed = dict(p, displayName="Different")
    assert client.post("/api/v1/officer/customers", json=changed, headers=h).status_code == 409
    token = login(p["email"], p["password"]).json()["idToken"]
    kh = {"Authorization": "Bearer " + token}
    assert client.get("/api/v1/me", headers=kh).json()["uid"] == result["desiredUid"]
    accounts = client.get("/api/v1/accounts", headers=kh).json()["accounts"]
    assert len(accounts) == 1 and accounts[0]["balanceVnd"] == 0
    assert accounts[0]["status"] == "KYC_PENDING"
    assert client.get("/me", headers=h).json()["uid"] == "test-officer"
    assert (
        client.get("/api/v1/officer/customers", params={"query": p["email"]}, headers=h).json()[
            "customers"
        ][0]["uid"]
        == result["desiredUid"]
    )
    assert (
        client.get("/api/v1/officer/customers", params={"query": p["phone"]}, headers=h).status_code
        == 200
    )
    assert (
        client.post(
            "/api/v1/officer/customers",
            json=dict(p, requestId=uuid4().hex),
            headers=h,
        ).status_code
        == 409
    )
    stored = db.collection("provisioningRequests").document(p["requestId"]).get().to_dict()
    assert "password" not in str(stored) and p["password"] not in str(stored)
    assert not auth.get_user(result["desiredUid"], app=app).disabled
    source = db.collection("users").document(result["desiredUid"]).get().to_dict()
    view = db.collection("clientProfiles").document(result["desiredUid"]).get().to_dict()
    assert view == customer_service.client_profile(result["desiredUid"], source)
    assert "identityNumber" not in view and view["identityNumberMasked"].endswith("0002")


@pytest.mark.parametrize("stage", ["auth", "advance", "profile", "enable", "finish"])
def test_p03_retry_each_boundary(emulator, identities, stage):
    client, app, db = emulator
    p = payload()
    h = headers(identities)
    original = customer_service.auth.update_user
    original_create = customer_service.auth.create_user
    from google.cloud.firestore_v1.transaction import Transaction

    original_commit = Transaction._commit
    failed = False

    def fail_commit(tx):
        nonlocal failed
        states = str(tx._write_pbs)
        target = {
            "advance": "AUTH_CREATED",
            "profile": "PROFILE_READY",
            "finish": 'string_value: "DONE"',
        }.get(stage)
        if target and target in states and not failed:
            failed = True
            raise ServiceUnavailable("injected DB outage")
        return original_commit(tx)

    def fail_enable(*args, **kwargs):
        if stage == "enable":
            raise ServiceUnavailable("injected Auth outage")
        return original(*args, **kwargs)

    def fail_create(*args, **kwargs):
        if stage == "auth":
            raise ServiceUnavailable("injected Auth creation outage")
        return original_create(*args, **kwargs)

    with (
        patch.object(Transaction, "_commit", fail_commit),
        patch.object(customer_service.auth, "update_user", fail_enable),
        patch.object(customer_service.auth, "create_user", fail_create),
    ):
        r = client.post("/api/v1/officer/customers", json=p, headers=h)
    assert r.status_code == 503, r.text
    state = client.get("/api/v1/officer/provisioning/" + p["requestId"], headers=h).json()
    uid = state["desiredUid"]
    view = db.collection("clientProfiles").document(uid).get()
    if view.exists:
        assert view.to_dict()["status"] == "PROVISIONING"
    if stage == "auth":
        assert state["state"] == "RESERVED"
        with pytest.raises(auth.UserNotFoundError):
            auth.get_user(uid, app=app)
    elif stage != "finish":
        assert auth.get_user(uid, app=app).disabled
        assert login(p["email"], p["password"]).status_code == 400
    else:
        token = login(p["email"], p["password"]).json()["idToken"]
        assert client.get("/me", headers={"Authorization": "Bearer " + token}).status_code == 403
    r = client.post("/api/v1/officer/customers", json=p, headers=h)
    assert r.status_code == 200 and r.json()["desiredUid"] == uid and r.json()["state"] == "DONE"
    assert db.collection("clientProfiles").document(uid).get().to_dict()["status"] == "ACTIVE"
    assert len(list(db.collection("accounts").where("ownerUid", "==", uid).stream())) == 1


def test_concurrent_same_request(emulator, identities):
    p = payload()
    client = emulator[0]
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(
            pool.map(
                lambda _: client.post(
                    "/api/v1/officer/customers",
                    json=p,
                    headers=headers(identities),
                ),
                range(2),
            )
        )
    assert all(r.status_code in {200, 503} for r in results), [r.text for r in results]
    # Firestore may exhaust contention retries; the public contract explicitly
    # returns 503 and the caller resumes the same durable request after that.
    settled = [
        client.post("/api/v1/officer/customers", json=p, headers=headers(identities))
        for _ in range(2)
    ]
    assert all(r.status_code == 200 for r in settled), [r.text for r in settled]
    assert settled[0].json() == settled[1].json()
    for r in results:
        if r.status_code == 200:
            assert r.json() == settled[0].json()
    uid = settled[0].json()["desiredUid"]
    assert len(list(emulator[2].collection("accounts").where("ownerUid", "==", uid).stream())) == 1


def test_existing_identity_never_deleted_or_modified(emulator, identities):
    client, app, db = emulator
    p = dict(payload(), email="customer@test.invalid")
    before = auth.get_user("test-customer", app=app)
    assert (
        client.post("/api/v1/officer/customers", json=p, headers=headers(identities)).status_code
        == 409
    )
    after = auth.get_user(before.uid, app=app)
    assert after.email == before.email and after.disabled == before.disabled


def test_p05_whitelist_version_and_audit(emulator, identities):
    client, _, db = emulator
    h = headers(identities, "customer")
    p = client.get("/api/v1/me", headers=h).json()
    updated = client.patch(
        "/api/v1/me",
        json=dict(version=p["version"], contactAddress="Địa chỉ mới"),
        headers=h,
    )
    assert updated.status_code == 200
    assert client.get("/api/v1/me", headers=h).json()["contactAddress"] == "Địa chỉ mới"
    assert (
        client.patch(
            "/api/v1/me",
            json=dict(version=p["version"], contactAddress="Stale"),
            headers=h,
        ).status_code
        == 409
    )
    data = dict(version=updated.json()["version"], contactAddress="Liên hệ mới")
    route = "/api/v1/officer/customers/test-customer"
    assert client.patch(route, json=data, headers=headers(identities)).status_code == 422
    assert (
        client.patch(
            route,
            json=dict(data, reason="Theo yêu cầu KH"),
            headers=headers(identities),
        ).status_code
        == 200
    )
    rows = [
        s.to_dict()
        for s in db.collection("auditEvents").where("targetId", "==", "test-customer").stream()
    ]
    audit = next(r for r in rows if r["action"] == "OFFICER_PROFILE_UPDATE")
    assert audit["actorUid"] == "test-officer" and audit["changedFields"] == ["contactAddress"]


@pytest.mark.parametrize(
    "field",
    [
        "displayName",
        "phone",
        "identityType",
        "role",
        "balanceVnd",
        "uid",
        "kycStatus",
        "identityNumber",
        "dateOfBirth",
        "email",
        "status",
    ],
)
def test_a06_forbidden_fields(emulator, identities, field):
    client, _, db = emulator
    before = db.collection("users").document("test-customer").get().to_dict()
    for path, role, extra in [
        ("/api/v1/me", "customer", {}),
        ("/api/v1/officer/customers/test-customer", "officer", {"reason": "Customer request"}),
    ]:
        r = client.patch(
            path,
            headers=headers(identities, role),
            json=dict(version=before.get("version", 0), **extra, **{field: "ATTACK"}),
        )
        assert r.status_code == 422
    assert db.collection("users").document("test-customer").get().to_dict() == before


def test_phone_login_custom_token_and_unique_mapping(emulator, identities):
    client, _, _ = emulator
    p = payload()
    created = client.post("/api/v1/officer/customers", json=p, headers=headers(identities))
    assert created.status_code == 200, created.text
    uid = created.json()["desiredUid"]
    normalized = "+84" + p["phone"][1:]
    r = client.post("/api/v1/auth/login", json={"phone": normalized, "password": p["password"]})
    assert r.status_code == 200, r.text
    assert set(r.json()) == {"customToken"} and r.headers["cache-control"] == "no-store"
    exchange = httpx.post(
        "http://"
        + os.environ["FIREBASE_AUTH_EMULATOR_HOST"]
        + "/identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=emulator-key",
        json={"token": r.json()["customToken"], "returnSecureToken": True},
        timeout=10,
    )
    assert exchange.status_code == 200
    me = client.get("/me", headers={"Authorization": "Bearer " + exchange.json()["idToken"]})
    assert me.status_code == 200 and me.json()["uid"] == uid and me.json()["phone"] == normalized
    duplicate = dict(payload(), phone=normalized)
    assert (
        client.post(
            "/api/v1/officer/customers",
            json=duplicate,
            headers=headers(identities),
        ).json()["code"]
        == "PHONE_ALREADY_EXISTS"
    )
    bad = client.post(
        "/api/v1/auth/login",
        json={"phone": normalized, "password": "wrong-password"},
    )
    missing = client.post(
        "/api/v1/auth/login",
        json={"phone": "0999999999", "password": "wrong-password"},
    )
    assert bad.status_code == missing.status_code == 401
    assert bad.json()["code"] == missing.json()["code"] == "LOGIN_REQUIRED"


def test_password_reset_requires_mail_action_code_and_hides_matches(emulator, identities):
    client, _, _ = emulator
    p = payload()
    assert (
        client.post("/api/v1/officer/customers", json=p, headers=headers(identities)).status_code
        == 200
    )
    body = {key: p[key] for key in ("phone", "displayName", "identityType", "identityNumber")}
    wrong = client.post(
        "/api/v1/auth/password-reset",
        json=dict(body, identityNumber="000000000099"),
    )
    matched = client.post("/api/v1/auth/password-reset", json=body)
    assert wrong.status_code == matched.status_code == 200
    assert wrong.json() == matched.json() == {"code": "RESET_INSTRUCTIONS_IF_MATCHED"}
    base = "http://" + os.environ["FIREBASE_AUTH_EMULATOR_HOST"]
    codes = httpx.get(
        base + "/emulator/v1/projects/demo-monebank-test/oobCodes",
        timeout=10,
    ).json()["oobCodes"]
    action = next(
        row
        for row in codes
        if row["email"] == p["email"] and row["requestType"] == "PASSWORD_RESET"
    )
    changed = httpx.post(
        base + "/identitytoolkit.googleapis.com/v1/accounts:resetPassword?key=emulator-key",
        json={"oobCode": action["oobCode"], "newPassword": "changed-emulator-only-456!"},
        timeout=10,
    )
    assert changed.status_code == 200
    assert login(p["email"], p["password"]).status_code == 400
    again = client.post(
        "/api/v1/auth/login",
        json={"phone": p["phone"], "password": "changed-emulator-only-456!"},
    )
    assert again.status_code == 200


def test_birthday_vietnam_date_and_replay(emulator, identities, monkeypatch):
    from datetime import datetime, timezone

    client, _, db = emulator
    monkeypatch.setattr(
        customer_service,
        "now",
        lambda: datetime(2026, 10, 26, 18, tzinfo=timezone.utc),
    )
    ref = db.collection("users").document("test-customer")
    ref.update({"dateOfBirth": "2000-10-27"})
    first = client.post("/api/v1/me/birthday-greeting", headers=headers(identities, "customer"))
    replay = client.post("/api/v1/me/birthday-greeting", headers=headers(identities, "customer"))
    assert first.status_code == replay.status_code == 200
    assert first.json() == replay.json() and first.json()["eventId"] == "birthday-2026"
    assert ref.get().to_dict()["lastBirthdayGreetingYear"] == 2026
    ref.update({"dateOfBirth": "2000-02-29"})
    assert (
        client.post("/api/v1/me/birthday-greeting", headers=headers(identities, "customer")).json()[
            "eventId"
        ]
        == ""
    )


def test_phone_rate_limit_is_durable(emulator):
    from backend.security import rate_limit
    from fastapi import HTTPException

    db = emulator[2]
    action = "test-login-" + uuid4().hex
    rate_limit(db, "test-key", "test-peer", action, limit=1)
    with pytest.raises(HTTPException) as denied:
        rate_limit(db, "test-key", "test-peer", action, limit=1)
    assert denied.value.status_code == 429


def test_explicit_phone_migration_dry_run_and_idempotency(emulator):
    import subprocess
    import sys

    client, firebase_app, db = emulator
    uid = "migration-" + uuid4().hex
    email = uid + "@test.invalid"
    password = "isolated-migration-password!"
    auth.create_user(uid=uid, email=email, password=password, app=firebase_app)
    profile = db.collection("users").document(uid)
    original = {"role": "CUSTOMER", "status": "ACTIVE", "version": 3, "kycStatus": "NOT_SUBMITTED"}
    profile.set(original)
    phone = payload()["phone"]
    command = [
        sys.executable,
        "-m",
        "backend.seed",
        "--mode",
        "emulator",
        "--project",
        "demo-monebank-test",
        "--confirm-project",
        "demo-monebank-test",
        "--uid",
        uid,
        "--confirm-uid",
        uid,
        "--expected-email",
        email,
        "--login-phone",
        phone,
        "--display-name",
        "Migration Demo",
        "--date-of-birth",
        "2000-01-15",
        "--identity-number",
        "000000000003",
    ]

    def run(*extra):
        result = subprocess.run(command + list(extra), capture_output=True, text=True, timeout=30)
        assert result.returncode == 0, "Migration command failed"
        return result.stdout.strip()

    assert run() == "DRY_RUN"
    assert profile.get().to_dict() == original
    assert run("--apply") == "MIGRATED"
    migrated = profile.get().to_dict()
    assert migrated["version"] == 4 and migrated["role"] == original["role"]
    assert run("--apply") == "ALREADY_MIGRATED"
    assert profile.get().to_dict() == migrated
    response = client.post("/api/v1/auth/login", json={"phone": phone, "password": password})
    assert response.status_code == 200


def test_a04_a05_and_validation(emulator, identities):
    client = emulator[0]
    kh = headers(identities, "customer")
    for method, route, body in [
        ("post", "/api/v1/officer/customers", payload()),
        (
            "patch",
            "/api/v1/officer/customers/test-officer",
            dict(version=0, displayName="X", reason="Some reason"),
        ),
        (
            "post",
            "/api/v1/officer/customers/test-officer/accounts",
            dict(requestId=uuid4().hex, type="CHECKING"),
        ),
    ]:
        assert getattr(client, method)(route, headers=kh, json=body).status_code == 403
    assert client.get("/api/v1/me?uid=test-officer", headers=kh).json()["uid"] == "test-customer"
    assert client.get("/api/v1/users/test-officer", headers=kh).status_code == 404
    for body in ({"version": 0}, {"version": 0, "phone": None}, {"version": 0, "phone": "abc"}):
        assert client.patch("/api/v1/me", headers=kh, json=body).status_code == 422
    bad = dict(payload(), password="short")
    r = client.post("/api/v1/officer/customers", json=bad, headers=headers(identities))
    assert r.status_code == 422 and "short" not in r.text


def test_a04_two_customers_and_approved_identity_are_isolated(emulator, identities):
    client, _, db = emulator
    p = payload()
    result = client.post("/api/v1/officer/customers", json=p, headers=headers(identities)).json()
    uid = result["desiredUid"]
    profile = db.collection("users").document(uid)
    profile.update(
        {
            "kycStatus": "APPROVED",
            "identityNumber": "SYNTHETIC_APPROVED_ID",
            "dateOfBirth": "2000-01-01",
        }
    )
    before = profile.get().to_dict()
    a = headers(identities, "customer")
    b = {"Authorization": "Bearer " + login(p["email"], p["password"]).json()["idToken"]}
    assert client.get("/api/v1/accounts/" + result["accountId"], headers=a).status_code == 404
    assert result["accountId"] not in [
        v["id"] for v in client.get("/api/v1/accounts", headers=a).json()["accounts"]
    ]
    assert client.get("/api/v1/accounts/" + result["accountId"], headers=b).status_code == 200
    assert client.get("/api/v1/me", params={"uid": uid}, headers=a).json()["uid"] == "test-customer"
    assert (
        client.patch(
            "/api/v1/officer/customers/" + uid,
            json=dict(version=0, displayName="Attack", reason="Fake reason"),
            headers=a,
        ).status_code
        == 403
    )
    for field in ("identityNumber", "dateOfBirth", "kycStatus", "role"):
        assert (
            client.patch("/api/v1/me", json={"version": 0, field: "CHANGED"}, headers=b).status_code
            == 422
        )
    assert profile.get().to_dict() == before
    assert (
        client.get("/api/v1/officer/provisioning/" + p["requestId"], headers=b).status_code == 403
    )


def test_exact_search_supports_session_only_legacy_profile_without_writing(emulator, identities):
    client, _, db = emulator
    ref = db.collection("users").document("test-customer")
    before = ref.get().to_dict()
    try:
        ref.set({"role": "CUSTOMER", "status": "ACTIVE"})
        response = client.get(
            "/api/v1/officer/customers",
            params={"query": "customer@test.invalid"},
            headers=headers(identities),
        )
        assert response.status_code == 200
        assert response.json()["customers"][0]["uid"] == "test-customer"
        assert response.json()["customers"][0]["email"] == "customer@test.invalid"
        assert ref.get().to_dict() == {"role": "CUSTOMER", "status": "ACTIVE"}
        assert (
            client.get(
                "/api/v1/officer/customers",
                params={"query": "missing-profile@test.invalid"},
                headers=headers(identities),
            ).json()["customers"]
            == []
        )
    finally:
        ref.set(before)
