"""M3 contract tests against the existing isolated Firebase test identities."""

import base64
import os
from datetime import timedelta
from pathlib import Path
from uuid import uuid4

import cv2
import numpy as np
import pytest

from backend.services import kyc_service
from backend.services.account_service import account_data

QA = Path(__file__).resolve().parents[3] / "AI-chat" / "qa"


def auth(identities, role):
    return {"Authorization": "Bearer " + identities[role]}


def encoded(path):
    if not path.is_file():
        pytest.skip("Requires the M0 consented/public demo fixtures outside Git")
    return base64.b64encode(path.read_bytes()).decode("ascii")


def test_kyc_image_validation_and_model(monkeypatch):
    with pytest.raises(kyc_service.HTTPException, match="KYC_IMAGE_TYPE"):
        kyc_service.decode(base64.b64encode(b"untrusted file"))
    with pytest.raises(kyc_service.HTTPException, match="KYC_IMAGE_SIZE"):
        kyc_service.decode(base64.b64encode(bytes(kyc_service.MAX_IMAGE + 1)))
    with pytest.raises(kyc_service.HTTPException, match="KYC_IMAGE_INVALID"):
        kyc_service.decode(base64.b64encode(b"\xff\xd8\xff"))
    monkeypatch.delenv("KYC_MODEL_DIR", raising=False)
    blank = np.zeros((240, 240, 3), dtype=np.uint8)
    with pytest.raises(kyc_service.HTTPException, match="KYC_MODEL_UNAVAILABLE"):
        kyc_service.compare(blank, blank)


@pytest.mark.parametrize("mode,enabled,expected", [
    ("cloud", "true", True), ("emulator", "true", True),
    ("cloud", "false", False), ("emulator", "false", False),
    ("unknown", "true", False),
])
def test_liveness_explicit_configuration_for_local_cloud_demo(monkeypatch, mode, enabled, expected):
    from backend.config import kyc_liveness_required
    monkeypatch.setenv("MONEBANK_MODE", mode)
    monkeypatch.setenv("KYC_LIVENESS_REQUIRED", enabled)
    assert kyc_liveness_required() is expected


@pytest.fixture
def faces(monkeypatch):
    models = os.environ.get("KYC_TEST_MODEL_DIR")
    if not models:
        pytest.skip("Set KYC_TEST_MODEL_DIR to the verified M0 models")
    monkeypatch.setenv("KYC_MODEL_DIR", models)
    return [encoded(QA / name) for name in ("david1.jpg", "david2.jpg", "messi5.jpg")]


def test_kyc_real_face_comparison(faces):
    first, second, other = map(kyc_service.decode, faces)
    blank = np.zeros_like(first)
    kyc_service.compare(first, second)
    for image, code in (
        (other, "KYC_FACE_MISMATCH"),
        (blank, "KYC_NO_FACE"),
        (np.concatenate((first, first), axis=1), "KYC_MULTIPLE_FACES"),
    ):
        with pytest.raises(kyc_service.HTTPException, match=code):
            kyc_service.compare(first, image)


