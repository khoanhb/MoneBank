"""Recoverable Admin Auth provisioning. No passwords, tokens or raw requests are persisted."""

from uuid import uuid4

from fastapi import HTTPException
from firebase_admin import auth, firestore
from firebase_admin.exceptions import FirebaseError
from google.api_core.exceptions import GoogleAPICallError, RetryError
from google.auth.exceptions import GoogleAuthError
from google.cloud.firestore_v1.base_query import FieldFilter

from backend.services.account_service import account_data, account_number, fingerprint, now
from backend.database import commit_transaction
from backend.security import phone_key


def public_profile(uid, data):
    result = dict(
        uid=uid,
        **{
            key: data.get(key, default)
            for key, default in {
                "role": "",
                "status": "",
                "displayName": "",
                "phone": "",
                "contactAddress": "",
                "email": "",
                "version": 0,
                "kycStatus": "NOT_SUBMITTED",
                "dateOfBirth": "",
                "identityType": "",
            }.items()
        },
    )
    number = data.get("identityNumber", "")
    result["identityNumberMasked"] = ("•" * (len(number) - 4) + number[-4:]) if number else ""
    return result


def client_profile(uid, data):
    """Only this projection may be written to the mobile-readable document."""
    if data.get("role") not in {"CUSTOMER", "OFFICER"} or data.get("status") not in {
        "ACTIVE",
        "LOCKED",
        "PROVISIONING",
    }:
        raise ValueError("Explicit supported role and status are required")
    result = public_profile(uid, data)
    if type(result["version"]) is not int or result["version"] < 0:
        raise ValueError("Invalid profile version")
    if any(not isinstance(value, str) for key, value in result.items() if key != "version"):
        raise ValueError("Invalid profile field type")
    return result


def get_profile(db, uid):
    snapshot = db.collection("users").document(uid).get(timeout=5)
    if not snapshot.exists:
        raise HTTPException(404, "CUSTOMER_NOT_FOUND")
    return public_profile(uid, snapshot.to_dict())


def patch_profile(db, actor, uid, payload, officer=False):
    ref = db.collection("users").document(uid)
    changes = payload.model_dump(exclude_unset=True, exclude={"version", "reason"})
    audit = db.collection("auditEvents").document()

    @firestore.transactional
    def commit(tx):
        snapshot = ref.get(transaction=tx)
        if not snapshot.exists or snapshot.to_dict().get("role") != "CUSTOMER":
            raise HTTPException(404, "CUSTOMER_NOT_FOUND")
        data = snapshot.to_dict()
        if data.get("status") != "ACTIVE":
            raise HTTPException(409, "CUSTOMER_NOT_ACTIVE")
        if data.get("version", 0) != payload.version:
            raise HTTPException(409, "PROFILE_VERSION_CONFLICT")
        updates = dict(changes, version=payload.version + 1, updatedAt=now())
        tx.update(ref, updates)
        tx.set(
            db.collection("clientProfiles").document(uid),
            client_profile(uid, dict(data, **updates)),
        )
        tx.create(
            audit,
            dict(
                actorUid=actor,
                action="OFFICER_PROFILE_UPDATE" if officer else "SELF_PROFILE_UPDATE",
                targetId=uid,
                changedFields=sorted(changes),
                reason=payload.reason if officer else "SELF_SERVICE",
                createdAt=now(),
            ),
        )
        return public_profile(uid, dict(data, **updates))

    return commit_transaction(db, commit)


def search_customers(db, firebase_app, query):
    # Exact email or phone only. Bounded result, no prefix scan or directory dump.
    field = "email" if "@" in query else "phone"
    query = query.strip().lower()
    if field == "phone":
        from backend.schemas import normalize_phone

        try:
            query = normalize_phone(query)
        except ValueError:
            raise HTTPException(422, "EXACT_EMAIL_OR_PHONE_REQUIRED") from None
    if len(query) < 5:
        raise HTTPException(422, "EXACT_EMAIL_OR_PHONE_REQUIRED")
    rows = (
        db.collection("users")
        .where(filter=FieldFilter(field, "==", query))
        .limit(20)
        .stream(timeout=10)
    )
    results = [
        public_profile(s.id, s.to_dict())
        for s in rows
        if s.to_dict().get("role") == "CUSTOMER" and s.to_dict().get("status") == "ACTIVE"
    ]
    if results or field != "email":
        return results
    # Session-only profiles created before contact fields were introduced may
    # lack an email index field. Exact Admin lookup supports them without a scan
    # or rewriting existing identities/profiles as a side effect of search.
    try:
        identity = auth.get_user_by_email(query, app=firebase_app)
    except auth.UserNotFoundError:
        return []
    except ValueError:
        raise HTTPException(422, "EXACT_EMAIL_OR_PHONE_REQUIRED") from None
    snapshot = db.collection("users").document(identity.uid).get(timeout=5)
    data = snapshot.to_dict() or {}
    if identity.disabled or data.get("role") != "CUSTOMER" or data.get("status") != "ACTIVE":
        return []
    return [public_profile(identity.uid, dict(data, email=identity.email))]


