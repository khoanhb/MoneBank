"""Immutable intents and a single atomic money/authentication boundary."""

import hashlib
import json
from datetime import datetime, timedelta, timezone

from fastapi import HTTPException
from firebase_admin import firestore
from backend.database import commit_transaction
from backend.services.account_service import require_transactable
from backend import security
from google.cloud.firestore_v1.base_query import FieldFilter
from google.cloud.firestore_v1.field_path import FieldPath
import re

MAX_MONEY = 9_000_000_000_000


def now():
    return datetime.now(timezone.utc)


def digest(value):
    return hashlib.sha256(
        json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()


def operation_id(uid, key):
    return digest([uid, key])


def customer(profile):
    if profile.get("role") != "CUSTOMER" or profile.get("status") != "ACTIVE":
        raise HTTPException(403, "ACTIVE_CUSTOMER_REQUIRED")


def money_account(data):
    if (
        data.get("type") != "CHECKING"
        or data.get("currency") != "VND"
        or type(data.get("balanceVnd")) is not int
        or type(data.get("reservedVnd")) is not int
        or not 0 <= data["reservedVnd"] <= data["balanceVnd"] <= MAX_MONEY
    ):
        raise HTTPException(409, "ACCOUNT_MONEY_INVALID")


def owned_operation(snapshot, uid):
    if not snapshot.exists or snapshot.to_dict().get("ownerUid") != uid:
        raise HTTPException(404, "OPERATION_NOT_FOUND")
    return dict(snapshot.to_dict(), id=snapshot.id)


def get_operation(db, uid, oid):
    return owned_operation(db.collection("operations").document(oid).get(), uid)


def draft(db, uid, key, request):
    payload = request.model_dump()
    oid = operation_id(uid, key)
    ref = db.collection("operations").document(oid)
    payload_hash = digest([uid, payload])

    @firestore.transactional
    def commit(tx):
        old = ref.get(transaction=tx)
        if old.exists:
            result = owned_operation(old, uid)
            if result["payloadHash"] != payload_hash:
                raise HTTPException(409, "IDEMPOTENCY_CONFLICT")
            return result
        profile = db.collection("users").document(uid).get(transaction=tx).to_dict() or {}
        source = db.collection("accounts").document(payload["sourceAccountId"]).get(transaction=tx)
        number = (
            db.collection("accountNumbers")
            .document(payload["targetAccountNumber"])
            .get(transaction=tx)
        )
        if not source.exists or source.to_dict().get("ownerUid") != uid:
            raise HTTPException(404, "ACCOUNT_NOT_FOUND")
        if not number.exists:
            raise HTTPException(404, "RECIPIENT_NOT_FOUND")
        target_id = number.to_dict()["accountId"]
        target = db.collection("accounts").document(target_id).get(transaction=tx)
        if not target.exists:
            raise HTTPException(404, "RECIPIENT_NOT_FOUND")
        target_data = target.to_dict()
        recipient = (
            db.collection("users").document(target_data["ownerUid"]).get(transaction=tx).to_dict()
            or {}
        )
        customer(profile)
        customer(recipient)
        require_transactable(profile, source.to_dict())
        require_transactable(recipient, target_data)
        money_account(source.to_dict())
        money_account(target_data)
        if target_id == source.id:
            raise HTTPException(422, "SELF_TRANSFER_UNSUPPORTED")
        stamp = now()
        result = dict(
            id=oid,
            ownerUid=uid,
            idempotencyKeyHash=digest(key),
            payloadHash=payload_hash,
            kind=payload["kind"],
            payload=payload,
            targetAccountId=target_id,
            sourceAccountNumber=source.to_dict()["accountNumber"],
            recipientName=recipient.get("displayName", ""),
            feeVnd=0,
            requiresBiometric=payload["amountVnd"] > 10_000_000,
            createdAt=stamp,
            expiresAt=stamp + timedelta(minutes=5),
            state="AWAITING_AUTH",
            attempts=0,
        )
        tx.create(ref, result)
        return result

    return commit_transaction(db, commit)


def confirm(db, uid, oid, code, proof_id=None):
    ref = db.collection("operations").document(oid)
    factor_ref = db.collection("securityFactors").document(uid)

    @firestore.transactional
    def commit(tx):
        op = owned_operation(ref.get(transaction=tx), uid)
        # A committed result survives retry, factor lockout and operation expiry.
        if op["state"] == "SUCCEEDED":
            return op, None
        if op["state"] != "AWAITING_AUTH":
            return op, None
        profile = db.collection("users").document(uid).get(transaction=tx).to_dict() or {}
        factor = factor_ref.get(transaction=tx).to_dict() or {}
        payload = op["payload"]
        source_ref = db.collection("accounts").document(payload["sourceAccountId"])
        target_ref = db.collection("accounts").document(op["targetAccountId"])
        source = source_ref.get(transaction=tx).to_dict() or {}
        target = target_ref.get(transaction=tx).to_dict() or {}
        number = (
            db.collection("accountNumbers")
            .document(payload["targetAccountNumber"])
            .get(transaction=tx)
            .to_dict()
            or {}
        )
        recipient = (
            (
                db.collection("users").document(target["ownerUid"]).get(transaction=tx).to_dict()
                or {}
            )
            if target
            else {}
        )
        proof_ref = db.collection("biometricProofs").document(proof_id) if proof_id else None
        proof = proof_ref.get(transaction=tx).to_dict() if proof_ref else None
        stamp = now()

        # Every read above precedes every possible write below.
        def reject(reason, state="REJECTED"):
            changes = dict(state=state, reason=reason)
            tx.update(ref, changes)
            return dict(op, **changes), None

        if op["expiresAt"] <= stamp:
            return reject("OPERATION_EXPIRED", "EXPIRED")
        try:
            customer(profile)
            customer(recipient)
            require_transactable(profile, source)
            require_transactable(recipient, target)
            money_account(source)
            money_account(target)
        except HTTPException as error:
            return reject(error.detail)
        if (
            source.get("ownerUid") != uid
            or source_ref.id == target_ref.id
            or number.get("accountId") != target_ref.id
            or target.get("accountNumber") != payload["targetAccountNumber"]
            or digest([uid, payload]) != op["payloadHash"]
            or type(payload.get("amountVnd")) is not int
            or not 0 < payload["amountVnd"] <= MAX_MONEY
        ):
            return reject("OPERATION_BINDING_INVALID")
        if not factor.get("confirmed"):
            return op, (403, "TOTP_NOT_ACTIVE")
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            return op, (429, "TOTP_LOCKED")
        if payload["amountVnd"] > 10_000_000:
            if not (
                proof
                and proof.get("ownerUid") == uid
                and proof.get("operationId") == oid
                and proof.get("payloadHash") == op["payloadHash"]
                and profile.get("kycVersion") is not None
                and proof.get("kycVersion") == profile["kycVersion"]
                and proof.get("expiresAt")
                and proof["expiresAt"] > stamp
                and not proof.get("consumedAt")
            ):
                return op, (403, "BIOMETRIC_PROOF_REQUIRED")
        counter = security.matching_counter(factor, code, stamp)
        if counter is None:
            changes = dict(attempts=op["attempts"] + 1, reason="OTP_INVALID_OR_REPLAYED")
            if changes["attempts"] >= 5:
                changes["state"] = "REJECTED"
            tx.update(ref, changes)
            tx.update(factor_ref, security.failed_factor(factor, stamp))
            return dict(op, **changes), (422, "OTP_INVALID_OR_REPLAYED")
        amount = payload["amountVnd"]
        if source["balanceVnd"] - source["reservedVnd"] < amount:
            return reject("INSUFFICIENT_FUNDS")
        if target["balanceVnd"] + amount > MAX_MONEY:
            return reject("BALANCE_OVERFLOW")
        source_after, target_after = source["balanceVnd"] - amount, target["balanceVnd"] + amount
        transaction_ref = db.collection("transactions").document(oid)
        record = dict(
            id=oid,
            operationId=oid,
            kind=op["kind"],
            sourceAccountId=source_ref.id,
            targetAccountId=target_ref.id,
            sourceOwnerUid=uid,
            targetOwnerUid=target["ownerUid"],
            sourceAccountNumber=op["sourceAccountNumber"],
            targetAccountNumber=payload["targetAccountNumber"],
            recipientName=op["recipientName"],
            memo=payload["memo"],
            participantUids=list(dict.fromkeys([uid, target["ownerUid"]])),
            amountVnd=amount,
            currency="VND",
            status="SUCCEEDED",
            createdAt=stamp,
            completedAt=stamp,
            simulation=True,
            feeVnd=0,
        )
        tx.update(source_ref, {"balanceVnd": source_after})
        tx.update(target_ref, {"balanceVnd": target_after})
        tx.create(transaction_ref, record)
        for side, aid, balance in (
            ("DEBIT", source_ref.id, source_after),
            ("CREDIT", target_ref.id, target_after),
        ):
            tx.create(
                transaction_ref.collection("entries").document(side.lower()),
                dict(accountId=aid, side=side, amountVnd=amount, balanceAfterVnd=balance),
            )
        tx.update(factor_ref, dict(lastUsedCounter=counter, failedAttempts=0, lockedUntil=None))
        if payload["amountVnd"] > 10_000_000:
            tx.update(proof_ref, {"consumedAt": stamp})
        changes = dict(state="SUCCEEDED", transactionId=oid, completedAt=stamp, reason=None)
        tx.update(ref, changes)
        return dict(op, **changes), None

    result, error = commit_transaction(db, commit)
    if error:
        raise HTTPException(*error)
    return result


def recipient(db, number):
    reservation = db.collection("accountNumbers").document(number).get().to_dict() or {}
    if not reservation:
        raise HTTPException(404, "RECIPIENT_NOT_FOUND")
    account = db.collection("accounts").document(reservation["accountId"]).get().to_dict() or {}
    if not account or account.get("status") != "ACTIVE" or account.get("type") != "CHECKING":
        raise HTTPException(404, "RECIPIENT_NOT_FOUND")
    profile = db.collection("users").document(account["ownerUid"]).get().to_dict() or {}
    customer(profile)
    require_transactable(profile, account)
    return {
        "accountNumber": number,
        "displayName": profile.get("displayName", ""),
        "bank": "MONEBANK",
    }


def transaction_detail(db, uid, tid):
    snapshot = db.collection("transactions").document(tid).get()
    data = snapshot.to_dict() or {}
    if uid not in data.get("participantUids", []):
        raise HTTPException(404, "TRANSACTION_NOT_FOUND")
    return dict(
        data,
        id=snapshot.id,
        entries=[s.to_dict() for s in snapshot.reference.collection("entries").stream()],
    )


def history(db, uid, month, cursor=None, limit=20):
    if not re.fullmatch(r"[0-9]{4}-(0[1-9]|1[0-2])", month):
        raise HTTPException(422, "INVALID_MONTH")
    year, m = map(int, month.split("-"))
    if not 2000 <= year <= 2100:
        raise HTTPException(422, "INVALID_MONTH")
    vn = timezone(timedelta(hours=7))
    start = datetime(year, m, 1, tzinfo=vn)
    end = datetime(year + (m == 12), 1 if m == 12 else m + 1, 1, tzinfo=vn)
    query = (
        db.collection("transactions")
        .where(filter=FieldFilter("participantUids", "array_contains", uid))
        .where(filter=FieldFilter("createdAt", ">=", start))
        .where(filter=FieldFilter("createdAt", "<", end))
        .order_by("createdAt", direction=firestore.Query.DESCENDING)
        .order_by(FieldPath.document_id(), direction=firestore.Query.DESCENDING)
    )
    if cursor:
        snap = db.collection("transactions").document(cursor).get()
        data = snap.to_dict() or {}
        if uid not in data.get("participantUids", []) or not start <= data["createdAt"] < end:
            raise HTTPException(422, "INVALID_CURSOR")
        query = query.start_after(snap)
    rows = list(query.limit(limit + 1).stream())
    return {
        "transactions": [dict(s.to_dict(), id=s.id) for s in rows[:limit]],
        "nextCursor": rows[limit - 1].id if len(rows) > limit else None,
    }