def test_liveness_challenge_binding_and_review(emulator, identities, faces, monkeypatch, tmp_path):
    client, _, db = emulator
    monkeypatch.setenv("KYC_LIVENESS_REQUIRED", "true")
    monkeypatch.setenv("KYC_EVIDENCE_DIR", str(tmp_path))
    monkeypatch.setattr(kyc_service, "load_pose_model", lambda: None)
    owner = auth(identities, "customer")
    officer = auth(identities, "officer")
    uid = "test-customer"
    owner_url = "/api/v1/kyc"
    officer_url = f"/api/v1/officer/kyc/customers/{uid}"
    profile = db.collection("users").document(uid)
    view = db.collection("clientProfiles").document(uid)
    actor_record = kyc_service.challenge_ref(db, uid, uid)
    officer_record = kyc_service.challenge_ref(db, "test-officer", uid)
    original_profile = profile.get().to_dict()
    original_view = view.get().to_dict()
    case_id = None
    plain = dict(version=0, reference=faces[0], selfie=faces[1])

    def challenge(path, headers):
        result = client.post(path + "/liveness/challenges", headers=headers, json={"version": 0})
        assert result.status_code == 200, result.text
        data = result.json()
        assert len(set(data["directions"])) == 2
        return data

    try:
        assert client.get(owner_url, headers=owner).json()["livenessRequired"] is True
        assert client.post(owner_url, headers=owner, json=plain).status_code == 422
        first = challenge(owner_url, owner)
        replacement = challenge(owner_url, owner)
        assisted = challenge(officer_url, officer)
        frames = ["YQ==", "Yg==", "Yw==", "ZA=="]
        stale = dict(plain, challengeId=first["challengeId"], poseFrames=frames)
        assert client.post(owner_url, headers=owner, json=stale).status_code == 409
        wrong_actor = dict(stale, challengeId=assisted["challengeId"])
        assert client.post(owner_url, headers=owner, json=wrong_actor).status_code == 409
        actor_record.update({"expiresAt": kyc_service.now() - timedelta(seconds=1)})
        expired = dict(stale, challengeId=replacement["challengeId"])
        assert client.post(owner_url, headers=owner, json=expired).status_code == 409

        def fixture_pose(images, selfie, directions):
            assert images == frames
            assert selfie.ndim == 3
            assert directions == assisted["directions"]

        monkeypatch.setattr(kyc_service, "verify_pose_frames", fixture_pose)
        submitted = client.post(officer_url, headers=officer, json=wrong_actor)
        assert submitted.status_code == 200, submitted.text
        case = submitted.json()
        case_id = case["caseId"]
        assert case["status"] == "PENDING_REVIEW"
        assert officer_record.get().get("used") is True
        assert client.post(officer_url, headers=officer, json=wrong_actor).status_code == 409
        assert client.get(owner_url, headers=owner).json()["caseId"] == case_id
        assert (db.collection("kycCases").document(case_id).get().get("livenessAlgorithm")
                == kyc_service.LIVENESS_ALGORITHM)
        reviewed = client.post(f"/api/v1/officer/kyc/{case_id}/review", headers=officer,
                               json=dict(version=case["version"], decision="APPROVED",
                                         reason="Đã đối chiếu ảnh demo"))
        assert reviewed.status_code == 200
        assert reviewed.json()["status"] == "APPROVED"
    finally:
        profile.set(original_profile)
        view.set(original_view)
        actor_record.delete()
        officer_record.delete()
        if case_id:
            db.collection("kycCases").document(case_id).delete()


