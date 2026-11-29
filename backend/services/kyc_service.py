"""Private demo evidence and versioned, officer-reviewed KYC."""

import base64
import binascii
import hashlib
import math
import os
import shutil
from datetime import timedelta
from functools import lru_cache
from pathlib import Path
from threading import Lock
from uuid import uuid4

from fastapi import HTTPException
from firebase_admin import firestore
from google.cloud.firestore_v1.base_query import FieldFilter

from backend.database import commit_transaction
from backend.services.account_service import now
from backend.services.customer_service import client_profile

MAX_IMAGE = 2 * 1024 * 1024
MAX_BODY = 2 * (4 * ((MAX_IMAGE + 2) // 3)) + 1024
MODEL_LOCK = Lock()
MATCH_THRESHOLD = 0.363
MODEL_HASHES = {
    "yunet.onnx": "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
    "sface.onnx": "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79",
}

os.environ["OPENCV_IO_MAX_IMAGE_PIXELS"] = str(16_000_000)
import cv2
import numpy as np


@lru_cache(maxsize=1)
def models(directory):
    for name, expected in MODEL_HASHES.items():
        with (directory / name).open("rb") as model:
            if hashlib.file_digest(model, "sha256").hexdigest() != expected:
                raise ValueError("Unexpected model checksum")
    return (
        cv2.FaceDetectorYN.create(str(directory / "yunet.onnx"), "", (320, 320), 0.9),
        cv2.FaceRecognizerSF.create(str(directory / "sface.onnx"), ""),
    )


def decode(encoded):
    try:
        raw = base64.b64decode(encoded, validate=True)
        if not 0 < len(raw) <= MAX_IMAGE:
            raise HTTPException(413, "KYC_IMAGE_SIZE")
        if not raw.startswith((b"\xff\xd8\xff", b"\x89PNG\r\n\x1a\n")):
            raise HTTPException(415, "KYC_IMAGE_TYPE")
        image = cv2.imdecode(np.frombuffer(raw, dtype=np.uint8), cv2.IMREAD_COLOR)
        if image is None:
            raise ValueError("Invalid image")
    except (binascii.Error, ValueError, cv2.error):
        raise HTTPException(422, "KYC_IMAGE_INVALID") from None
    height, width = image.shape[:2]
    if min(height, width) < 64:
        raise HTTPException(422, "KYC_IMAGE_INVALID")
    if max(height, width) > 1280:
        scale = 1280 / max(height, width)
        image = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    return image


def compare(reference, selfie):
    directory = os.environ.get("KYC_MODEL_DIR")
    if not directory:
        raise HTTPException(503, "KYC_MODEL_UNAVAILABLE")
    try:
        with MODEL_LOCK:
            detector, recognizer = models(Path(directory))
            features = []
            for image in (reference, selfie):
                detector.setInputSize((image.shape[1], image.shape[0]))
                _, faces = detector.detect(image)
                if faces is None or len(faces) == 0:
                    raise HTTPException(422, "KYC_NO_FACE")
                if len(faces) != 1:
                    raise HTTPException(422, "KYC_MULTIPLE_FACES")
                aligned = recognizer.alignCrop(image, faces[0])
                features.append(recognizer.feature(aligned).copy())
            score = recognizer.match(*features, cv2.FaceRecognizerSF_FR_COSINE)
            if not math.isfinite(score):
                raise ValueError("Invalid comparison")
            if score < MATCH_THRESHOLD:
                raise HTTPException(422, "KYC_FACE_MISMATCH")
    except (OSError, ValueError, cv2.error):
        raise HTTPException(503, "KYC_MODEL_UNAVAILABLE") from None


def evidence_root():
    directory = os.environ.get("KYC_EVIDENCE_DIR")
    if directory:
        root = Path(directory).resolve()
        repo = Path(__file__).resolve().parents[2]
        if Path(directory).is_absolute() and not root.is_relative_to(repo):
            return root
    raise HTTPException(503, "KYC_STORAGE_UNAVAILABLE")


def save_evidence(case_id, reference, selfie):
    directory = evidence_root() / case_id
    created = False
    try:
        directory.mkdir(mode=0o700, parents=True)
        created = True
        for name, image in (("reference", reference), ("selfie", selfie)):
            ok, encoded = cv2.imencode(".jpg", image, [cv2.IMWRITE_JPEG_QUALITY, 90])
            if not ok or len(encoded) > MAX_IMAGE:
                raise ValueError("Image encoding failed")
            fd = os.open(directory / (name + ".jpg"), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as output:
                output.write(encoded.tobytes())
                output.flush()
                os.fsync(output.fileno())
    except (OSError, ValueError, cv2.error):
        if created:
            shutil.rmtree(directory, ignore_errors=True)
        raise HTTPException(503, "KYC_STORAGE_UNAVAILABLE") from None


def read_evidence(case_id, kind):
    try:
        with (evidence_root() / case_id / (kind + ".jpg")).open("rb") as stream:
            data = stream.read(MAX_IMAGE + 1)
        if not 0 < len(data) <= MAX_IMAGE:
            raise ValueError("Invalid stored image")
        return data
    except (OSError, ValueError):
        raise HTTPException(503, "KYC_STORAGE_UNAVAILABLE") from None


def customer(snapshot):
    profile = snapshot.to_dict() or {}
    if profile.get("status") != "ACTIVE" or profile.get("role") != "CUSTOMER":
        raise HTTPException(404, "KYC_CUSTOMER_NOT_FOUND")
    return profile


def update_profile(db, tx, ref, profile, **changes):
    changes["version"] = profile.get("version", 0) + 1
    tx.update(ref, changes)
    tx.set(
        db.collection("clientProfiles").document(ref.id),
        client_profile(ref.id, dict(profile, **changes)),
    )


def audit(db, tx, actor, uid, case_id, version, action, reason):
    tx.create(
        db.collection("auditEvents").document(),
        {
            "actorUid": actor,
            "targetId": uid,
            "caseId": case_id,
            "kycVersion": version,
            "action": action,
            "reason": reason,
            "createdAt": now(),
        },
    )


def public_case(snapshot):
    data = snapshot.to_dict()
    return {
        "caseId": snapshot.id,
        **{
            field: data[field]
            for field in ("ownerUid", "version", "status", "displayName", "match", "reason")
        },
    }


def status(db, uid):
    profile = customer(db.collection("users").document(uid).get())
    case_id = profile.get("kycCaseId")
    if case_id:
        return case_for(db, case_id, uid, False)
    return {
        "status": profile.get("kycStatus", "NOT_SUBMITTED"),
        "version": profile.get("kycVersion", 0),
    }


def case_for(db, case_id, actor, officer):
    snapshot = db.collection("kycCases").document(case_id).get()
    if not snapshot.exists or (not officer and snapshot.to_dict()["ownerUid"] != actor):
        raise HTTPException(404, "KYC_CASE_NOT_FOUND")
    return public_case(snapshot)


def queue(db):
    return [
        public_case(s)
        for s in db.collection("kycCases")
        .where(filter=FieldFilter("status", "==", "PENDING_REVIEW"))
        .limit(50)
        .stream(timeout=10)
    ]


def check_submission(profile, version):
    if profile.get("kycVersion", 0) != version:
        raise HTTPException(409, "KYC_VERSION_CONFLICT")
    if profile.get("kycStatus") in {"APPROVED", "PENDING_REVIEW"}:
        raise HTTPException(409, "KYC_ALREADY_SUBMITTED")


def submit(db, actor, uid, body):
    profile_ref = db.collection("users").document(uid)
    check_submission(customer(profile_ref.get()), body.version)
    reference = decode(body.reference)
    selfie = decode(body.selfie)
    compare(reference, selfie)
    ref = db.collection("kycCases").document(uuid4().hex)
    save_evidence(ref.id, reference, selfie)

    @firestore.transactional
    def commit(tx):
        profile = customer(profile_ref.get(transaction=tx))
        check_submission(profile, body.version)
        version = body.version + 1
        data = dict(
            ownerUid=uid,
            version=version,
            status="PENDING_REVIEW",
            displayName=profile.get("displayName", ""),
            match="MATCH",
            reason="",
        )
        tx.create(ref, dict(data, submittedAt=now(), submittedBy=actor))
        update_profile(
            db,
            tx,
            profile_ref,
            profile,
            kycCaseId=ref.id,
            kycVersion=version,
            kycStatus="PENDING_REVIEW",
        )
        audit(
            db,
            tx,
            actor,
            uid,
            ref.id,
            version,
            "KYC_SUBMIT",
            "CUSTOMER_SUBMISSION" if actor == uid else "OFFICER_ASSISTED",
        )
        return dict(data, caseId=ref.id)

    try:
        return commit_transaction(db, commit)
    except HTTPException as error:
        if error.status_code in {404, 409}:
            shutil.rmtree(evidence_root() / ref.id, ignore_errors=True)
        # An ambiguous commit may already reference the evidence.
        raise


def review(db, actor, case_id, body):
    ref = db.collection("kycCases").document(case_id)
    if body.decision == "APPROVED":
        case_for(db, case_id, actor, True)
        for kind in ("reference", "selfie"):
            read_evidence(case_id, kind)

    @firestore.transactional
    def commit(tx):
        snapshot = ref.get(transaction=tx)
        if not snapshot.exists:
            raise HTTPException(404, "KYC_CASE_NOT_FOUND")
        data = public_case(snapshot)
        uid = data["ownerUid"]
        profile_ref = db.collection("users").document(uid)
        profile = customer(profile_ref.get(transaction=tx))
        if (
            data["status"] != "PENDING_REVIEW"
            or data["version"] != body.version
            or profile.get("kycCaseId") != case_id
            or profile.get("kycVersion") != body.version
        ):
            raise HTTPException(409, "KYC_VERSION_CONFLICT")
        if body.decision == "APPROVED" and data["match"] != "MATCH":
            raise HTTPException(409, "KYC_FACE_MISMATCH")
        accounts = []
        if body.decision == "APPROVED":
            accounts = list(
                db.collection("accounts")
                .where(filter=FieldFilter("ownerUid", "==", uid))
                .stream(transaction=tx, timeout=10)
            )
        version = body.version + 1
        changes = dict(status=body.decision, version=version, reason=body.reason)
        tx.update(ref, dict(changes, reviewedAt=now(), reviewedBy=actor))
        update_profile(db, tx, profile_ref, profile, kycVersion=version, kycStatus=body.decision)
        for account in accounts:
            if account.get("status") == "KYC_PENDING":
                tx.update(account.reference, {"status": "ACTIVE"})
        audit(db, tx, actor, uid, case_id, version, "KYC_" + body.decision, body.reason)
        return dict(data, **changes)

    return commit_transaction(db, commit)


def valid_proof(proof, operation, uid, kyc_version, stamp):
    return bool(
        proof
        and kyc_version is not None
        and proof.get("ownerUid") == uid
        and proof.get("operationId") == operation["id"]
        and proof.get("payloadHash") == operation["payloadHash"]
        and proof.get("kycVersion") == kyc_version
        and proof.get("expiresAt")
        and proof["expiresAt"] > stamp
        and not proof.get("consumedAt")
    )


def issue_proof(db, uid, oid, body):
    from backend.services.transaction_service import owned_operation

    profile_ref = db.collection("users").document(uid)
    operation_ref = db.collection("operations").document(oid)
    profile = customer(profile_ref.get())
    operation = owned_operation(operation_ref.get(), uid)
    case_id = profile.get("kycCaseId")
    version = profile.get("kycVersion")
    if profile.get("kycStatus") != "APPROVED" or not case_id or version is None:
        raise HTTPException(403, "KYC_APPROVAL_REQUIRED")

    def check_operation(current, stamp):
        if (
            current["state"] != "AWAITING_AUTH"
            or not current["requiresBiometric"]
            or current["expiresAt"] <= stamp
        ):
            raise HTTPException(409, "KYC_OPERATION_NOT_ELIGIBLE")

    check_operation(operation, now())
    approved = case_for(db, case_id, uid, False)
    if approved["status"] != "APPROVED" or approved["version"] != version:
        raise HTTPException(403, "KYC_APPROVAL_REQUIRED")
    reference = decode(base64.b64encode(read_evidence(case_id, "selfie")))
    compare(reference, decode(body.selfie))
    ref = db.collection("biometricProofs").document()

    @firestore.transactional
    def commit(tx):
        current_profile = customer(profile_ref.get(transaction=tx))
        current = owned_operation(operation_ref.get(transaction=tx), uid)
        stamp = now()
        check_operation(current, stamp)
        if (
            current_profile.get("kycVersion") != version
            or current_profile.get("kycCaseId") != case_id
            or current_profile.get("kycStatus") != "APPROVED"
            or current["payloadHash"] != operation["payloadHash"]
        ):
            raise HTTPException(409, "KYC_VERSION_CONFLICT")
        expires = min(stamp + timedelta(minutes=2), current["expiresAt"])
        tx.create(
            ref,
            dict(
                ownerUid=uid,
                operationId=oid,
                payloadHash=current["payloadHash"],
                kycVersion=version,
                expiresAt=expires,
                consumedAt=None,
            ),
        )
        return {"proofId": ref.id, "expiresAt": expires}

    return commit_transaction(db, commit)
