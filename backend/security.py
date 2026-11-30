from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from firebase_admin import auth
from firebase_admin.exceptions import FirebaseError
from google.api_core.exceptions import GoogleAPICallError, RetryError
from google.auth.exceptions import GoogleAuthError
import time
import hashlib
import hmac
import secrets

bearer = HTTPBearer(auto_error=False)
CLOCK_SKEW_SECONDS = 5


def principal(
    request: Request, authorization: HTTPAuthorizationCredentials | None = Depends(bearer)
):
    if authorization is None:
        raise HTTPException(401, "LOGIN_REQUIRED", headers={"WWW-Authenticate": "Bearer"})
    try:
        claims = auth.verify_id_token(
            authorization.credentials,
            app=request.app.state.firebase_app,
            check_revoked=True,
            clock_skew_seconds=CLOCK_SKEW_SECONDS,
        )
    except auth.CertificateFetchError:
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None
    except (
        auth.InvalidIdTokenError,
        auth.RevokedIdTokenError,
        auth.UserDisabledError,
        auth.UserNotFoundError,
        ValueError,
    ):
        raise HTTPException(401, "LOGIN_REQUIRED", headers={"WWW-Authenticate": "Bearer"}) from None
    except (FirebaseError, GoogleAuthError):
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None
    # Auth emulator skips temporal validation in this SDK; enforce it in both modes.
    now = time.time()
    timestamps = [claims.get(key) for key in ("exp", "iat", "auth_time")]
    if (
        any(type(value) not in {int, float} for value in timestamps)
        or not timestamps[0] > now
        or not timestamps[1] <= now + CLOCK_SKEW_SECONDS
        or not timestamps[2] <= now + CLOCK_SKEW_SECONDS
    ):
        raise HTTPException(401, "LOGIN_REQUIRED")
    try:
        snapshot = request.app.state.db.collection("users").document(claims["uid"]).get(timeout=5)
    except (GoogleAPICallError, RetryError, GoogleAuthError):
        raise HTTPException(503, "DATABASE_UNAVAILABLE") from None
    profile = (snapshot.to_dict() or {}) if snapshot.exists else {}
    if profile.get("status") != "ACTIVE":
        raise HTTPException(403, "PROFILE_NOT_ACTIVE")
    if profile.get("role") not in {"CUSTOMER", "OFFICER"}:
        raise HTTPException(403, "ROLE_NOT_GRANTED")
    return {
        "uid": claims["uid"],
        "role": profile["role"],
        "status": "ACTIVE",
        "auth_time": claims["auth_time"],
        "displayName": profile.get("displayName", ""),
        "phone": profile.get("phone", ""),
    }


def officer(user=Depends(principal)):
    if user["role"] != "OFFICER":
        raise HTTPException(403, "OFFICER_REQUIRED")
    return user


# TOTP configuration is independent of Firebase credentials; absent key fails closed.
import os
import re
import hashlib
from uuid import uuid4
from datetime import datetime, timedelta, timezone
import pyotp
from cryptography.fernet import Fernet, InvalidToken
from firebase_admin import firestore
from backend.database import commit_transaction


def security_now():
    return datetime.now(timezone.utc)


def totp_cipher():
    try:
        return Fernet(os.environ["TOTP_ENCRYPTION_KEY"].encode())
    except (KeyError, ValueError):
        raise HTTPException(503, "TOTP_KEY_UNAVAILABLE") from None


def matching_counter(factor, code, stamp):
    try:
        secret = totp_cipher().decrypt(factor["encryptedTotpSecret"].encode()).decode()
    except (InvalidToken, KeyError, UnicodeError):
        raise HTTPException(503, "TOTP_KEY_UNAVAILABLE") from None
    if not re.fullmatch(r"[0-9]{6}", code):
        return None
    totp = pyotp.TOTP(secret)
    current = int(stamp.timestamp()) // 30
    for counter in (current + 1, current, current - 1):
        if counter > factor.get("lastUsedCounter", -1) and pyotp.utils.strings_equal(
            totp.at(counter * 30),
            code,
        ):
            return counter
    return None