def test_kyc_submission_review_evidence_and_proof(
    emulator, identities, faces, monkeypatch, tmp_path, request
):
    client, _, db = emulator
    monkeypatch.setenv("KYC_EVIDENCE_DIR", str(tmp_path))
    owner = auth(identities, "customer")
    other = auth(identities, "space-password")
    officer = auth(identities, "officer")
    uid = "test-customer"
    pending = db.collection("accounts").document(uuid4().hex)
    locked = db.collection("accounts").document(uuid4().hex)
    profile_ref = db.collection("users").document(uid)
    view_ref = db.collection("clientProfiles").document(uid)
    original_profile = profile_ref.get().to_dict()
    original_view = view_ref.get().to_dict()
    pending.set(account_data(uid, "CHECKING", "100000000001"))
    locked.set(dict(account_data(uid, "SAVING", "100000000002"), status="LOCKED"))

    def restore():
        pending.delete()
        locked.delete()
        profile_ref.set(original_profile)
        view_ref.set(original_view)

    request.addfinalizer(restore)
    body = dict(version=0, reference=faces[0], selfie=faces[1])
    submitted = client.post("/api/v1/kyc", headers=owner, json=body)
    assert submitted.status_code == 200, submitted.text
    case = submitted.json()
    assert case["status"] == "PENDING_REVIEW"
    case_id = case["caseId"]
    assert client.post("/api/v1/kyc", headers=owner, json=body).status_code == 409
    assert pending.get().get("status") == "KYC_PENDING"

    image_url = f"/api/v1/kyc/cases/{case_id}/images/selfie"
    assert client.get(image_url).status_code == 401
    assert client.get(image_url, headers=other).status_code == 404
    for headers in (owner, officer):
        image = client.get(image_url, headers=headers)
        assert image.status_code == 200
        assert image.headers["cache-control"] == "no-store"
        assert set(image.json()) == {"image"}
    assert client.get("/api/v1/officer/kyc", headers=owner).status_code == 403
    queue = client.get("/api/v1/officer/kyc", headers=officer).json()["cases"]
    assert case_id in {row["caseId"] for row in queue}
    review_url = f"/api/v1/officer/kyc/{case_id}/review"
    review = dict(version=case["version"], decision="REJECTED", reason="Cần chụp lại")
    assert client.post(review_url, headers=owner, json=review).status_code == 403
    assert client.post(review_url, headers=officer, json=dict(review, version=0)).status_code == 409
    rejected = client.post(review_url, headers=officer, json=review)
    assert rejected.status_code == 200, rejected.text
    assert pending.get().get("status") == "KYC_PENDING"
    rejected = rejected.json()
    assisted_url = f"/api/v1/officer/kyc/customers/{uid}"
    assert client.get(assisted_url, headers=owner).status_code == 403
    assisted = client.post(
        assisted_url, headers=officer, json=dict(body, version=rejected["version"])
    )
    assert assisted.status_code == 200, assisted.text
    case = assisted.json()
    review_url = f"/api/v1/officer/kyc/{case['caseId']}/review"
    review = dict(version=case["version"], decision="APPROVED", reason="Đã đối chiếu ảnh demo")
    approved = client.post(review_url, headers=officer, json=review)
    assert approved.status_code == 200, approved.text
    assert client.post(review_url, headers=officer, json=review).status_code == 409
    approved = approved.json()
    assert pending.get().get("status") == "ACTIVE"
    assert locked.get().get("status") == "LOCKED"
    assert db.collection("clientProfiles").document(uid).get().get("kycStatus") == "APPROVED"
    assert "reference" not in db.collection("kycCases").document(case["caseId"]).get().to_dict()
    events = [
        row.to_dict()
        for row in db.collection("auditEvents")
        .where(filter=kyc_service.FieldFilter("caseId", "==", case["caseId"]))
        .stream()
    ]
    assert {row["action"] for row in events} == {"KYC_SUBMIT", "KYC_APPROVED"}
    assert {row["actorUid"] for row in events} == {"test-officer"}
    assert any(row["reason"] == "OFFICER_ASSISTED" for row in events)

    operation = db.collection("operations").document(uuid4().hex)
    operation.set(
        dict(
            ownerUid=uid,
            payloadHash="fixture-payload",
            requiresBiometric=True,
            state="AWAITING_AUTH",
            expiresAt=kyc_service.now() + timedelta(minutes=5),
        )
    )
    proof_url = f"/api/v1/operations/{operation.id}/biometric-proof"
    assert client.post(proof_url, headers=other, json={"selfie": faces[0]}).status_code == 404
    issued = client.post(proof_url, headers=owner, json={"selfie": faces[0]})
    assert issued.status_code == 200, issued.text
    proof = db.collection("biometricProofs").document(issued.json()["proofId"]).get().to_dict()
    op = dict(operation.get().to_dict(), id=operation.id)
    stamp = kyc_service.now()
    assert kyc_service.valid_proof(proof, op, uid, approved["version"], stamp)
    assert not kyc_service.valid_proof(proof, op, uid, approved["version"] + 1, stamp)
    assert not kyc_service.valid_proof(
        proof, dict(op, payloadHash="changed"), uid, approved["version"], stamp
    )
    assert not kyc_service.valid_proof(proof, dict(op, id="other"), uid, approved["version"], stamp)
    assert not kyc_service.valid_proof(
        proof, op, uid, approved["version"], stamp + timedelta(minutes=3)
    )
    assert not kyc_service.valid_proof(
        dict(proof, consumedAt=stamp), op, uid, approved["version"], stamp
    )


