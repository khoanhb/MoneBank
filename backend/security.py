from fastapi import Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from firebase_admin import auth
from firebase_admin.exceptions import FirebaseError
from google.api_core.exceptions import GoogleAPICallError, RetryError
from google.auth.exceptions import GoogleAuthError
import time


bearer = HTTPBearer(auto_error=False)
CLOCK_SKEW_SECONDS = 5


def principal(request: Request,
              authorization: HTTPAuthorizationCredentials | None = Depends(bearer)):
    if authorization is None:
        raise HTTPException(401, "LOGIN_REQUIRED", headers={"WWW-Authenticate": "Bearer"})
    try:
        claims = auth.verify_id_token(authorization.credentials,
                                      app=request.app.state.firebase_app, check_revoked=True,
                                      clock_skew_seconds=CLOCK_SKEW_SECONDS)
    except auth.CertificateFetchError:
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None
    except (auth.InvalidIdTokenError, auth.RevokedIdTokenError,
            auth.UserDisabledError, auth.UserNotFoundError, ValueError):
        raise HTTPException(401, "LOGIN_REQUIRED", headers={"WWW-Authenticate": "Bearer"}) from None
    except (FirebaseError, GoogleAuthError):
        raise HTTPException(503, "AUTH_SERVICE_UNAVAILABLE") from None
    # Auth emulator skips temporal validation in this SDK; enforce it in both modes.
    now = time.time()
    timestamps = [claims.get(key) for key in ("exp", "iat", "auth_time")]
    if (any(type(value) not in {int, float} for value in timestamps)
            or not timestamps[0] > now
            or not timestamps[1] <= now + CLOCK_SKEW_SECONDS
            or not timestamps[2] <= now + CLOCK_SKEW_SECONDS):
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
    return {"uid": claims["uid"], "role": profile["role"], "status": "ACTIVE"}


def officer(user=Depends(principal)):
    if user["role"] != "OFFICER":
        raise HTTPException(403, "OFFICER_REQUIRED")
    return user