def require_recent(user):
    age = security_now().timestamp() - user.get("auth_time", 0)
    if not -5 <= age <= 300:
        raise HTTPException(403, "RECENT_LOGIN_REQUIRED")
    if user["role"] != "CUSTOMER":
        raise HTTPException(403, "CUSTOMER_REQUIRED")


def smart_otp_enabled(uid):
    if os.environ.get("SMART_OTP_ENABLED") != "true":
        return False
    mode = os.environ.get("MONEBANK_MODE")
    if mode == "emulator":
        return True
    return (mode == "cloud" and bool(uid)
            and os.environ.get("SMART_OTP_CLOUD_CUSTOMERS") == "true")


def smart_otp_required(uid):
    return os.environ.get("MONEBANK_MODE") == "cloud" and smart_otp_enabled(uid)


def require_smart_otp(uid):
    if not smart_otp_enabled(uid):
        raise HTTPException(404, "SMART_OTP_DISABLED")


def smart_cipher():
    try:
        return Fernet(os.environ["SMART_OTP_ENCRYPTION_KEY"].encode())
    except (KeyError, ValueError):
        raise HTTPException(503, "SMART_OTP_KEY_UNAVAILABLE") from None


def smart_pin_digest(pin, salt):
    return hashlib.scrypt(pin.encode("ascii"), salt=bytes.fromhex(salt),
                          n=2**14, r=8, p=1, dklen=32).hex()


def smart_code(factor, message):
    try:
        key = smart_cipher().decrypt(factor["encryptedSmartSecret"].encode())
    except (InvalidToken, KeyError):
        raise HTTPException(503, "SMART_OTP_KEY_UNAVAILABLE") from None
    mac = hmac.digest(key, message.encode("ascii"), "sha256")
    return f"{int.from_bytes(mac[:4], 'big') % 1_000_000:06d}"


def smart_status(db, uid):
    factor = db.collection("securityFactors").document(uid).get().to_dict() or {}
    smart = factor.get("method") == "SMART_OTP"
    return {"enabled": smart_otp_enabled(uid), "confirmed": smart and factor.get("confirmed", False),
            "legacyActive": not smart and factor.get("confirmed", False),
            "enrollmentId": factor.get("enrollmentVersion") if smart and factor.get("confirmed") else None}


def replacement_profile(profile):
    from backend.services.kyc_service import customer
    customer_profile = customer(profile)
    if (customer_profile.get("kycStatus") != "APPROVED" or not customer_profile.get("kycCaseId")
            or customer_profile.get("kycVersion") is None):
        raise HTTPException(403, "KYC_APPROVAL_REQUIRED")
    return customer_profile