def test_totp_routes_recover_without_disclosing_pending_secret(emulator, identities, monkeypatch):
    import pyotp
    from cryptography.fernet import Fernet

    client, _, db = emulator
    key = Fernet.generate_key().decode()
    monkeypatch.setenv("TOTP_ENCRYPTION_KEY", key)
    owner = auth(identities, "space-password")
    status_url = "/api/v1/security/totp"
    factor = db.collection("securityFactors").document("test-space-password")
    try:
        assert client.get(status_url, headers=auth(identities, "officer")).status_code == 403
        first = client.post(status_url + "/enroll", headers=owner, json={})
        assert first.status_code == 200
        assert first.headers["cache-control"] == "no-store"
        pending = client.get(status_url, headers=owner).json()
        assert set(pending) == {"confirmed", "enrolled", "lockedUntil", "enrollmentVersion"}
        recovered = client.post(
            status_url + "/enroll",
            headers=owner,
            json={"replaceVersion": pending["enrollmentVersion"]},
        )
        assert recovered.status_code == 200
        setup = recovered.json()
        assert setup["enrollmentVersion"] != pending["enrollmentVersion"]
        totp = pyotp.parse_uri(setup["otpauthUri"])
        assert totp.secret != pyotp.parse_uri(first.json()["otpauthUri"]).secret
        assert totp.secret not in str(factor.get().to_dict())
        activate = status_url + "/activate"
        assert client.post(activate, headers=owner, json={"otpCode": totp.now()}).status_code == 422
        payload = {"otpCode": totp.now(), "enrollmentVersion": setup["enrollmentVersion"]}
        assert client.post(activate, headers=owner, json=payload).json() == {"confirmed": True}
        assert client.post(activate, headers=owner, json=payload).status_code == 409
        assert client.get(status_url, headers=owner).json()["enrollmentVersion"] is None
        assert (
            client.post(
                status_url + "/enroll",
                headers=owner,
                json={"replaceVersion": setup["enrollmentVersion"]},
            ).status_code
            == 409
        )
    finally:
        factor.delete()


@pytest.fixture
def renewal_case(emulator, identities, faces, monkeypatch, tmp_path):
    client, _, db = emulator
    monkeypatch.setenv("KYC_EVIDENCE_DIR", str(tmp_path))
    monkeypatch.setenv("KYC_LIVENESS_REQUIRED", "false")
    uid = "test-customer"
    profile = db.document("users/" + uid)
    view = db.document("clientProfiles/" + uid)
    factor = db.document("securityFactors/" + uid)
    saved = [(ref, ref.get().to_dict()) for ref in (profile, view, factor)]
    account = db.collection("accounts").document(uuid4().hex)
    account.set(dict(account_data(uid, "CHECKING", "100000009876"), status="ACTIVE", balanceVnd=1234567))
    factor.set(dict(method="SMART_OTP", confirmed=True, fixtureMarker=uuid4().hex))
    profile.update(dict(kycStatus="NOT_SUBMITTED", kycVersion=0, kycCaseId=None))
    owner, officer = auth(identities, "customer"), auth(identities, "officer")
    try:
        response = client.post("/api/v1/kyc", headers=owner,
                               json=dict(version=0, reference=faces[0], selfie=faces[1]))
        assert response.status_code == 200, response.text
        old = response.json()
        response = client.post(f"/api/v1/officer/kyc/{old['caseId']}/review", headers=officer,
                               json=dict(version=old["version"], decision="APPROVED", reason="Fixture approved for renewal"))
        assert response.status_code == 200, response.text
        yield client, db, owner, officer, response.json(), account, factor
    finally:
        account.delete()
        for ref, data in saved:
            if data is None: ref.delete()
            else: ref.set(data)


