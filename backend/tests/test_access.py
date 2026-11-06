import os
import time

from firebase_admin import auth
import httpx
import jwt
import pytest

from backend.config import Settings


def headers(token):
    return {"Authorization": "Bearer " + token}


def test_missing_and_invalid_token(emulator):
    client, _, _ = emulator
    for value in ({}, headers("invalid"), {"Authorization": "Basic invalid"}):
        assert client.get("/me", headers=value).status_code == 401


def test_me_uses_database_role_and_verified_uid(emulator, identities):
    client, _, _ = emulator
    response = client.get(
        "/me?uid=test-officer&role=OFFICER",
        headers=headers(identities["customer"]),
    )
    assert response.json() == {
        "uid": "test-customer",
        "role": "CUSTOMER",
        "status": "ACTIVE",
        "displayName": "Người dùng thử customer",
        "phone": "+84900000001",
    }
    assert response.headers["Cache-Control"] == "no-store"


def test_officer_guard(emulator, identities):
    client, _, _ = emulator
    assert client.get("/officer/check", headers=headers(identities["customer"])).status_code == 403
    assert client.get("/officer/check", headers=headers(identities["officer"])).status_code == 200


@pytest.mark.parametrize("label", ["locked", "invalid-role", "missing-role", "missing-profile"])
def test_ungranted_profiles_denied(emulator, identities, label):
    assert emulator[0].get("/me", headers=headers(identities[label])).status_code == 403


def test_disabled_auth_user_denied(emulator, identities):
    assert emulator[0].get("/me", headers=headers(identities["disabled"])).status_code == 401


@pytest.mark.parametrize(
    "change",
    [
        {"exp": 1},
        {"exp": "invalid"},
        {"iat": 9999999999},
        {"auth_time": 9999999999},
        {"aud": "another-project"},
        {"iss": "https://securetoken.google.com/another-project"},
    ],
)
def test_expired_or_wrong_project_token(emulator, identities, change):
    claims = jwt.decode(identities["customer"], options={"verify_signature": False})
    claims.update(change)
    token = jwt.encode(claims, key="", algorithm="none")
    # Unsigned tokens are only valid in explicit Auth emulator mode.
    assert emulator[0].get("/me", headers=headers(token)).status_code == 401


def test_revoked_token_denied(emulator, identities):
    auth.revoke_refresh_tokens("test-customer", app=emulator[1])
    user = auth.get_user("test-customer", app=emulator[1])
    claims = jwt.decode(identities["customer"], options={"verify_signature": False})
    claims["auth_time"] = int(user.tokens_valid_after_timestamp / 1000) - 10
    token = jwt.encode(claims, key="", algorithm="none")
    assert emulator[0].get("/me", headers=headers(token)).status_code == 401


@pytest.mark.parametrize(
    "field,offset,expected",
    [
        ("iat", 1, 200),
        ("auth_time", 1, 200),
        ("iat", 7, 401),
        ("auth_time", 7, 401),
        ("exp", -1, 401),
    ],
)
def test_timestamp_skew_is_bounded(emulator, identities, field, offset, expected):
    claims = jwt.decode(identities["officer"], options={"verify_signature": False})
    claims[field] = int(time.time()) + offset
    token = jwt.encode(claims, key="", algorithm="none")
    assert emulator[0].get("/me", headers=headers(token)).status_code == expected


def test_client_rules_deny_read_write_and_query(emulator, identities):
    base = (
        "http://"
        + os.environ["FIRESTORE_EMULATOR_HOST"]
        + "/v1/projects/demo-monebank-test/databases/(default)/documents/users"
    )
    for token in (None, identities["customer"], identities["officer"]):
        authorization = headers(token) if token else {}
        with httpx.Client(headers=authorization, timeout=10) as client:
            assert client.get(base + "/test-customer").status_code == 403
            assert client.get(base).status_code == 403
            assert (
                client.patch(
                    base + "/test-customer",
                    json={"fields": {"role": {"stringValue": "OFFICER"}}},
                ).status_code
                == 403
            )
    assert (
        emulator[2].collection("users").document("test-customer").get().to_dict()["role"]
        == "CUSTOMER"
    )


def test_health_is_liveness_only(emulator):
    response = emulator[0].get("/health")
    assert response.json() == {"status": "ok"}


