"""Immutable intents and a single atomic money/authentication boundary."""

import hashlib
import json
from uuid import uuid4
from datetime import datetime, timedelta, timezone

from fastapi import HTTPException
from firebase_admin import firestore
from backend.database import commit_transaction
from backend.services.account_service import require_transactable
from backend.services import account_service as products
from backend.services import integration_service as services
from backend import security
from backend.services.kyc_service import valid_proof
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
    ref = db.collection("operations").document(oid)

    @firestore.transactional
    def read(tx):
        operation = owned_operation(ref.get(transaction=tx), uid)
        if operation["state"] == "AWAITING_AUTH" and operation["expiresAt"] <= now():
            changes = dict(state="EXPIRED", reason="OPERATION_EXPIRED")
            tx.update(ref, changes)
            if operation["kind"] in services.KINDS:
                tx.update(db.collection("orders").document(oid), changes)
            return dict(operation, **changes)
        return operation

    return commit_transaction(db, read)


def draft(db, uid, key, request, provider=None):
    if request.kind == "EXTERNAL_TRANSFER":
        return draft_external(db, uid, key, request, provider)
    if request.kind != "INTERNAL_TRANSFER":
        return draft_product(db, uid, key, request)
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


def draft_product(db, uid, key, request):
    raw = request.model_dump()
    oid = operation_id(uid, key)
    ref = db.collection("operations").document(oid)
    request_hash = digest([uid, raw])

    @firestore.transactional
    def commit(tx):
        old = ref.get(transaction=tx)
        if old.exists:
            result = owned_operation(old, uid)
            if result.get("requestHash") != request_hash:
                raise HTTPException(409, "IDEMPOTENCY_CONFLICT")
            return result
        profile = db.collection("users").document(uid).get(transaction=tx).to_dict() or {}
        customer(profile)
        stamp = now()
        context = (services.service_plan(db, tx, uid, raw, stamp, oid) if raw["kind"] in services.KINDS
                   else products.product_plan(db, tx, uid, raw, stamp, oid))
        validate_movement(context, profile, uid)
        payload = dict(raw, amountVnd=context["amount"], targetAccountNumber=context["targetNumber"])
        result = dict(id=oid, ownerUid=uid, idempotencyKeyHash=digest(key), requestHash=request_hash,
                      payloadHash=digest([uid, payload]), kind=raw["kind"], payload=payload,
                      sourceAccountNumber=context["sourceNumber"], recipientName=context["recipientName"],
                      targetAccountId=context["targetId"], quote=context["quote"], quoteHash=digest(context["quote"]),
                      feeVnd=0, requiresBiometric=context["amount"] > 10_000_000, createdAt=stamp,
                      expiresAt=stamp + timedelta(minutes=5), state="AWAITING_AUTH", attempts=0)
        tx.create(ref, result)
        for action, target, changes in context.get("draftWrites", []):
            getattr(tx, action)(target, changes)
        return result
    return commit_transaction(db, commit)


def validate_movement(context, profile, uid):
    if sum(context["deltas"].values()) != 0 or not 0 < context["amount"] <= MAX_MONEY:
        raise HTTPException(409, "MOVEMENT_INVALID")
    for aid, delta in context["deltas"].items():
        account = context["accounts"][aid]
        if (account.get("currency") != "VND" or type(account.get("balanceVnd")) is not int
                or type(account.get("reservedVnd")) is not int
                or not 0 <= account["reservedVnd"] <= account["balanceVnd"] <= MAX_MONEY):
            raise HTTPException(409, "ACCOUNT_MONEY_INVALID")
        if account.get("ownerUid") == uid:
            require_transactable(profile, account)
        if account["balanceVnd"] + min(0, delta) < account["reservedVnd"]:
            raise HTTPException(409, "DEMO_FUND_INSUFFICIENT" if account.get("type") == "SYSTEM" else "INSUFFICIENT_FUNDS")
        if account["balanceVnd"] + delta > MAX_MONEY:
            raise HTTPException(409, "BALANCE_OVERFLOW")