def test_kyc_renewal_preserves_history_factor_money_and_rebinds_proof(renewal_case, faces):
    client, db, owner, officer, old, account, factor = renewal_case
    uid = "test-customer"
    old_ref = db.document("kycCases/" + old["caseId"])
    old_data = old_ref.get().to_dict()
    old_image = (kyc_service.evidence_root() / old["caseId"] / "selfie.jpg").read_bytes()
    money_before, factor_before = account.get().to_dict(), factor.get().to_dict()
    operation = db.collection("operations").document(uuid4().hex)
    operation.set(dict(ownerUid=uid, payloadHash=uuid4().hex, requiresBiometric=True,
                       state="AWAITING_AUTH", expiresAt=kyc_service.now() + timedelta(minutes=5)))
    proof_url = f"/api/v1/operations/{operation.id}/biometric-proof"
    issued = client.post(proof_url, headers=owner, json=dict(selfie=faces[1]))
    assert issued.status_code == 200, issued.text
    old_proof = db.document("biometricProofs/" + issued.json()["proofId"]).get().to_dict()
    body = dict(version=old["version"], requestId=uuid4().hex, reason="Update consented KYC images")
    response = client.post("/api/v1/kyc/renew", headers=owner, json=body)
    assert response.status_code == 200, response.text
    draft = response.json()
    assert draft["status"] == "NOT_SUBMITTED" and draft["version"] == old["version"] + 1
    assert client.post("/api/v1/kyc/renew", headers=owner, json=body).json() == draft
    current = db.document("users/" + uid).get().to_dict()
    assert db.document("clientProfiles/" + uid).get().get("kycStatus") == "NOT_SUBMITTED"
    assert current["kycCaseId"] == draft["caseId"]
    assert not kyc_service.valid_proof(old_proof, dict(operation.get().to_dict(), id=operation.id),
                                       uid, current["kycVersion"], kyc_service.now())
    assert client.post(proof_url, headers=owner, json=dict(selfie=faces[1])).status_code == 403
    new_submission = client.post("/api/v1/kyc", headers=owner,
                                 json=dict(version=draft["version"], reference=faces[2], selfie=faces[2]))
    assert new_submission.status_code == 200, new_submission.text
    pending = new_submission.json()
    assert pending["status"] == "PENDING_REVIEW"
    assert db.document("kycCases/" + pending["caseId"]).get().get("previousCaseId") == draft["caseId"]
    # A replay after submitting returns the current case, never the obsolete draft.
    assert client.post("/api/v1/kyc/renew", headers=owner, json=body).json() == pending
    assert client.post(f"/api/v1/officer/kyc/{old['caseId']}/review", headers=officer,
                       json=dict(version=old["version"], decision="APPROVED", reason="Cannot approve obsolete case")).status_code == 409
    approved = client.post(f"/api/v1/officer/kyc/{pending['caseId']}/review", headers=officer,
                           json=dict(version=pending["version"], decision="APPROVED", reason="Reviewed replacement KYC"))
    assert approved.status_code == 200, approved.text
    assert client.post(proof_url, headers=owner, json=dict(selfie=faces[1])).json()["code"] == "KYC_FACE_MISMATCH"
    assert client.post(proof_url, headers=owner, json=dict(selfie=faces[2])).status_code == 200
    assert old_ref.get().to_dict() == old_data
    assert (kyc_service.evidence_root() / old["caseId"] / "selfie.jpg").read_bytes() == old_image
    assert account.get().to_dict() == money_before and factor.get().to_dict() == factor_before
    audits = list(db.collection("auditEvents").where("caseId", "==", draft["caseId"]).stream())
    assert len(audits) == 1 and audits[0].get("action") == "KYC_RENEW"
    operation.delete()


def test_kyc_renewal_permissions_version_recent_login_and_atomic_rollback(renewal_case, identities, monkeypatch):
    from backend import security
    client, db, owner, officer, old, account, factor = renewal_case
    body = dict(version=old["version"], requestId=uuid4().hex, reason="Update consented KYC images")
    url = "/api/v1/kyc/renew"
    assert client.post(url, json=body).status_code == 401
    assert client.post(url, headers=officer, json=body).status_code == 403
    assert client.post(url, headers=auth(identities, "locked"), json=body).status_code == 403
    assert client.post(url, headers=owner, json=dict(body, uid="someone-else")).status_code == 422
    assert client.post(url, headers=owner, json=dict(body, version=old["version"] - 1)).status_code == 409
    with monkeypatch.context() as changed:
        changed.setattr(security, "security_now", lambda: kyc_service.now() + timedelta(minutes=10))
        assert client.post(url, headers=owner, json=body).json()["code"] == "RECENT_LOGIN_REQUIRED"
    refs = [db.document("users/test-customer"), db.document("clientProfiles/test-customer"), account, factor]
    before = [ref.get().to_dict() for ref in refs]
    original_audit = kyc_service.audit
    def unavailable(*args, **kwargs):
        raise kyc_service.HTTPException(503, "FIXTURE_AUDIT_UNAVAILABLE")
    monkeypatch.setattr(kyc_service, "audit", unavailable)
    failed = client.post(url, headers=owner, json=body)
    assert failed.status_code == 503
    assert [ref.get().to_dict() for ref in refs] == before
    monkeypatch.setattr(kyc_service, "audit", original_audit)
    successful = client.post(url, headers=owner, json=body)
    assert successful.status_code == 200, successful.text
    assert client.post(url, headers=owner, json=dict(body, reason="Changed payload same request")).status_code == 409
    assert client.post(url, headers=owner, json=dict(body, requestId=uuid4().hex)).status_code == 409


