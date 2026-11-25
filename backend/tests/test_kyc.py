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