def test_profile_rechecked_on_every_request(emulator, identities):
    client, _, db = emulator
    ref = db.collection("users").document("test-officer")
    try:
        assert (
            client.get("/officer/check", headers=headers(identities["officer"])).status_code == 200
        )
        ref.update({"role": "CUSTOMER"})
        assert (
            client.get("/officer/check", headers=headers(identities["officer"])).status_code == 403
        )
        ref.update({"status": "LOCKED"})
        assert client.get("/me", headers=headers(identities["officer"])).status_code == 403
    finally:
        ref.set({"role": "OFFICER", "status": "ACTIVE"})


def test_no_client_profile_mutation_endpoint(emulator, identities):
    client, _, db = emulator
    before = db.collection("users").document("test-customer").get().to_dict()
    for path in ("/me", "/users/test-officer", "/officer/check"):
        response = client.patch(
            path,
            headers=headers(identities["customer"]),
            json={
                "uid": "test-officer",
                "role": "OFFICER",
                "balance": 900000,
                "kycStatus": "APPROVED",
            },
        )
        assert response.status_code in {404, 405}
    assert db.collection("users").document("test-customer").get().to_dict() == before


def test_bootstrap_officer_local_explicit_target(emulator):
    from backend.seed import bootstrap_officer

    # The CLI owns a separate process/app in normal use; use a distinct named app here.
    from unittest.mock import patch
    from firebase_admin import initialize_app, firestore
    from backend.database import _EmulatorCredential

    settings = Settings.from_env()
    _, app, db = emulator
    uid = "test-bootstrap-officer"
    try:
        auth.get_user(uid, app=app)
    except auth.UserNotFoundError:
        auth.create_user(uid=uid, email="bootstrap@test.invalid", app=app)
    ref = db.collection("users").document(uid)
    ref.delete()

    def separate_connection(_):
        other = initialize_app(
            _EmulatorCredential(),
            {"projectId": settings.project_id},
            name="bootstrap-test",
        )
        return other, firestore.client(app=other)

    args = dict(
        settings=settings,
        project=settings.project_id,
        mode="emulator",
        confirm_project=settings.project_id,
        uid=uid,
        confirm_uid=uid,
        expected_email="bootstrap@test.invalid",
    )
    with patch("backend.seed.connect", side_effect=separate_connection):
        with pytest.raises(ValueError):
            bootstrap_officer(**{**args, "confirm_project": "wrong-target"}, apply=True)
        assert not ref.get().exists
        assert bootstrap_officer(**args) == "DRY_RUN"
        assert not ref.get().exists
        with pytest.raises(ValueError):
            bootstrap_officer(**{**args, "expected_email": "wrong@test.invalid"}, apply=True)
        assert bootstrap_officer(**args, apply=True) == "CREATED"
        assert bootstrap_officer(**args, apply=True) == "ALREADY_PROVISIONED"
        ref.set({"role": "CUSTOMER", "status": "LOCKED"})
        with pytest.raises(ValueError):
            bootstrap_officer(**args, apply=True)
        assert ref.get().to_dict() == {"role": "CUSTOMER", "status": "LOCKED"}
    ref.delete()