def internal_context(db, tx, uid, op, profile):
    payload = op["payload"]
    source_id, target_id = payload["sourceAccountId"], op["targetAccountId"]
    source = db.collection("accounts").document(source_id).get(transaction=tx).to_dict() or {}
    target = db.collection("accounts").document(target_id).get(transaction=tx).to_dict() or {}
    number = db.collection("accountNumbers").document(payload["targetAccountNumber"]).get(transaction=tx).to_dict() or {}
    recipient_profile = (db.collection("users").document(target["ownerUid"]).get(transaction=tx).to_dict() or {}) if target else {}
    customer(recipient_profile)
    require_transactable(profile, source)
    require_transactable(recipient_profile, target)
    money_account(source)
    money_account(target)
    if (source.get("ownerUid") != uid or source_id == target_id
            or source.get("accountNumber") != op["sourceAccountNumber"]
            or number.get("accountId") != target_id or target.get("accountNumber") != payload["targetAccountNumber"]):
        raise HTTPException(409, "OPERATION_BINDING_INVALID")
    amount = payload["amountVnd"]
    return dict(accounts={source_id: source, target_id: target},
                deltas={source_id: -amount, target_id: amount}, writes=[], amount=amount,
                sourceId=source_id, targetId=target_id, sourceOwner=uid, targetOwner=target["ownerUid"],
                sourceNumber=op["sourceAccountNumber"], targetNumber=payload["targetAccountNumber"],
                recipientName=op["recipientName"])


EXTERNAL_VAULT = "demo-external-clearing"


def external_context(db, tx, uid, op, profile):
    payload = op["payload"]
    aid = payload["sourceAccountId"]
    account = db.collection("accounts").document(aid).get(transaction=tx).to_dict() or {}
    clearing = db.collection("accounts").document(EXTERNAL_VAULT).get(transaction=tx).to_dict() or {}
    if account.get("ownerUid") != uid:
        raise HTTPException(404, "ACCOUNT_NOT_FOUND")
    require_transactable(profile, account)
    money_account(account)
    if (account.get("accountNumber") != op["sourceAccountNumber"] or payload.get("targetBank") != "DEMOBANK"
            or clearing.get("ownerUid") != "__bank__" or clearing.get("type") != "SYSTEM"
            or clearing.get("purpose") != "EXTERNAL" or clearing.get("status") != "ACTIVE"):
        raise HTTPException(409, "OPERATION_BINDING_INVALID")
    amount = payload["amountVnd"]
    return dict(accounts={aid: account, EXTERNAL_VAULT: clearing}, deltas={aid: -amount, EXTERNAL_VAULT: amount},
                writes=[], amount=amount, sourceId=aid, targetId=EXTERNAL_VAULT, sourceOwner=uid,
                targetOwner="__bank__", sourceNumber=op["sourceAccountNumber"],
                targetNumber=payload["targetAccountNumber"], recipientName=op["recipientName"])