def start_smart_replacement(db, user, pin, request_id):
    require_smart_otp(user["uid"])
    require_recent(user)
    uid = user["uid"]
    ref = db.document("securityFactors/" + uid)
    profile_ref = db.document("users/" + uid)
    identifier = hashlib.sha256((uid + "\0" + request_id).encode()).hexdigest()[:32]
    marker_ref = db.document("auditEvents/smart-start-" + identifier)
    secret = secrets.token_bytes(32)
    encrypted = smart_cipher().encrypt(secret).decode()

    @firestore.transactional
    def commit(tx):
        profile = replacement_profile(profile_ref.get(transaction=tx))
        factor = ref.get(transaction=tx).to_dict() or {}
        marker = marker_ref.get(transaction=tx)
        stamp = security_now()
        if factor.get("method") != "SMART_OTP" or not factor.get("confirmed"):
            return None, (409, "SMART_OTP_NOT_ACTIVE")
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            return None, (429, "SMART_OTP_LOCKED")
        if not hmac.compare_digest(smart_pin_digest(pin, factor["pinSalt"]), factor["pinHash"]):
            tx.update(ref, failed_factor(factor, stamp))
            return None, (422, "SMART_OTP_INVALID")
        if factor.get("enrollmentVersion") == identifier:
            return {"confirmed": True, "enrollmentId": identifier}, None
        pending = factor.get("smartReplacement") or {}
        if pending.get("enrollmentVersion") == identifier:
            if (pending["enrollmentExpiresAt"] <= stamp or pending["kycVersion"] != profile["kycVersion"]
                    or pending["kycCaseId"] != profile["kycCaseId"]):
                return None, (409, "SMART_OTP_ENROLLMENT_INVALID")
        else:
            if marker.exists:
                return None, (409, "SMART_OTP_ENROLLMENT_INVALID")
            pending = dict(method="SMART_OTP", confirmed=False, enrollmentVersion=identifier,
                           previousEnrollmentVersion=factor["enrollmentVersion"], encryptedSmartSecret=encrypted,
                           pinSalt=factor["pinSalt"], pinHash=factor["pinHash"], lastUsedCounter=-1,
                           failedAttempts=0, lockedUntil=None, kycVersion=profile["kycVersion"],
                           kycCaseId=profile["kycCaseId"], enrollmentExpiresAt=stamp + timedelta(minutes=5),
                           createdAt=stamp)
            tx.update(ref, {"smartReplacement": pending})
            tx.create(marker_ref, dict(action="SMART_OTP_DEVICE_REPLACEMENT_STARTED", actorUid=uid,
                                      targetId=uid, enrollmentVersion=identifier, createdAt=stamp))
        key = smart_cipher().decrypt(pending["encryptedSmartSecret"].encode()).hex()
        return {"confirmed": False, "enrollmentId": identifier, "deviceSecret": key,
                "expiresAt": pending["enrollmentExpiresAt"]}, None

    result, error = commit_transaction(db, commit)
    if error:
        raise HTTPException(*error)
    return result


