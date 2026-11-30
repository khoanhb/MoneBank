"""Private demo evidence and versioned, officer-reviewed KYC."""

import base64
import binascii
import hashlib
import math
import os
import secrets
import shutil
from datetime import timedelta
from functools import lru_cache
from io import BytesIO
from pathlib import Path
from threading import Lock
from uuid import uuid4

from fastapi import HTTPException
from firebase_admin import firestore
from google.cloud.firestore_v1.base_query import FieldFilter

from backend.config import kyc_liveness_required
from backend.database import commit_transaction
from backend.services.account_service import now
from backend.services.customer_service import client_profile

MAX_IMAGE = 2 * 1024 * 1024
MAX_BODY = 2 * (4 * ((MAX_IMAGE + 2) // 3)) + 1024
MAX_POSE_FRAME = 256 * 1024
MAX_POSE_EDGE = 720
POSE_DIRECTIONS = ("LEFT", "RIGHT", "UP", "DOWN")
LIVENESS_ALGORITHM = "head-pose-demo-v2"
POSE_MODEL_HASH = "64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff"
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


def face_feature(detector, recognizer, image, no_face, fallback=None):
    detector.setInputSize((image.shape[1], image.shape[0]))
    _, faces = detector.detect(image)
    if faces is None or len(faces) == 0:
        if fallback is None:
            raise HTTPException(422, no_face)
        face = fallback
    elif len(faces) != 1:
        raise HTTPException(422, "KYC_MULTIPLE_FACES")
    else:
        face = faces[0]
    return recognizer.feature(recognizer.alignCrop(image, face)).copy()


def require_match(recognizer, first, second):
    score = recognizer.match(first, second, cv2.FaceRecognizerSF_FR_COSINE)
    if not math.isfinite(score):
        raise ValueError("Invalid comparison")
    if score < MATCH_THRESHOLD:
        raise HTTPException(422, "KYC_FACE_MISMATCH")


def compare(reference, selfie, *, reference_error="KYC_NO_FACE", selfie_error="KYC_NO_FACE"):
    directory = os.environ.get("KYC_MODEL_DIR")
    if not directory:
        raise HTTPException(503, "KYC_MODEL_UNAVAILABLE")
    try:
        with MODEL_LOCK:
            detector, recognizer = models(Path(directory))
            first = face_feature(detector, recognizer, reference, reference_error)
            second = face_feature(detector, recognizer, selfie, selfie_error)
            require_match(recognizer, first, second)
    except (OSError, ValueError, cv2.error):
        raise HTTPException(503, "KYC_MODEL_UNAVAILABLE") from None


def submission_limit():
    if not kyc_liveness_required():
        return MAX_BODY
    return MAX_BODY + 4 * (4 * ((MAX_POSE_FRAME + 2) // 3)) + 1024


@lru_cache(maxsize=1)
def pose_model(directory):
    import mediapipe as mp

    path = directory / "face_landmarker.task"
    with path.open("rb") as model:
        if hashlib.file_digest(model, "sha256").hexdigest() != POSE_MODEL_HASH:
            raise ValueError("Unexpected pose model checksum")
    options = mp.tasks.vision.FaceLandmarkerOptions(
        base_options=mp.tasks.BaseOptions(model_asset_path=str(path)),
        num_faces=2,
        output_facial_transformation_matrixes=True,
    )
    return mp.tasks.vision.FaceLandmarker.create_from_options(options)


def load_pose_model():
    directory = os.environ.get("KYC_MODEL_DIR")
    if not directory:
        raise HTTPException(503, "KYC_LIVENESS_UNAVAILABLE")
    try:
        with MODEL_LOCK:
            return pose_model(Path(directory))
    except (ImportError, OSError, RuntimeError, ValueError):
        raise HTTPException(503, "KYC_LIVENESS_UNAVAILABLE") from None


def decode_pose_frame(encoded):
    from PIL import Image

    try:
        raw = base64.b64decode(encoded, validate=True)
        if not 0 < len(raw) <= MAX_POSE_FRAME:
            raise HTTPException(413, "KYC_IMAGE_SIZE")
        with Image.open(BytesIO(raw), formats=["JPEG"]) as header:
            if min(header.size) < 64 or max(header.size) > MAX_POSE_EDGE:
                raise ValueError("Unexpected pose dimensions")
        frame = cv2.imdecode(np.frombuffer(raw, dtype=np.uint8), cv2.IMREAD_COLOR | cv2.IMREAD_IGNORE_ORIENTATION)
        if frame is None:
            raise ValueError("Invalid pose frame")
        return frame
    except (binascii.Error, OSError, ValueError, cv2.error, Image.DecompressionBombError):
        raise HTTPException(422, "KYC_IMAGE_INVALID") from None


def pose_matches(direction, pitch, yaw):
    if not all(map(math.isfinite, (pitch, yaw))):
        return False
    if direction == "CENTER":
        return max(abs(pitch), abs(yaw)) <= 10
    angle, cross_axis = {
        "LEFT": (-yaw, pitch),
        "RIGHT": (yaw, pitch),
        "UP": (pitch, yaw),
        "DOWN": (-pitch, yaw),
    }[direction]
    return 18 <= angle <= 45 and abs(cross_axis) <= 15


def pose_sequence_matches(poses, directions):
    first_pitch, first_yaw = poses[0]
    if not all(map(math.isfinite, (first_pitch, first_yaw))):
        return False
    if max(abs(first_pitch), abs(first_yaw)) > 15:
        return False
    for index, direction in enumerate(directions):
        neutral_pitch, neutral_yaw = poses[2 * index]
        turned_pitch, turned_yaw = poses[2 * index + 1]
        end_pitch, end_yaw = poses[2 * index + 2]
        if not pose_matches(direction, turned_pitch - neutral_pitch, turned_yaw - neutral_yaw):
            return False
        if not pose_matches("CENTER", end_pitch - first_pitch, end_yaw - first_yaw):
            return False
    return True


def pose_face_row(frame, landmarks):
    # Map Face Landmarker points to the five points used by OpenCV SFace.
    height, width = frame.shape[:2]
    points = np.asarray(
        [(landmarks[index].x * width, landmarks[index].y * height)
         for index in (33, 133, 362, 263, 1, 61, 291)], dtype=np.float32
    )
    if not np.isfinite(points).all():
        raise HTTPException(422, "KYC_LIVENESS_SEQUENCE")
    right_eye = (points[0] + points[1]) / 2
    left_eye = (points[2] + points[3]) / 2
    if left_eye[0] - right_eye[0] < 8:
        raise HTTPException(422, "KYC_LIVENESS_SEQUENCE")
    return np.asarray([0, 0, width, height, *right_eye, *left_eye,
                       *points[4], *points[5], *points[6], 1], dtype=np.float32)


def verify_pose_frames(before_selfie, selfie, directions):
    detector = load_pose_model()
    import mediapipe as mp

    frames = [decode_pose_frame(encoded) for encoded in before_selfie] + [selfie]
    fingerprints = {hashlib.sha256(frame.tobytes()).digest() for frame in frames}
    if len(fingerprints) != len(frames):
        raise HTTPException(422, "KYC_LIVENESS_SEQUENCE")
    poses = []
    landmarks = []
    try:
        with MODEL_LOCK:
            for frame in frames:
                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                result = detector.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb))
                if len(result.face_landmarks) != 1 or len(result.facial_transformation_matrixes) != 1:
                    raise HTTPException(422, "KYC_LIVENESS_SEQUENCE")
                landmarks.append(result.face_landmarks[0])
                matrix = np.asarray(result.facial_transformation_matrixes[0], dtype=np.float64)
                pitch, yaw, _ = cv2.RQDecomp3x3(matrix[:3, :3])[0]
                # MediaPipe uses a right-handed camera frame, with +Y up and +Z toward the camera.
                poses.append((-pitch, -yaw))
    except (RuntimeError, ValueError, cv2.error):
        raise HTTPException(503, "KYC_LIVENESS_UNAVAILABLE") from None
    if not pose_sequence_matches(poses, directions):
        raise HTTPException(422, "KYC_LIVENESS_SEQUENCE")
    try:
        with MODEL_LOCK:
            face_detector, recognizer = models(Path(os.environ["KYC_MODEL_DIR"]))
            target = face_feature(face_detector, recognizer, selfie, "KYC_SELFIE_NO_FACE")
            for frame, marks in zip(frames[:-1], landmarks[:-1], strict=True):
                feature = face_feature(face_detector, recognizer, frame, "KYC_LIVENESS_SEQUENCE",
                                       fallback=pose_face_row(frame, marks))
                require_match(recognizer, feature, target)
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
        result = case_for(db, case_id, uid, False)
    else:
        result = {
            "status": profile.get("kycStatus", "NOT_SUBMITTED"),
            "version": profile.get("kycVersion", 0),
        }
    if kyc_liveness_required():
        result["livenessRequired"] = True
    return result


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


def renew(db, uid, body):
    """Start a versioned replacement; retain approved evidence and block money until review."""
    profile_ref = db.collection("users").document(uid)
    identifier = "renew-" + hashlib.sha256((uid + "\0" + body.requestId).encode()).hexdigest()
    ref = db.collection("kycCases").document(identifier)

    @firestore.transactional
    def commit(tx):
        profile = customer(profile_ref.get(transaction=tx))
        previous_request = ref.get(transaction=tx)
        current_id = profile.get("kycCaseId")
        current = db.collection("kycCases").document(current_id).get(transaction=tx) if current_id else None
        if previous_request.exists:
            saved = previous_request.to_dict()
            if saved.get("renewalFromVersion") != body.version or saved.get("reason") != body.reason:
                raise HTTPException(409, "KYC_VERSION_CONFLICT")
            if current is None or not current.exists or current.get("ownerUid") != uid:
                raise HTTPException(409, "KYC_VERSION_CONFLICT")
            # A lost response must not restore the draft after submission or approval.
            return public_case(current)
        if profile.get("kycVersion") != body.version:
            raise HTTPException(409, "KYC_VERSION_CONFLICT")
        if (profile.get("kycStatus") != "APPROVED" or current is None or not current.exists
                or current.get("ownerUid") != uid or current.get("status") != "APPROVED"
                or current.get("version") != body.version):
            raise HTTPException(409, "KYC_RENEWAL_NOT_ALLOWED")
        version = body.version + 1
        data = dict(ownerUid=uid, version=version, status="NOT_SUBMITTED",
                    displayName=profile.get("displayName", ""), match="", reason=body.reason)
        tx.create(ref, dict(data, previousCaseId=current_id, renewalFromVersion=body.version,
                            requestedAt=now(), requestedBy=uid))
        update_profile(db, tx, profile_ref, profile, kycCaseId=identifier,
                       kycVersion=version, kycStatus="NOT_SUBMITTED")
        audit(db, tx, uid, uid, identifier, version, "KYC_RENEW", body.reason)
        return dict(data, caseId=identifier)

    result = commit_transaction(db, commit)
    if kyc_liveness_required():
        result["livenessRequired"] = True
    return result


def challenge_ref(db, actor, uid):
    pair = hashlib.sha256((actor + "\0" + uid).encode()).hexdigest()
    return db.collection("kycLivenessChallenges").document(pair)


def start_challenge(db, actor, uid, version):
    if not kyc_liveness_required():
        raise HTTPException(404, "KYC_LIVENESS_DISABLED")
    load_pose_model()
    ref = challenge_ref(db, actor, uid)
    profile_ref = db.collection("users").document(uid)
    challenge_id = uuid4().hex
    directions = secrets.SystemRandom().sample(POSE_DIRECTIONS, 2)

    @firestore.transactional
    def commit(tx):
        check_submission(customer(profile_ref.get(transaction=tx)), version)
        ref.get(transaction=tx)
        expires = now() + timedelta(seconds=90)
        tx.set(ref, {
            "challengeId": challenge_id,
            "actorUid": actor,
            "ownerUid": uid,
            "kycVersion": version,
            "directions": directions,
            "algorithm": LIVENESS_ALGORITHM,
            "expiresAt": expires,
            "used": False,
        })
        return {"challengeId": challenge_id, "directions": directions,
                "expiresAt": expires, "expiresInSeconds": 90}

    return commit_transaction(db, commit)


def require_challenge(snapshot, actor, uid, body):
    data = snapshot.to_dict() or {}
    if (data.get("actorUid") != actor or data.get("ownerUid") != uid
            or data.get("kycVersion") != body.version or data.get("challengeId") != body.challengeId
            or data.get("algorithm") != LIVENESS_ALGORITHM or data.get("used") is not False
            or not data.get("expiresAt") or data["expiresAt"] <= now()):
        raise HTTPException(409, "KYC_LIVENESS_EXPIRED")
    return data["directions"]


def submit(db, actor, uid, body):
    profile_ref = db.collection("users").document(uid)
    check_submission(customer(profile_ref.get()), body.version)
    challenge = None
    if kyc_liveness_required():
        if not body.challengeId or body.poseFrames is None:
            raise HTTPException(422, "KYC_LIVENESS_REQUIRED")
        challenge = challenge_ref(db, actor, uid)
        directions = require_challenge(challenge.get(), actor, uid, body)
    elif body.challengeId is not None or body.poseFrames is not None:
        raise HTTPException(422, "KYC_LIVENESS_DISABLED")
    reference = decode(body.reference)
    selfie = decode(body.selfie)
    if challenge is not None:
        compare(reference, selfie, reference_error="KYC_REFERENCE_NO_FACE",
                selfie_error="KYC_SELFIE_NO_FACE")
        verify_pose_frames(body.poseFrames, selfie, directions)
    else:
        compare(reference, selfie)
    ref = db.collection("kycCases").document(uuid4().hex)
    save_evidence(ref.id, reference, selfie)

    @firestore.transactional
    def commit(tx):
        profile = customer(profile_ref.get(transaction=tx))
        check_submission(profile, body.version)
        previous_case_id = profile.get("kycCaseId")
        if challenge is not None:
            require_challenge(challenge.get(transaction=tx), actor, uid, body)
        version = body.version + 1
        data = dict(
            ownerUid=uid,
            version=version,
            status="PENDING_REVIEW",
            displayName=profile.get("displayName", ""),
            match="MATCH",
            reason="",
        )
        stored = dict(data, submittedAt=now(), submittedBy=actor)
        if previous_case_id:
            stored["previousCaseId"] = previous_case_id
        if challenge is not None:
            stored["livenessAlgorithm"] = LIVENESS_ALGORITHM
            tx.update(challenge, {"used": True, "caseId": ref.id})
        tx.create(ref, stored)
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