def draft_external(db, uid, key, request, provider=None):
    payload = request.model_dump()
    oid = operation_id(uid, key)
    ref = db.collection("operations").document(oid)
    hashed = digest([uid, payload])
    def existing(snap):
        result = owned_operation(snap, uid)
        if result["payloadHash"] != hashed:
            raise HTTPException(409, "IDEMPOTENCY_CONFLICT")
        return result
    old = ref.get()
    if old.exists:
        return existing(old)
    # Authorize the local owner before any provider lookup, outside the DB transaction.
    profile = db.collection("users").document(uid).get().to_dict() or {}
    source = db.collection("accounts").document(payload["sourceAccountId"]).get().to_dict() or {}
    customer(profile)
    if source.get("ownerUid") != uid:
        raise HTTPException(404, "ACCOUNT_NOT_FOUND")
    require_transactable(profile, source)
    recipient = services.external_lookup(payload["targetAccountNumber"], provider)
    @firestore.transactional
    def commit(tx):
        previous = ref.get(transaction=tx)
        if previous.exists:
            return existing(previous)
        current = db.collection("users").document(uid).get(transaction=tx).to_dict() or {}
        customer(current)
        stamp = now()
        op = dict(id=oid, ownerUid=uid, idempotencyKeyHash=digest(key), payloadHash=hashed,
                  kind="EXTERNAL_TRANSFER", payload=payload, sourceAccountNumber=source.get("accountNumber"),
                  recipientName=recipient["displayName"], feeVnd=0, requiresBiometric=payload["amountVnd"] > 10_000_000,
                  createdAt=stamp, expiresAt=stamp + timedelta(minutes=5), state="AWAITING_AUTH", attempts=0)
        context = external_context(db, tx, uid, op, current)
        validate_movement(context, current, uid)
        tx.create(ref, op)
        return op
    return commit_transaction(db, commit)


def external_record(op, profile, stamp):
    p = op["payload"]
    return dict(id=op["id"], operationId=op["id"], kind=op["kind"], sourceAccountId=p["sourceAccountId"],
                targetAccountId=EXTERNAL_VAULT, sourceOwnerUid=op["ownerUid"], targetOwnerUid="__bank__",
                sourceAccountNumber=op["sourceAccountNumber"], targetAccountNumber=p["targetAccountNumber"],
                recipientName=op["recipientName"], senderName=profile.get("displayName", ""), memo=p["memo"],
                participantUids=[op["ownerUid"]], amountVnd=p["amountVnd"], currency="VND", status="PENDING_EXTERNAL",
                createdAt=stamp, completedAt=None, simulation=True, feeVnd=0, targetBank="DEMOBANK")


def hold_external(db, tx, op, context, profile, factor_ref, counter, proof_ref, stamp):
    oid, uid = op["id"], op["ownerUid"]
    amount = context["amount"]
    account = context["accounts"][context["sourceId"]]
    record = external_record(op, profile, stamp)
    body = dict(transferId=oid, sourceBank="MONEBANK", sourceAccountNumber=op["sourceAccountNumber"],
                targetAccountNumber=context["targetNumber"], senderName=record["senderName"],
                amountVnd=amount, currency="VND", memo=record["memo"])
    tx.update(db.collection("accounts").document(context["sourceId"]), dict(reservedVnd=account["reservedVnd"] + amount))
    tx.create(db.collection("outbox").document(oid), dict(state="PENDING", payload=body, payloadHash=digest(body),
              ownerUid=uid, sourceAccountId=context["sourceId"], attempts=0, nextAttemptAt=stamp,
              leaseUntil=None, leaseToken=None, createdAt=stamp))
    tx.create(db.collection("transactions").document(oid), record)
    tx.create(db.collection("clientProfiles").document(uid).collection("history").document(oid), mobile_history(record, uid, []))
    tx.update(factor_ref, dict(lastUsedCounter=counter, failedAttempts=0, lockedUntil=None))
    if amount > 10_000_000:
        tx.update(proof_ref, {"consumedAt": stamp})
    changes = dict(state="PENDING_EXTERNAL", authorizedAt=stamp, reason=None, transactionId=oid)
    tx.update(db.collection("operations").document(oid), changes)
    return dict(op, **changes), None


