from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from firebase_admin import auth
from firebase_admin.exceptions import FirebaseError
from google.api_core.exceptions import GoogleAPICallError, RetryError
from google.auth.exceptions import GoogleAuthError
import time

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