def finish_smart_replacement(db, user, identifier, body):
    import base64
    from backend.services import kyc_service as kyc
    require_smart_otp(user["uid"])
    require_recent(user)
    uid = user["uid"]
    ref = db.document("securityFactors/" + uid)
    profile_ref = db.document("users/" + uid)
    profile = replacement_profile(profile_ref.get())

    def checked(factor, current, stamp):
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            raise HTTPException(429, "SMART_OTP_LOCKED")
        if factor.get("method") != "SMART_OTP" or not factor.get("confirmed"):
            raise HTTPException(409, "SMART_OTP_NOT_ACTIVE")
        if (factor.get("enrollmentVersion") == identifier
                and factor.get("replacementKycVersion") == current["kycVersion"]):
            pending = factor
        else:
            pending = factor.get("smartReplacement") or {}
            if (pending.get("enrollmentVersion") != identifier
                    or pending.get("previousEnrollmentVersion") != factor.get("enrollmentVersion")
                    or pending.get("kycVersion") != current["kycVersion"]
                    or pending.get("kycCaseId") != current["kycCaseId"]
                    or pending.get("pinHash") != factor.get("pinHash")
                    or pending.get("enrollmentExpiresAt", stamp) <= stamp):
                raise HTTPException(409, "SMART_OTP_ENROLLMENT_INVALID")
        return pending

    # Validate possession before spending work on face matching. Attempts persist on the active factor.
    @firestore.transactional
    def check_code(tx):
        current = replacement_profile(profile_ref.get(transaction=tx))
        factor = ref.get(transaction=tx).to_dict() or {}
        pending = checked(factor, current, security_now())
        if not hmac.compare_digest(smart_code(pending, "replace:" + identifier), body.otpCode):
            tx.update(ref, failed_factor(factor, security_now()))
            return False, False
        return True, factor.get("enrollmentVersion") == identifier

    valid, activated = commit_transaction(db, check_code)
    if not valid:
        raise HTTPException(422, "SMART_OTP_INVALID")
    if activated:
        return {"confirmed": True, "enrollmentId": identifier}
    approved = kyc.case_for(db, profile["kycCaseId"], uid, False)
    if approved["status"] != "APPROVED" or approved["version"] != profile["kycVersion"]:
        raise HTTPException(403, "KYC_APPROVAL_REQUIRED")
    kyc.compare(kyc.decode(base64.b64encode(kyc.read_evidence(profile["kycCaseId"], "selfie"))),
                kyc.decode(body.selfie), reference_error="KYC_REFERENCE_NO_FACE", selfie_error="KYC_SELFIE_NO_FACE")

    @firestore.transactional
    def activate(tx):
        current = replacement_profile(profile_ref.get(transaction=tx))
        factor = ref.get(transaction=tx).to_dict() or {}
        pending = checked(factor, current, security_now())
        if current["kycVersion"] != profile["kycVersion"] or current["kycCaseId"] != profile["kycCaseId"]:
            raise HTTPException(409, "KYC_VERSION_CONFLICT")
        if not hmac.compare_digest(smart_code(pending, "replace:" + identifier), body.otpCode):
            raise HTTPException(422, "SMART_OTP_INVALID")
        if factor.get("enrollmentVersion") == identifier:
            return
        active = {key: value for key, value in pending.items() if key not in {"kycVersion", "kycCaseId"}}
        active.update(confirmed=True, replacementKycVersion=current["kycVersion"], activatedAt=security_now())
        tx.set(ref, active)
        tx.create(db.document("auditEvents/smart-device-" + identifier), dict(
            action="SMART_OTP_DEVICE_REPLACED", actorUid=uid, targetId=uid,
            previousEnrollmentVersion=factor["enrollmentVersion"], enrollmentVersion=identifier,
            kycVersion=current["kycVersion"], createdAt=security_now()))

    commit_transaction(db, activate)
    return {"confirmed": True, "enrollmentId": identifier}


def enroll_smart_otp(db, user, pin, legacy_otp=None):
    require_smart_otp(user["uid"])
    require_recent(user)
    ref = db.collection("securityFactors").document(user["uid"])
    enrollment_id = uuid4().hex
    secret = secrets.token_bytes(32)
    encrypted = smart_cipher().encrypt(secret).decode()
    salt = secrets.token_hex(16)
    pin_hash = smart_pin_digest(pin, salt)

    @firestore.transactional
    def commit(tx):
        previous = ref.get(transaction=tx).to_dict() or {}
        stamp = security_now()
        pending = dict(method="SMART_OTP", confirmed=False, enrollmentVersion=enrollment_id,
                         encryptedSmartSecret=encrypted, pinSalt=salt, pinHash=pin_hash,
                         lastUsedCounter=-1, failedAttempts=0, lockedUntil=None,
                         enrollmentExpiresAt=stamp + timedelta(minutes=5), createdAt=stamp)
        if previous.get("lockedUntil") and previous["lockedUntil"] > stamp:
            return 429, "SMART_OTP_LOCKED"
        if previous.get("confirmed"):
            if previous.get("method") == "SMART_OTP" or legacy_otp is None:
                return 409, "SMART_OTP_REPLACEMENT_REQUIRES_VERIFICATION"
            counter = matching_counter(previous, legacy_otp, stamp)
            if counter is None:
                tx.update(ref, failed_factor(previous, stamp))
                return 422, "OTP_INVALID_OR_REPLAYED"
            tx.update(ref, dict(smartMigration=pending, lastUsedCounter=counter,
                                failedAttempts=0, lockedUntil=None))
        else:
            if legacy_otp is not None:
                return 409, "TOTP_NOT_ACTIVE"
            tx.set(ref, pending)
        return None

    error = commit_transaction(db, commit)
    if error:
        raise HTTPException(*error)
    return {"enrollmentId": enrollment_id, "deviceSecret": secret.hex()}