def request_result(data):
    return {
        key: data.get(key)
        for key in ("requestId", "desiredUid", "accountId", "accountNumber", "state", "errorCode")
    }


def get_request(db, actor, request_id):
    s = db.collection("provisioningRequests").document(request_id).get(timeout=5)
    if not s.exists or s.to_dict().get("officerUid") != actor:
        raise HTTPException(404, "REQUEST_NOT_FOUND")
    return request_result(s.to_dict())


def provision(db, firebase_app, actor, payload):
    ref = db.collection("provisioningRequests").document(payload.requestId)
    values = payload.model_dump(exclude={"requestId"})
    digest = fingerprint(dict(values, kind="CUSTOMER"))
    login_ref = db.collection("loginPhones").document(phone_key(payload.phone))

    @firestore.transactional
    def reserve(tx):
        snapshot = ref.get(transaction=tx)
        login = login_ref.get(transaction=tx)
        if snapshot.exists:
            data = snapshot.to_dict()
            if data.get("officerUid") != actor or data.get("payloadHash") != digest:
                raise HTTPException(409, "REQUEST_CONFLICT")
            return data
        if login.exists:
            raise HTTPException(409, "PHONE_ALREADY_EXISTS")
        data = dict(
            requestId=payload.requestId,
            officerUid=actor,
            desiredUid=uuid4().hex,
            accountId=uuid4().hex,
            state="RESERVED",
            payloadHash=digest,
            kind="CUSTOMER",
            createdAt=now(),
            errorCode=None,
        )
        tx.create(ref, data)
        tx.create(
            login_ref,
            dict(uid=data["desiredUid"], requestId=payload.requestId, state="RESERVED"),
        )
        return data

    data = commit_transaction(db, reserve)
    uid = data["desiredUid"]
    if data["state"] == "DONE":
        return request_result(data)
    if data["state"] == "EMAIL_CONFLICT":
        raise HTTPException(409, "EMAIL_ALREADY_EXISTS")

    ranks = {"RESERVED": 0, "AUTH_CREATED": 1, "PROFILE_READY": 2, "DONE": 3}

    def advance(state):
        @firestore.transactional
        def commit(tx):
            current = ref.get(transaction=tx).to_dict()
            if ranks.get(current["state"], -1) < ranks[state]:
                tx.update(ref, dict(state=state, errorCode=None, updatedAt=now()))

        commit_transaction(db, commit)

    try:
        try:
            identity = auth.get_user(uid, app=firebase_app)
        except auth.UserNotFoundError:
            try:
                identity = auth.create_user(
                    uid=uid,
                    email=payload.email,
                    password=payload.password.get_secret_value(),
                    disabled=True,
                    app=firebase_app,
                )
            except (auth.UidAlreadyExistsError, auth.EmailAlreadyExistsError) as conflict:
                # A concurrent attempt of this SAME reservation may have created Auth.
                # An unrelated existing email must never be adopted or deleted.
                try:
                    identity = auth.get_user(uid, app=firebase_app)
                except auth.UserNotFoundError:
                    raise conflict from None
        if identity.email != payload.email:
            raise HTTPException(409, "IDENTITY_CONFLICT")
        advance("AUTH_CREATED")
        for _ in range(8):
            number = account_number()

            @firestore.transactional
            def create_profile(tx):
                current = ref.get(transaction=tx).to_dict()
                profile_ref = db.collection("users").document(uid)
                profile = profile_ref.get(transaction=tx)
                number_ref = db.collection("accountNumbers").document(number)
                used = number_ref.get(transaction=tx)
                if ranks.get(current["state"], -1) >= ranks["PROFILE_READY"]:
                    return True
                if profile.exists:
                    raise HTTPException(409, "PROFILE_CONFLICT")
                if used.exists:
                    return False
                profile_data = dict(
                    role="CUSTOMER",
                    status="PROVISIONING",
                    kycStatus="NOT_SUBMITTED",
                    version=0,
                    createdAt=now(),
                    **{
                        k: values[k]
                        for k in (
                            "email",
                            "displayName",
                            "phone",
                            "contactAddress",
                            "dateOfBirth",
                            "identityType",
                            "identityNumber",
                        )
                    },
                )
                tx.create(profile_ref, profile_data)
                tx.set(
                    db.collection("clientProfiles").document(uid), client_profile(uid, profile_data)
                )
                tx.create(
                    db.collection("accounts").document(data["accountId"]),
                    account_data(uid, payload.type, number),
                )
                tx.create(number_ref, {"accountId": data["accountId"]})
                tx.update(
                    ref,
                    dict(
                        state="PROFILE_READY",
                        accountNumber=number,
                        errorCode=None,
                        updatedAt=now(),
                    ),
                )
                return True

            if commit_transaction(db, create_profile):
                break
        else:
            raise HTTPException(503, "ACCOUNT_NUMBER_RETRY")
        # Retrying an enabled identity does not reset password, claims or disabled state backwards.
        auth.update_user(uid, disabled=False, app=firebase_app)

        @firestore.transactional
        def finish(tx):
            current = ref.get(transaction=tx).to_dict()
            login = login_ref.get(transaction=tx).to_dict() or {}
            profile_ref = db.collection("users").document(uid)
            profile = profile_ref.get(transaction=tx).to_dict() or {}
            if login.get("uid") != uid or login.get("requestId") != payload.requestId:
                raise HTTPException(409, "PHONE_RESERVATION_CONFLICT")
            if current["state"] != "DONE":
                tx.update(profile_ref, {"status": "ACTIVE"})
                tx.set(
                    db.collection("clientProfiles").document(uid),
                    client_profile(uid, dict(profile, status="ACTIVE")),
                )
                tx.update(login_ref, {"state": "ACTIVE"})
                tx.update(ref, dict(state="DONE", errorCode=None, updatedAt=now()))
                tx.create(
                    db.collection("auditEvents").document(payload.requestId),
                    dict(
                        actorUid=actor,
                        action="PROVISION_CUSTOMER",
                        targetId=uid,
                        changedFields=["profile", "account"],
                        reason="CUSTOMER_REQUEST",
                        createdAt=now(),
                    ),
                )

        commit_transaction(db, finish)
    except auth.EmailAlreadyExistsError:

        @firestore.transactional
        def email_conflict(tx):
            current = ref.get(transaction=tx).to_dict()
            if current["state"] == "RESERVED":
                tx.update(
                    ref,
                    dict(state="EMAIL_CONFLICT", errorCode="EMAIL_ALREADY_EXISTS", updatedAt=now()),
                )

        commit_transaction(db, email_conflict)
        raise HTTPException(409, "EMAIL_ALREADY_EXISTS") from None
    except (FirebaseError, GoogleAPICallError, RetryError, GoogleAuthError):
        try:

            @firestore.transactional
            def record_error(tx):
                current = ref.get(transaction=tx).to_dict()
                if current["state"] not in {"DONE", "EMAIL_CONFLICT"}:
                    tx.update(ref, dict(errorCode="DEPENDENCY_UNAVAILABLE", updatedAt=now()))

            commit_transaction(db, record_error)
        except (FirebaseError, GoogleAPICallError, RetryError, GoogleAuthError):
            pass  # A database outage can also prevent diagnostic persistence.
        raise
    # Unexpected dependency errors are sanitized by the API boundary. The durable last
    # committed state is authoritative; retry uses the same desiredUid and accountId.
    return get_request(db, actor, payload.requestId)


def birthday_greeting(db, uid):
    from datetime import date, timezone, timedelta

    today = now().astimezone(timezone(timedelta(hours=7))).date()
    ref = db.collection("users").document(uid)

    @firestore.transactional
    def commit(tx):
        profile = ref.get(transaction=tx).to_dict() or {}
        try:
            birth = date.fromisoformat(profile.get("dateOfBirth", ""))
        except ValueError:
            return {"eventId": "", "message": ""}
        if profile.get("status") != "ACTIVE" or (birth.month, birth.day) != (
            today.month,
            today.day,
        ):
            return {"eventId": "", "message": ""}
        if profile.get("lastBirthdayGreetingYear") != today.year:
            tx.update(ref, {"lastBirthdayGreetingYear": today.year})
        # Stable replay lets the app recover a lost response and deduplicate display locally.
        name = profile.get("displayName", "").strip()
        return {
            "eventId": f"birthday-{today.year}",
            "message": f"Chúc mừng sinh nhật {name}! MoneBank chúc bạn tuổi mới nhiều sức khỏe và niềm vui.",
        }

    return commit_transaction(db, commit)