def test_kyc_renewal_concurrent_requests_create_one_version(renewal_case):
    from concurrent.futures import ThreadPoolExecutor
    from backend.schemas import KycRenewal
    _, db, _, _, old, _, _ = renewal_case
    def attempt(_):
        try:
            return kyc_service.renew(db, "test-customer", KycRenewal(
                version=old["version"], requestId=uuid4().hex, reason="Concurrent renewal fixture"))
        except kyc_service.HTTPException as failure:
            return failure.status_code
    with ThreadPoolExecutor(max_workers=2) as workers:
        results = list(workers.map(attempt, range(2)))
    assert sum(isinstance(result, dict) for result in results) == 1
    assert sum(result == 409 for result in results) == 1
    assert db.document("users/test-customer").get().get("kycVersion") == old["version"] + 1


def test_kyc_renewal_requires_guided_capture_when_enabled(renewal_case, faces, monkeypatch):
    client, db, owner, officer, old, _, _ = renewal_case
    monkeypatch.setenv("KYC_LIVENESS_REQUIRED", "true")
    monkeypatch.setattr(kyc_service, "load_pose_model", lambda: None)
    renewal = client.post("/api/v1/kyc/renew", headers=owner,
                          json=dict(version=old["version"], requestId=uuid4().hex, reason="Update guided capture KYC"))
    assert renewal.status_code == 200, renewal.text
    draft = renewal.json()
    assert draft["livenessRequired"] is True
    plain = dict(version=draft["version"], reference=faces[0], selfie=faces[1])
    assert client.post("/api/v1/kyc", headers=owner, json=plain).json()["code"] == "KYC_LIVENESS_REQUIRED"
    challenge = client.post("/api/v1/kyc/liveness/challenges", headers=owner,
                            json=dict(version=draft["version"]))
    assert challenge.status_code == 200, challenge.text
    challenge = challenge.json()
    assert len(set(challenge["directions"])) == 2
    frames = ["YQ==", "Yg==", "Yw==", "ZA=="]
    def check_fixture_pose(received, selfie, directions):
        assert received == frames and directions == challenge["directions"]
        assert selfie.ndim == 3
    monkeypatch.setattr(kyc_service, "verify_pose_frames", check_fixture_pose)
    body = dict(plain, challengeId=challenge["challengeId"], poseFrames=frames)
    submitted = client.post("/api/v1/kyc", headers=owner, json=body)
    assert submitted.status_code == 200, submitted.text
    pending = submitted.json()
    assert db.document("kycCases/" + pending["caseId"]).get().get("livenessAlgorithm") == kyc_service.LIVENESS_ALGORITHM
    assert client.post("/api/v1/kyc", headers=owner, json=body).status_code == 409
    reviewed = client.post(f"/api/v1/officer/kyc/{pending['caseId']}/review", headers=officer,
                           json=dict(version=pending["version"], decision="APPROVED", reason="Reviewed guided replacement"))
    assert reviewed.status_code == 200, reviewed.text


@pytest.fixture
def moving_device(renewal_case, monkeypatch):
    from backend import security
    from cryptography.fernet import Fernet
    import hmac
    client, db, owner, officer, old_case, account, factor = renewal_case
    monkeypatch.setenv("SMART_OTP_ENABLED", "true")
    monkeypatch.setenv("SMART_OTP_ENCRYPTION_KEY", Fernet.generate_key().decode())
    stamp = [security.security_now()]
    monkeypatch.setattr(security, "security_now", lambda: stamp[0])
    user = dict(uid="test-customer", role="CUSTOMER", auth_time=stamp[0].timestamp())
    pin = "031426"
    def code(setup, message):
        tag = hmac.digest(bytes.fromhex(setup["deviceSecret"]), message.encode("ascii"), "sha256")
        return f"{int.from_bytes(tag[:4], 'big') % 1_000_000:06d}"
    factor.delete()
    original = security.enroll_smart_otp(db, user, pin)
    security.activate_smart_otp(db, user, original["enrollmentId"], code(original, "activate:" + original["enrollmentId"]))
    return client, db, owner, officer, user, pin, original, code, factor, account, stamp