def activate_smart_otp(db, user, enrollment_id, code):
    require_smart_otp(user["uid"])
    require_recent(user)
    ref = db.collection("securityFactors").document(user["uid"])

    @firestore.transactional
    def commit(tx):
        factor = ref.get(transaction=tx).to_dict() or {}
        stamp = security_now()
        migration = factor.get("confirmed") and factor.get("method") != "SMART_OTP"
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            return 429, "SMART_OTP_LOCKED"
        if migration:
            pending = factor.get("smartMigration") or {}
            if (pending.get("enrollmentVersion") != enrollment_id
                    or pending["enrollmentExpiresAt"] <= stamp):
                return 409, "SMART_OTP_ENROLLMENT_INVALID"
            if not hmac.compare_digest(smart_code(pending, "activate:" + enrollment_id), code):
                tx.update(ref, failed_factor(factor, stamp))
                return 422, "SMART_OTP_INVALID"
            tx.set(ref, dict(pending, confirmed=True))
            return None
        if (factor.get("method") != "SMART_OTP" or factor.get("enrollmentVersion") != enrollment_id):
            return 409, "SMART_OTP_ENROLLMENT_INVALID"
        if factor["enrollmentExpiresAt"] <= stamp and not factor.get("confirmed"):
            return 409, "SMART_OTP_ENROLLMENT_INVALID"
        if not hmac.compare_digest(smart_code(factor, "activate:" + enrollment_id), code):
            tx.update(ref, failed_factor(factor, stamp))
            return 422, "SMART_OTP_INVALID"
        if not factor.get("confirmed"):
            tx.update(ref, dict(confirmed=True, failedAttempts=0, lockedUntil=None))
        return None

    error = commit_transaction(db, commit)
    if error:
        raise HTTPException(*error)
    return {"confirmed": True}


def verify_smart_otp(factor, pin, message, code):
    valid_pin = hmac.compare_digest(smart_pin_digest(pin, factor["pinSalt"]), factor["pinHash"])
    valid_code = hmac.compare_digest(smart_code(factor, message), code)
    return valid_pin and valid_code


def factor_status(db, uid):
    factor = db.collection("securityFactors").document(uid).get().to_dict() or {}
    return {
        "confirmed": factor.get("confirmed", False),
        "enrolled": bool(factor),
        "enrollmentVersion": pending_version(factor),
        "lockedUntil": factor.get("lockedUntil"),
    }


def pending_version(factor):
    if factor and not factor.get("confirmed"):
        return factor.get("enrollmentVersion", "legacy")
    return None


def enroll_totp(db, user, replace_version=None):
    require_recent(user)
    secret = pyotp.random_base32()
    encrypted = totp_cipher().encrypt(secret.encode()).decode()
    ref = db.collection("securityFactors").document(user["uid"])

    version = uuid4().hex

    @firestore.transactional
    def commit(tx):
        old = ref.get(transaction=tx).to_dict() or {}
        stamp = security_now()
        if old.get("confirmed") or (old and replace_version is None):
            raise HTTPException(409, "TOTP_ALREADY_ENROLLED_SUPPORT_REQUIRED")
        if replace_version != pending_version(old):
            raise HTTPException(409, "TOTP_VERSION_CONFLICT")
        if old.get("lockedUntil") and old["lockedUntil"] > stamp:
            raise HTTPException(429, "TOTP_LOCKED")
        tx.set(
            ref,
            dict(
                enrollmentVersion=version,
                encryptedTotpSecret=encrypted,
                confirmed=False,
                lastUsedCounter=-1,
                failedAttempts=old.get("failedAttempts", 0),
                lockedUntil=old.get("lockedUntil"),
                createdAt=stamp,
            ),
        )

    commit_transaction(db, commit)
    return {
        "otpauthUri": pyotp.TOTP(secret).provisioning_uri(user["uid"], issuer_name="MoneBank"),
        "enrollmentVersion": version,
    }