def finish_external(db, job, receipt):
    oid = job["id"]
    outbox_ref = db.collection("outbox").document(oid)
    ref = db.collection("operations").document(oid)
    record_ref = db.collection("transactions").document(oid)
    @firestore.transactional
    def commit(tx):
        current = outbox_ref.get(transaction=tx).to_dict() or {}
        if current.get("state") != "PENDING" or current.get("leaseToken") != job["leaseToken"]:
            return
        op = ref.get(transaction=tx).to_dict() or {}
        record = record_ref.get(transaction=tx).to_dict() or {}
        source_ref = db.collection("accounts").document(job["sourceAccountId"])
        clearing_ref = db.collection("accounts").document(EXTERNAL_VAULT)
        account = source_ref.get(transaction=tx).to_dict() or {}
        clearing = clearing_ref.get(transaction=tx).to_dict() or {}
        p = op.get("payload", {})
        amount = p.get("amountVnd")
        if (op.get("state") != "PENDING_EXTERNAL" or record.get("status") != "PENDING_EXTERNAL"
                or current.get("payloadHash") != job["payloadHash"] or current.get("payload") != job["payload"]
                or digest([op.get("ownerUid"), p]) != op.get("payloadHash")
                or p.get("sourceAccountId") != job["sourceAccountId"] or op.get("ownerUid") != current.get("ownerUid")
                or account.get("ownerUid") != op.get("ownerUid") or account.get("accountNumber") != op.get("sourceAccountNumber")
                or p.get("targetBank") != "DEMOBANK" or p.get("targetAccountNumber") != receipt.get("targetAccountNumber")
                or amount != receipt.get("amountVnd") or receipt.get("payloadHash") != job["payloadHash"]
                or record.get("amountVnd") != amount or type(amount) is not int or amount <= 0
                or receipt.get("status") not in {"SUCCEEDED", "REJECTED"} or receipt.get("transferId") != oid
                or receipt.get("currency") != "VND" or receipt.get("simulation") is not True
                or job["payload"].get("amountVnd") != amount
                or job["payload"].get("targetAccountNumber") != p.get("targetAccountNumber")
                or job["payload"].get("sourceAccountNumber") != op.get("sourceAccountNumber")):
            raise HTTPException(409, "EXTERNAL_BINDING_INVALID")
        money_account(account)
        if account["reservedVnd"] < amount:
            raise HTTPException(409, "EXTERNAL_RESERVATION_INVALID")
        stamp = now()
        succeeded = receipt["status"] == "SUCCEEDED"
        state = "SUCCEEDED" if succeeded else "REJECTED"
        reason = None if succeeded else "DEMOBANK_REJECTED"
        entries = []
        if succeeded:
            if (clearing.get("type") != "SYSTEM" or clearing.get("purpose") != "EXTERNAL"
                    or clearing.get("ownerUid") != "__bank__" or clearing.get("status") != "ACTIVE"
                    or clearing.get("currency") != "VND" or type(clearing.get("balanceVnd")) is not int
                    or type(clearing.get("reservedVnd")) is not int
                    or not 0 <= clearing["reservedVnd"] <= clearing["balanceVnd"] <= MAX_MONEY - amount):
                raise HTTPException(409, "EXTERNAL_CLEARING_INVALID")
            tx.update(source_ref, dict(balanceVnd=account["balanceVnd"] - amount, reservedVnd=account["reservedVnd"] - amount))
            tx.update(clearing_ref, dict(balanceVnd=clearing["balanceVnd"] + amount))
            for i, (aid, side, balance) in enumerate([(source_ref.id, "DEBIT", account["balanceVnd"] - amount),
                                                     (EXTERNAL_VAULT, "CREDIT", clearing["balanceVnd"] + amount)]):
                entry = dict(accountId=aid, side=side, amountVnd=amount, balanceAfterVnd=balance)
                tx.create(record_ref.collection("entries").document(str(i)), entry)
                entries.append(entry)
        else:
            tx.update(source_ref, dict(reservedVnd=account["reservedVnd"] - amount))
        final_record = dict(record, status=state, reason=reason, completedAt=stamp)
        tx.update(record_ref, dict(status=state, reason=reason, completedAt=stamp))
        tx.set(db.collection("clientProfiles").document(op["ownerUid"]).collection("history").document(oid),
               mobile_history(final_record, op["ownerUid"], entries))
        tx.update(ref, dict(state=state, reason=reason, completedAt=stamp))
        tx.update(outbox_ref, dict(state="DONE", result=state, completedAt=stamp, leaseUntil=None, leaseToken=None,
                                   receiptHash=digest(receipt), lastError=None))
    return commit_transaction(db, commit)


