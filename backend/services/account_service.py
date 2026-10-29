"""Account creation is atomic with its unique number reservation and request result."""

import hashlib
import json
import secrets
from datetime import datetime, timezone
from uuid import uuid4

from fastapi import HTTPException
from firebase_admin import firestore
from google.cloud.firestore_v1.base_query import FieldFilter
from backend.database import commit_transaction


def now():
    return datetime.now(timezone.utc)


def fingerprint(data):
    return hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest()


def account_number():
    return "10" + str(secrets.randbelow(10**10)).zfill(10)


def account_data(uid, kind, number):
    return dict(
        ownerUid=uid,
        accountNumber=number,
        type=kind,
        status="KYC_PENDING",
        currency="VND",
        balanceVnd=0,
        reservedVnd=0,
        createdAt=now(),
    )


def public_account(snapshot):
    data = snapshot.to_dict()
    allowed = (
        "ownerUid",
        "accountNumber",
        "type",
        "status",
        "currency",
        "balanceVnd",
        "reservedVnd",
    )
    result = {key: data[key] for key in allowed}
    result["id"] = snapshot.id
    result["availableVnd"] = (
        data["balanceVnd"] - data["reservedVnd"] if data["type"] == "CHECKING" else None
    )
    result["product"] = (
        {"principalVnd": 0, "state": "NOT_FUNDED"}
        if data["type"] == "SAVING"
        else {"outstandingVnd": 0, "state": "NOT_DISBURSED"} if data["type"] == "MORTGAGE" else None
    )
    return result


def list_accounts(db, uid):
    query = db.collection("accounts").where(filter=FieldFilter("ownerUid", "==", uid))
    return [public_account(s) for s in query.stream(timeout=10)]


def get_account(db, uid, account_id):
    snapshot = db.collection("accounts").document(account_id).get(timeout=5)
    if not snapshot.exists or snapshot.to_dict().get("ownerUid") != uid:
        raise HTTPException(404, "ACCOUNT_NOT_FOUND")
    return public_account(snapshot)


def require_transactable(profile, account):
    """Shared policy for the financial engine; pending/locked never permit money movement."""
    if (
        profile.get("status") != "ACTIVE"
        or profile.get("kycStatus") != "APPROVED"
        or account.get("status") != "ACTIVE"
    ):
        raise HTTPException(403, "KYC_OR_ACCOUNT_RESTRICTED")


def open_account(db, actor, uid, payload):
    ref = db.collection("provisioningRequests").document(payload.requestId)
    digest = fingerprint(dict(kind="OPEN_ACCOUNT", uid=uid, type=payload.type))
    account_id = uuid4().hex
    for _ in range(8):
        number = account_number()

        @firestore.transactional
        def commit(tx):
            request = ref.get(transaction=tx)
            profile = db.collection("users").document(uid).get(transaction=tx)
            number_ref = db.collection("accountNumbers").document(number)
            reservation = number_ref.get(transaction=tx)
            if request.exists:
                data = request.to_dict()
                if data.get("officerUid") != actor or data.get("payloadHash") != digest:
                    raise HTTPException(409, "REQUEST_CONFLICT")
                return {
                    key: data[key]
                    for key in ("requestId", "desiredUid", "accountId", "accountNumber", "state")
                }
            if (
                not profile.exists
                or profile.to_dict().get("role") != "CUSTOMER"
                or profile.to_dict().get("status") != "ACTIVE"
            ):
                raise HTTPException(409, "CUSTOMER_NOT_ACTIVE")
            if reservation.exists:
                return None
            result = dict(
                requestId=payload.requestId,
                desiredUid=uid,
                accountId=account_id,
                accountNumber=number,
                state="DONE",
            )
            tx.create(
                db.collection("accounts").document(account_id),
                account_data(uid, payload.type, number),
            )
            tx.create(number_ref, {"accountId": account_id})
            tx.create(
                ref,
                dict(
                    result,
                    officerUid=actor,
                    payloadHash=digest,
                    kind="OPEN_ACCOUNT",
                    createdAt=now(),
                ),
            )
            tx.create(
                db.collection("auditEvents").document(),
                dict(
                    actorUid=actor,
                    action="OPEN_ACCOUNT",
                    targetId=account_id,
                    changedFields=["account"],
                    reason="CUSTOMER_REQUEST",
                    createdAt=now(),
                ),
            )
            return result

        result = commit_transaction(db, commit)
        if result is not None:
            return result
    raise HTTPException(503, "ACCOUNT_NUMBER_RETRY")