def failed_factor(factor, stamp):
    failures = factor.get("failedAttempts", 0) + 1
    return dict(
        failedAttempts=failures,
        lockedUntil=stamp + timedelta(minutes=5) if failures >= 5 else None,
    )


def activate_totp(db, user, code, version=None):
    require_recent(user)
    ref = db.collection("securityFactors").document(user["uid"])

    @firestore.transactional
    def commit(tx):
        factor = ref.get(transaction=tx).to_dict() or {}
        stamp = security_now()
        if not factor:
            return 409, "TOTP_NOT_ENROLLED"
        if factor.get("confirmed"):
            return 409, "TOTP_ALREADY_ACTIVE"
        if version is not None and version != pending_version(factor):
            return 409, "TOTP_VERSION_CONFLICT"
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            return 429, "TOTP_LOCKED"
        counter = matching_counter(factor, code, stamp)
        if counter is None:
            tx.update(ref, failed_factor(factor, stamp))
            return 422, "OTP_INVALID_OR_REPLAYED"
        tx.update(
            ref,
            dict(confirmed=True, lastUsedCounter=counter, failedAttempts=0, lockedUntil=None),
        )
        return 200, "ACTIVE"

    status, code = commit_transaction(db, commit)
    if status != 200:
        raise HTTPException(status, code)
    return {"confirmed": True}


def rate_limit(db, uid, ip, action, limit=30):
    """Durable uid and peer-IP windows; proxy headers never choose the identity."""
    stamp = int(security_now().timestamp()) // 60
    refs = [
        db.collection("securityRateLimits").document(
            hashlib.sha256(f"{action}:{kind}:{identity}:{stamp}".encode()).hexdigest()
        )
        for kind, identity in (("uid", uid), ("ip", ip))
    ]

    @firestore.transactional
    def commit(tx):
        counts = [(ref.get(transaction=tx).to_dict() or {}).get("count", 0) for ref in refs]
        if any(count >= limit for count in counts):
            return False
        for ref, count in zip(refs, counts):
            tx.set(
                ref,
                {
                    "count": count + 1,
                    "expiresAt": datetime.fromtimestamp((stamp + 2) * 60, timezone.utc),
                },
            )
        return True

    if not commit_transaction(db, commit):
        raise HTTPException(429, "RATE_LIMITED")


def phone_key(phone):
    """Versioned keyed lookup, unrelated to Firebase's password hashing."""
    import hmac
    from backend.schemas import normalize_phone

    key = os.environ.get("LOGIN_PHONE_INDEX_KEY", "")
    if len(key.encode()) < 32:
        raise HTTPException(503, "PHONE_LOGIN_NOT_CONFIGURED")
    return (
        "v1_" + hmac.new(key.encode(), normalize_phone(phone).encode(), hashlib.sha256).hexdigest()
    )


def firebase_password_request(settings, operation, payload):
    """Server-only Firebase REST call. Never returns/logs upstream error bodies."""
    import httpx

    if settings.mode == "emulator":
        base = (
            "http://"
            + os.environ["FIREBASE_AUTH_EMULATOR_HOST"]
            + "/identitytoolkit.googleapis.com/v1/accounts:"
        )
        api_key = "emulator-only-key"
    else:
        base = "https://identitytoolkit.googleapis.com/v1/accounts:"
        api_key = os.environ.get("FIREBASE_WEB_API_KEY", "")
        if not api_key:
            raise HTTPException(503, "PHONE_LOGIN_NOT_CONFIGURED")
    try:
        response = httpx.post(
            base + operation,
            params={"key": api_key},
            json=payload,
            timeout=15,
            follow_redirects=False,
        )
        if response.status_code == 429:
            raise HTTPException(429, "RATE_LIMITED")
        if response.status_code >= 500:
            raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE")
        if response.status_code != 200:
            return None
        return response.json()
    except (httpx.HTTPError, ValueError):
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None