def smart_otp_challenge(db, uid, oid):
    security.require_smart_otp(uid)
    ref = db.collection("operations").document(oid)
    challenge_ref = ref.collection("authorization").document("smartOtp")
    factor_ref = db.collection("securityFactors").document(uid)
    challenge_id = uuid4().hex

    @firestore.transactional
    def issue(tx):
        op = owned_operation(ref.get(transaction=tx), uid)
        factor = factor_ref.get(transaction=tx).to_dict() or {}
        stamp = now()
        if op["state"] != "AWAITING_AUTH" or op["expiresAt"] <= stamp:
            raise HTTPException(409, "OPERATION_NOT_AWAITING_AUTH")
        if factor.get("method") != "SMART_OTP" or not factor.get("confirmed"):
            raise HTTPException(403, "SMART_OTP_NOT_ACTIVE")
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            raise HTTPException(429, "SMART_OTP_LOCKED")
        message = "confirm:" + digest([uid, oid, op["payloadHash"], challenge_id])
        expires = min(op["expiresAt"], stamp + timedelta(seconds=90))
        tx.set(challenge_ref, dict(id=challenge_id, enrollmentId=factor["enrollmentVersion"],
                                  expiresAt=expires))
        return {"challengeId": challenge_id, "message": message, "expiresAt": expires}

    return commit_transaction(db, issue)