@pytest.mark.parametrize(
    "role,status", [("CUSTOMER", "ACTIVE"), ("OFFICER", "ACTIVE"), ("CUSTOMER", "LOCKED")]
)
def test_selected_client_profile_migration_is_whitelisted_and_idempotent(emulator, role, status):
    from unittest.mock import patch
    from backend.seed import migrate_client_profile
    from backend.services.customer_service import client_profile

    _, app, db = emulator
    uid = "view-migration-" + role.lower() + "-" + status.lower()
    email = uid + "@test.invalid"
    try:
        auth.get_user(uid, app=app)
    except auth.UserNotFoundError:
        auth.create_user(uid=uid, email=email, app=app)
    original = dict(
        role=role,
        status=status,
        identityNumber="000000000123",
        version=3,
        encryptedTotpSecret="private-fixture",
        password="never-copy",
    )
    source = db.collection("users").document(uid)
    view = db.collection("clientProfiles").document(uid)
    source.set(original)
    view.set({"identityNumber": "stale-private-fixture"})
    settings = Settings.from_env()
    options = dict(
        settings=settings,
        project=settings.project_id,
        mode=settings.mode,
        confirm_project=settings.project_id,
        uid=uid,
        confirm_uid=uid,
        expected_email=email,
    )

    # The CLI normally owns its connection. Keep this fixture connection alive for assertions.
    with patch("backend.seed.connect", return_value=(app, db)), patch(
        "backend.seed.delete_app"
    ), patch.object(db, "close"):
        dry = migrate_client_profile(**options)
        assert dry["result"] == "DRY_RUN" and dry["selectedCount"] == dry["changedCount"] == 1
        assert view.get().to_dict() == {"identityNumber": "stale-private-fixture"}
        assert "identityNumber" in dry["changedFields"] and "password" not in dry["changedFields"]
        assert migrate_client_profile(**options, apply=True)["result"] == "APPLIED"
        assert migrate_client_profile(**options, apply=True)["result"] == "UNCHANGED"
        for changed in (
            {"confirm_uid": "other"},
            {"confirm_project": "other"},
            {"expected_email": "other@test.invalid"},
        ):
            with pytest.raises(ValueError):
                migrate_client_profile(**(options | changed), apply=True)
        source.update({"role": "ADMIN"})
        with pytest.raises(ValueError):
            migrate_client_profile(**options, apply=True)
        source.set(original)
    assert view.get().to_dict() == client_profile(uid, original)
    assert len(view.get().to_dict()) == 12
    assert source.get().to_dict() == original
    assert not auth.get_user(uid, app=app).disabled


def test_profile_and_view_rollback_together(emulator):
    from backend.services.customer_service import patch_profile, client_profile
    from backend.schemas import ContactPatch
    from unittest.mock import patch
    from google.api_core.exceptions import ServiceUnavailable
    from google.cloud.firestore_v1.transaction import Transaction

    db = emulator[2]
    uid = "view-atomic-profile"
    source = db.collection("users").document(uid)
    view = db.collection("clientProfiles").document(uid)
    original = dict(role="CUSTOMER", status="ACTIVE", version=0, contactAddress="Before")
    source.set(original)
    view.set(client_profile(uid, original))
    payload = ContactPatch(version=0, contactAddress="After")
    with patch.object(Transaction, "_commit", side_effect=ServiceUnavailable("fixture outage")):
        with pytest.raises(ServiceUnavailable):
            patch_profile(db, uid, uid, payload)
    assert source.get().to_dict() == original
    assert view.get().to_dict() == client_profile(uid, original)
    patch_profile(db, uid, uid, payload)
    assert view.get().to_dict() == client_profile(uid, source.get().to_dict())
    assert view.get().to_dict()["version"] == 1


def test_refreshed_issue_time_does_not_grant_recent_login():
    from backend.security import require_recent
    from fastapi import HTTPException

    with pytest.raises(HTTPException) as denied:
        require_recent(
            dict(role="CUSTOMER", auth_time=int(time.time()) - 600, iat=int(time.time()))
        )
    assert denied.value.detail == "RECENT_LOGIN_REQUIRED"


@pytest.mark.parametrize(
    "mode,project,auth_host,db_host",
    [
        ("cloud", "demo-test", "", ""),
        ("cloud", "real-project", "127.0.0.1:9099", "127.0.0.1:8080"),
        ("emulator", "real-project", "127.0.0.1:9099", "127.0.0.1:8080"),
        ("emulator", "demo-test", "", "127.0.0.1:8080"),
        ("emulator", "demo-test", "remote.example:9099", "127.0.0.1:8080"),
        ("emulator", "demo-test", "http://127.0.0.1:9099", "127.0.0.1:8080"),
        ("cloud", "", "", ""),
    ],
)
def test_config_fails_closed(monkeypatch, mode, project, auth_host, db_host):
    for key, value in {
        "MONEBANK_MODE": mode,
        "FIREBASE_PROJECT_ID": project,
        "FIREBASE_AUTH_EMULATOR_HOST": auth_host,
        "FIRESTORE_EMULATOR_HOST": db_host,
    }.items():
        monkeypatch.setenv(key, value)
    with pytest.raises((RuntimeError, ValueError)):
        Settings.from_env()