def phone_identity(request, phone, action, limit):
    key = phone_key(phone)
    peer = request.client.host if request.client else "unknown"
    rate_limit(request.app.state.db, key, peer, action, limit=limit)
    record = (
        request.app.state.db.collection("loginPhones").document(key).get(timeout=5).to_dict() or {}
    )
    uid = record.get("uid") if record.get("state") == "ACTIVE" else None
    profile = (
        (request.app.state.db.collection("users").document(uid).get(timeout=5).to_dict() or {})
        if uid
        else {}
    )
    return uid, profile


def login_phone(request, payload):
    uid, profile = phone_identity(request, payload.phone, "phone-login", 10)
    if (
        not uid
        or profile.get("phone") != payload.phone
        or profile.get("status") != "ACTIVE"
        or profile.get("role") not in {"CUSTOMER", "OFFICER"}
        or not profile.get("email")
    ):
        raise HTTPException(401, "LOGIN_REQUIRED")
    result = firebase_password_request(
        request.app.state.settings,
        "signInWithPassword",
        {
            "email": profile["email"],
            "password": payload.password.get_secret_value(),
            "returnSecureToken": True,
        },
    )
    if not result or result.get("localId") != uid:
        raise HTTPException(401, "LOGIN_REQUIRED")
    try:
        claims = auth.verify_id_token(
            result["idToken"],
            app=request.app.state.firebase_app,
            check_revoked=True,
            clock_skew_seconds=CLOCK_SKEW_SECONDS,
        )
        if claims.get("uid") != uid:
            raise HTTPException(401, "LOGIN_REQUIRED")
        # Recheck after the external call; no transaction spans Firebase Auth.
        current = (
            request.app.state.db.collection("users").document(uid).get(timeout=5).to_dict() or {}
        )
        if (
            current.get("status") != "ACTIVE"
            or current.get("phone") != payload.phone
            or current.get("role") not in {"CUSTOMER", "OFFICER"}
        ):
            raise HTTPException(401, "LOGIN_REQUIRED")
        custom = auth.create_custom_token(uid, app=request.app.state.firebase_app)
        return {"customToken": custom.decode() if isinstance(custom, bytes) else custom}
    except (
        auth.InvalidIdTokenError,
        auth.RevokedIdTokenError,
        auth.UserDisabledError,
        auth.UserNotFoundError,
        KeyError,
    ):
        raise HTTPException(401, "LOGIN_REQUIRED") from None
    except (ValueError, GoogleAuthError):
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None


def reset_phone_password(request, payload):
    import hmac
    import unicodedata

    uid, profile = phone_identity(request, payload.phone, "phone-password-reset", 3)

    def name(value):
        return " ".join(unicodedata.normalize("NFC", value).split()).casefold()

    matches = (
        uid
        and profile.get("status") == "ACTIVE"
        and profile.get("phone") == payload.phone
        and profile.get("identityType") == payload.identityType
        and hmac.compare_digest(profile.get("identityNumber", ""), payload.identityNumber)
        and hmac.compare_digest(
            name(profile.get("displayName", "")).encode(),
            name(payload.displayName).encode(),
        )
    )
    if matches and profile.get("email"):
        try:
            identity = auth.get_user(uid, app=request.app.state.firebase_app)
        except auth.UserNotFoundError:
            return {"code": "RESET_INSTRUCTIONS_IF_MATCHED"}
        if not identity.disabled and identity.email == profile["email"]:
            # Only Firebase's email action code grants the right to change the password.
            result = firebase_password_request(
                request.app.state.settings,
                "sendOobCode",
                {"requestType": "PASSWORD_RESET", "email": identity.email},
            )
            if result is None:
                raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE")
    return {"code": "RESET_INSTRUCTIONS_IF_MATCHED"}