def confirm(db, uid, oid, code, proof_id=None, *, smart_pin=None, challenge_id=None):
    ref = db.collection("operations").document(oid)
    factor_ref = db.collection("securityFactors").document(uid)

    @firestore.transactional
    def commit(tx):
        op = owned_operation(ref.get(transaction=tx), uid)
        if op["state"] != "AWAITING_AUTH":
            return op, None
        profile = db.collection("users").document(uid).get(transaction=tx).to_dict() or {}
        factor = factor_ref.get(transaction=tx).to_dict() or {}
        smart = factor.get("method") == "SMART_OTP"
        challenge_ref = ref.collection("authorization").document("smartOtp") if smart else None
        challenge = (challenge_ref.get(transaction=tx).to_dict() or {}) if smart else {}
        proof_ref = db.collection("biometricProofs").document(proof_id) if proof_id else None
        proof = proof_ref.get(transaction=tx).to_dict() if proof_ref else None
        stamp = now()
        payload = op["payload"]

        def reject(reason, state="REJECTED"):
            changes = dict(state=state, reason=reason)
            tx.update(ref, changes)
            if op["kind"] in services.KINDS:
                tx.update(db.collection("orders").document(oid), changes)
            return dict(op, **changes), None

        if op["expiresAt"] <= stamp:
            return reject("OPERATION_EXPIRED", "EXPIRED")
        if (digest([uid, payload]) != op["payloadHash"] or type(payload.get("amountVnd")) is not int
                or not 0 < payload["amountVnd"] <= MAX_MONEY):
            return reject("OPERATION_BINDING_INVALID")
        try:
            customer(profile)
            if op["kind"] == "INTERNAL_TRANSFER":
                context = internal_context(db, tx, uid, op, profile)
            elif op["kind"] == "EXTERNAL_TRANSFER":
                context = external_context(db, tx, uid, op, profile)
            else:
                context = (services.service_plan(db, tx, uid, payload, stamp, oid, confirming=True)
                           if op["kind"] in services.KINDS else products.product_plan(db, tx, uid, payload, stamp, oid))
                if (context["sourceNumber"] != op["sourceAccountNumber"]
                        or context["targetNumber"] != payload["targetAccountNumber"]):
                    raise HTTPException(409, "OPERATION_BINDING_INVALID")
                if digest(context["quote"]) != op["quoteHash"] or context["amount"] != payload["amountVnd"]:
                    raise HTTPException(409, "QUOTE_CHANGED_REVIEW_AGAIN")
        except HTTPException as error:
            return reject(error.detail)
        # All context/contract/policy/account reads are complete before any possible write.
        if smart and not security.smart_otp_enabled(uid):
            return op, (403, "SMART_OTP_DISABLED")
        if not smart and security.smart_otp_required(uid):
            return op, (403, "SMART_OTP_REQUIRED")
        if smart != (smart_pin is not None and challenge_id is not None):
            return op, (403, "SMART_OTP_REQUIRED" if smart else "SMART_OTP_NOT_ACTIVE")
        if not factor.get("confirmed"):
            return op, (403, "SMART_OTP_NOT_ACTIVE" if smart else "TOTP_NOT_ACTIVE")
        if factor.get("lockedUntil") and factor["lockedUntil"] > stamp:
            return op, (429, "SMART_OTP_LOCKED" if smart else "TOTP_LOCKED")
        if context["amount"] > 10_000_000 and not valid_proof(proof, op, uid, profile.get("kycVersion"), stamp):
            return op, (403, "BIOMETRIC_PROOF_REQUIRED")
        if smart:
            if (challenge.get("id") != challenge_id or challenge.get("used")
                    or challenge.get("enrollmentId") != factor.get("enrollmentVersion")
                    or not challenge.get("expiresAt") or challenge["expiresAt"] <= stamp):
                return op, (409, "SMART_OTP_CHALLENGE_EXPIRED")
            message = "confirm:" + digest([uid, oid, op["payloadHash"], challenge_id])
            counter = (factor.get("lastUsedCounter", -1) + 1
                       if security.verify_smart_otp(factor, smart_pin, message, code) else None)
        else:
            counter = security.matching_counter(factor, code, stamp)
        if counter is None:
            reason = "SMART_OTP_INVALID" if smart else "OTP_INVALID_OR_REPLAYED"
            changes = dict(attempts=op["attempts"] + 1, reason=reason)
            if changes["attempts"] >= 5:
                changes["state"] = "REJECTED"
            tx.update(ref, changes)
            if changes.get("state") == "REJECTED" and op["kind"] in services.KINDS:
                tx.update(db.collection("orders").document(oid), dict(state="REJECTED", reason=changes["reason"]))
            tx.update(factor_ref, security.failed_factor(factor, stamp))
            return dict(op, **changes), (422, reason)
        try:
            validate_movement(context, profile, uid)
        except HTTPException as error:
            return reject(error.detail)
        if smart:
            tx.update(challenge_ref, {"used": True})
        if op["kind"] == "EXTERNAL_TRANSFER":
            return hold_external(db, tx, op, context, profile, factor_ref, counter, proof_ref, stamp)
        if payload.get("paymentMethod") == "VNPAY":
            return services.authorize_vnpay(db, tx, op, profile, factor_ref, counter, proof_ref, stamp)
        participants = list(dict.fromkeys([context["sourceOwner"], context["targetOwner"]])) if op["kind"] == "INTERNAL_TRANSFER" else [uid]
        record = dict(id=oid, operationId=oid, kind=op["kind"], sourceAccountId=context["sourceId"],
                      targetAccountId=context["targetId"], sourceOwnerUid=context["sourceOwner"],
                      targetOwnerUid=context["targetOwner"], sourceAccountNumber=context["sourceNumber"],
                      targetAccountNumber=context["targetNumber"], recipientName=context["recipientName"],
                      senderName=profile.get("displayName", ""), memo=payload.get("memo", ""),
                      participantUids=participants, amountVnd=context["amount"], currency="VND", status="SUCCEEDED",
                      createdAt=stamp, completedAt=stamp, simulation=True, feeVnd=0)
        transaction_ref = db.collection("transactions").document(oid)
        tx.create(transaction_ref, record)
        entries = []
        for index, (aid, delta) in enumerate(context["deltas"].items()):
            balance = context["accounts"][aid]["balanceVnd"] + delta
            tx.update(db.collection("accounts").document(aid), {"balanceVnd": balance})
            entry = dict(accountId=aid, side="DEBIT" if delta < 0 else "CREDIT", amountVnd=abs(delta), balanceAfterVnd=balance)
            tx.create(transaction_ref.collection("entries").document(str(index)), entry)
            entries.append(entry)
        for action, target, changes in context["writes"]:
            getattr(tx, action)(target, changes)
        for participant in participants:
            tx.create(db.collection("clientProfiles").document(participant).collection("history").document(oid),
                      mobile_history(record, participant, entries))
        tx.update(factor_ref, dict(lastUsedCounter=counter, failedAttempts=0, lockedUntil=None))
        if context["amount"] > 10_000_000:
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