def test_smart_device_move_requires_face_preserves_pin_and_retires_old_key(moving_device, faces):
    from backend import security
    from backend.schemas import VerifySmartOtpReplacement
    client, db, owner, _, user, pin, original, code, factor, account, _ = moving_device
    old = factor.get().to_dict(); before = account.get().to_dict()
    request = dict(pin=pin, requestId=uuid4().hex)
    result = client.post("/api/v1/security/smart-otp/replace", headers=owner, json=request)
    assert result.status_code == 200, result.text
    setup = result.json(); identifier = setup["enrollmentId"]
    assert client.post("/api/v1/security/smart-otp/replace", headers=owner, json=request).json() == setup
    assert factor.get().get("encryptedSmartSecret") == old["encryptedSmartSecret"]
    assert setup["deviceSecret"] not in str(factor.get().to_dict())
    body = dict(otpCode=code(setup, "replace:" + identifier), selfie=faces[1])
    path = f"/api/v1/security/smart-otp/replace/{identifier}/verify"
    approved = client.post(path, headers=owner, json=body)
    assert approved.status_code == 200, approved.text
    active = factor.get().to_dict()
    assert active["enrollmentVersion"] == identifier and active["confirmed"]
    assert active["pinHash"] == old["pinHash"] and active["pinSalt"] == old["pinSalt"]
    assert "smartReplacement" not in active
    assert active["encryptedSmartSecret"] != old["encryptedSmartSecret"]
    message = "fixture-confirm:" + uuid4().hex
    assert security.verify_smart_otp(active, pin, message, code(setup, message))
    assert not security.verify_smart_otp(active, pin, message, code(original, message))
    assert client.post(path, headers=owner, json=body).status_code == 200
    assert client.post("/api/v1/security/smart-otp/replace", headers=owner, json=request).json() == {
        "confirmed": True, "enrollmentId": identifier}
    assert factor.get().to_dict() == active and account.get().to_dict() == before
    assert db.document("auditEvents/smart-device-" + identifier).get().get("action") == "SMART_OTP_DEVICE_REPLACED"


def test_smart_device_move_wrong_pin_locks_without_replacing_key(moving_device):
    from backend import security
    client, _, owner, _, _, _, _, _, factor, account, _ = moving_device
    old, money = factor.get().to_dict(), account.get().to_dict()
    for _ in range(5):
        response = client.post("/api/v1/security/smart-otp/replace", headers=owner,
                               json=dict(pin="999999", requestId=uuid4().hex))
        assert response.status_code == 422
    assert client.post("/api/v1/security/smart-otp/replace", headers=owner,
                       json=dict(pin="999999", requestId=uuid4().hex)).status_code == 429
    active = factor.get().to_dict()
    assert active["failedAttempts"] == 5 and active["enrollmentVersion"] == old["enrollmentVersion"]
    assert active["encryptedSmartSecret"] == old["encryptedSmartSecret"]
    assert "smartReplacement" not in active and account.get().to_dict() == money


def test_smart_device_move_guards_role_recent_login_and_kyc(moving_device):
    from backend import security
    client, db, owner, officer, user, pin, _, _, factor, _, stamp = moving_device
    body = dict(pin=pin, requestId=uuid4().hex)
    url = "/api/v1/security/smart-otp/replace"
    assert client.post(url, json=body).status_code == 401
    assert client.post(url, headers=officer, json=body).status_code == 403
    assert client.post(url, headers=owner, json=dict(body, uid="someone-else")).status_code == 422
    with pytest.raises(security.HTTPException, match="RECENT_LOGIN_REQUIRED"):
        security.start_smart_replacement(db, dict(user, auth_time=stamp[0].timestamp()-301), pin, uuid4().hex)
    db.document("users/test-customer").update({"kycStatus": "PENDING_REVIEW"})
    assert client.post(url, headers=owner, json=body).json()["code"] == "KYC_APPROVAL_REQUIRED"
    assert "smartReplacement" not in factor.get().to_dict()


def test_smart_device_move_mismatch_missing_image_and_bad_key_keep_old_device(moving_device, faces):
    from backend import security
    client, db, owner, _, user, pin, original, code, factor, account, _ = moving_device
    setup = security.start_smart_replacement(db, user, pin, uuid4().hex)
    identifier = setup["enrollmentId"]; path=f"/api/v1/security/smart-otp/replace/{identifier}/verify"
    response = client.post(path, headers=owner, json=dict(otpCode=code(setup,"replace:"+identifier)))
    assert response.status_code == 422
    response = client.post(path, headers=owner, json=dict(otpCode=code(setup,"replace:"+identifier),selfie=faces[2]))
    assert response.json()["code"] == "KYC_FACE_MISMATCH"
    wrong = f"{(int(code(setup,'replace:'+identifier))+1)%1000000:06d}"
    assert client.post(path, headers=owner, json=dict(otpCode=wrong,selfie=faces[1])).json()["code"] == "SMART_OTP_INVALID"
    assert factor.get().get("enrollmentVersion") == original["enrollmentId"]
    assert account.get().get("balanceVnd") == 1234567