def mobile_history(record, uid, entries):
    if uid not in record.get("participantUids", []):
        raise HTTPException(404, "TRANSACTION_NOT_FOUND")
    owned_ids = []
    if record["sourceOwnerUid"] == uid:
        owned_ids.append(record["sourceAccountId"])
    if record["targetOwnerUid"] == uid:
        owned_ids.append(record["targetAccountId"])
    fields = ("id", "operationId", "kind", "sourceAccountNumber", "targetAccountNumber",
              "recipientName", "memo", "amountVnd", "currency", "status", "createdAt",
              "completedAt", "simulation", "feeVnd")
    result = dict({key: record[key] for key in fields},
                accountIds=owned_ids,
                transactionId=record["id"], type=record["kind"],
                counterpartyName=record["recipientName"] if record["sourceOwnerUid"] == uid else record.get("senderName", ""),
                counterpartyAccountNumber=record["targetAccountNumber"] if record["sourceOwnerUid"] == uid else record["sourceAccountNumber"],
                direction="SELF" if len(owned_ids) == 2 else
                          "OUT" if record["sourceOwnerUid"] == uid else "IN",
                entries=[{key: entry[key] for key in
                          ("accountId", "side", "amountVnd", "balanceAfterVnd")}
                         for entry in entries if entry["accountId"] in owned_ids])
    if record["kind"] == "EXTERNAL_TRANSFER":
        result.update(targetBank="DEMOBANK", reason=record.get("reason"))
    if record.get("paymentMethod") == "VNPAY":
        result.update(paymentMethod="VNPAY", direction="EXTERNAL_PAYMENT")
    return result


def transaction_detail(db, uid, tid):
    snapshot = db.collection("clientProfiles").document(uid).collection("history").document(tid).get()
    if not snapshot.exists:
        raise HTTPException(404, "TRANSACTION_NOT_FOUND")
    return dict(snapshot.to_dict(), id=snapshot.id)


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
        db.collection("clientProfiles").document(uid).collection("history")
        .where(filter=FieldFilter("createdAt", ">=", start))
        .where(filter=FieldFilter("createdAt", "<", end))
        .order_by("createdAt", direction=firestore.Query.DESCENDING)
        .order_by(FieldPath.document_id(), direction=firestore.Query.DESCENDING)
    )
    if cursor:
        snap = db.collection("clientProfiles").document(uid).collection("history").document(cursor).get()
        data = snap.to_dict() or {}
        if not data or not start <= data["createdAt"] < end:
            raise HTTPException(422, "INVALID_CURSOR")
        query = query.start_after(snap)
    rows = list(query.limit(limit + 1).stream())
    return {
        "transactions": [dict(s.to_dict(), id=s.id) for s in rows[:limit]],
        "nextCursor": rows[limit - 1].id if len(rows) > limit else None,
    }