def test_smart_device_move_expiry_and_superseded_request(moving_device, faces):
    from backend import security
    from backend.schemas import VerifySmartOtpReplacement
    _, db, _, _, user, pin, original, code, factor, _, stamp = moving_device
    first_id=uuid4().hex
    first=security.start_smart_replacement(db,user,pin,first_id)
    second=security.start_smart_replacement(db,user,pin,uuid4().hex)
    body=VerifySmartOtpReplacement(otpCode=code(first,"replace:"+first["enrollmentId"]),selfie=faces[1])
    with pytest.raises(security.HTTPException,match="SMART_OTP_ENROLLMENT_INVALID"):
        security.finish_smart_replacement(db,user,first["enrollmentId"],body)
    with pytest.raises(security.HTTPException,match="SMART_OTP_ENROLLMENT_INVALID"):
        security.start_smart_replacement(db,user,pin,first_id)
    stamp[0]+=timedelta(minutes=6);user["auth_time"]=stamp[0].timestamp()
    body=VerifySmartOtpReplacement(otpCode=code(second,"replace:"+second["enrollmentId"]),selfie=faces[1])
    with pytest.raises(security.HTTPException,match="SMART_OTP_ENROLLMENT_INVALID"):
        security.finish_smart_replacement(db,user,second["enrollmentId"],body)
    assert factor.get().get("enrollmentVersion")==original["enrollmentId"]


def test_smart_device_move_kyc_changed_during_comparison_cannot_activate(moving_device,faces,monkeypatch):
    from backend import security
    from backend.schemas import VerifySmartOtpReplacement
    _,db,_,_,user,pin,original,code,factor,_,_=moving_device
    setup=security.start_smart_replacement(db,user,pin,uuid4().hex)
    real=kyc_service.compare
    def changed(*args,**kwargs):
        real(*args,**kwargs)
        db.document("users/test-customer").update({"kycVersion": 999})
    monkeypatch.setattr(kyc_service,"compare",changed)
    body=VerifySmartOtpReplacement(otpCode=code(setup,"replace:"+setup["enrollmentId"]),selfie=faces[1])
    with pytest.raises(security.HTTPException,match="SMART_OTP_ENROLLMENT_INVALID"):
        security.finish_smart_replacement(db,user,setup["enrollmentId"],body)
    assert factor.get().get("enrollmentVersion")==original["enrollmentId"]


def test_smart_device_move_audit_failure_rolls_back_then_concurrent_retry(moving_device,faces,monkeypatch):
    from backend import security
    from backend.schemas import VerifySmartOtpReplacement
    from concurrent.futures import ThreadPoolExecutor
    _,db,_,_,user,pin,original,code,factor,account,_=moving_device
    setup=security.start_smart_replacement(db,user,pin,uuid4().hex);identifier=setup["enrollmentId"]
    body=VerifySmartOtpReplacement(otpCode=code(setup,"replace:"+identifier),selfie=faces[1])
    transaction_type=type(db.transaction());real=transaction_type.create
    def failed(tx,reference,data,*args,**kwargs):
        if reference.path.startswith("auditEvents/smart-device-"):
            raise security.HTTPException(503,"FIXTURE_AUDIT_UNAVAILABLE")
        return real(tx,reference,data,*args,**kwargs)
    with monkeypatch.context() as changed:
        changed.setattr(transaction_type,"create",failed)
        with pytest.raises(security.HTTPException,match="FIXTURE_AUDIT_UNAVAILABLE"):
            security.finish_smart_replacement(db,user,identifier,body)
    assert factor.get().get("enrollmentVersion")==original["enrollmentId"]
    assert not db.document("auditEvents/smart-device-"+identifier).get().exists
    with ThreadPoolExecutor(max_workers=2) as workers:
        results=list(workers.map(lambda _:security.finish_smart_replacement(db,user,identifier,body),range(2)))
    assert all(r["confirmed"] for r in results)
    assert factor.get().get("enrollmentVersion")==identifier and account.get().get("balanceVnd")==1234567
