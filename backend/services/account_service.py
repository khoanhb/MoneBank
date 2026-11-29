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


def public_account(snapshot, db=None):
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
    if db is not None and data["type"] in {"SAVING", "MORTGAGE"}:
        collection = "savingsContracts" if data["type"] == "SAVING" else "loanContracts"
        contract = db.collection(collection).document(snapshot.id).get().to_dict()
        if contract and contract.get("ownerUid") == data["ownerUid"] and contract.get("accountId") == snapshot.id:
            result["product"] = contract
    return result


def list_accounts(db, uid):
    query = db.collection("accounts").where(filter=FieldFilter("ownerUid", "==", uid))
    return [public_account(s, db) for s in query.stream(timeout=10)]


def get_account(db, uid, account_id):
    snapshot = db.collection("accounts").document(account_id).get(timeout=5)
    if not snapshot.exists or snapshot.to_dict().get("ownerUid") != uid:
        raise HTTPException(404, "ACCOUNT_NOT_FOUND")
    return public_account(snapshot, db)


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
            data = account_data(uid, payload.type, number)
            if profile.to_dict().get("kycStatus") == "APPROVED":
                data["status"] = "ACTIVE"
            tx.create(db.collection("accounts").document(account_id), data)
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


# Product calculations use calendar dates in Vietnam, never binary floats.
from calendar import monthrange
from datetime import date, timedelta, time
from decimal import Decimal, ROUND_HALF_UP

VN = timezone(timedelta(hours=7))
MAX_MONEY = 9_000_000_000_000
CASH_VAULT = "demo-cash-vault"
INTEREST_VAULT = "demo-interest-vault"


def vn_date(stamp):
    return stamp.astimezone(VN).date()


def add_months(start, months):
    year, month = divmod(start.year * 12 + start.month - 1 + months, 12)
    month += 1
    last = monthrange(year, month)[1]
    day = last if start.day == monthrange(start.year, start.month)[1] else min(start.day, last)
    return date(year, month, day)


def interest_vnd(principal_vnd, rate_bps, start, end):
    if (type(principal_vnd) is not int or not 0 <= principal_vnd <= MAX_MONEY
            or type(rate_bps) is not int or not 0 <= rate_bps <= 10000
            or type(start) is not date or type(end) is not date or end < start):
        raise HTTPException(422, "INVALID_INTEREST_INPUT")
    result = Decimal(principal_vnd) * Decimal(rate_bps) * (end - start).days / Decimal(10000 * 365)
    return int(result.quantize(Decimal("1"), rounding=ROUND_HALF_UP))


def savings_months(principal, rate, start, end):
    rows = []
    day = start
    while day < end:
        boundary = date(day.year + (day.month == 12), 1 if day.month == 12 else day.month + 1, 1)
        stop = min(boundary, end)
        rows.append(dict(month=day.strftime("%Y-%m"), startOn=day.isoformat(), endOn=stop.isoformat(),
                         days=(stop - day).days, projectedInterestVnd=interest_vnd(principal, rate, day, stop),
                         postedInterestVnd=0))
        day = stop
    return rows


def loan_schedule(principal, rate_bps, start, periods, cadence):
    interest_vnd(principal, rate_bps, start, start)
    if (type(periods) is not int or not 1 <= periods <= 360 or principal < periods
            or cadence not in {"MONTHLY", "FORTNIGHTLY"}):
        raise HTTPException(422, "INVALID_LOAN_SCHEDULE")
    rows, outstanding, previous = [], principal, start
    base = principal // periods
    for index in range(1, periods + 1):
        due = add_months(start, index) if cadence == "MONTHLY" else start + timedelta(days=14 * index)
        part = base if index < periods else outstanding
        interest = interest_vnd(outstanding, rate_bps, previous, due)
        outstanding -= part
        rows.append(dict(sequence=index, dueOn=due.isoformat(), startOn=previous.isoformat(),
                         days=(due - previous).days, principalVnd=part, interestVnd=interest,
                         totalVnd=part + interest, outstandingAfterVnd=outstanding, status="SCHEDULED"))
        previous = due
    return rows


def publish_savings_policy(db, actor, body):
    from backend.services.transaction_service import digest
    ref = db.collection("policies").document("savings-" + digest([actor, body.requestId]))
    head = db.collection("policies").document("savings-head")
    raw = body.model_dump(mode="json")
    hashed = digest(raw)

    @firestore.transactional
    def commit(tx):
        user = db.collection("users").document(actor).get(transaction=tx).to_dict() or {}
        old = ref.get(transaction=tx)
        current = head.get(transaction=tx).to_dict() or {}
        if user.get("role") != "OFFICER" or user.get("status") != "ACTIVE":
            raise HTTPException(403, "OFFICER_REQUIRED")
        if old.exists:
            stored = old.to_dict()
            if stored.get("commandHash") != hashed:
                raise HTTPException(409, "REQUEST_CONFLICT")
            return dict(stored, id=ref.id)
        if current.get("version", 0) != body.expectedVersion:
            raise HTTPException(409, "POLICY_VERSION_CONFLICT")
        stamp = now()
        if body.effectiveOn < vn_date(stamp):
            raise HTTPException(422, "POLICY_BACKDATE_DENIED")
        effective = max(stamp, datetime.combine(body.effectiveOn, time.min, tzinfo=VN))
        if current.get("effectiveFrom") and effective < current["effectiveFrom"]:
            raise HTTPException(409, "POLICY_EFFECTIVE_ORDER")
        data = dict(kind="SAVING", version=body.expectedVersion + 1, effectiveFrom=effective,
                    rate3Bps=body.rate3Bps, rate6Bps=body.rate6Bps, rate12Bps=body.rate12Bps,
                    earlyRateBps=body.earlyRateBps, createdAt=stamp, commandHash=hashed)
        tx.create(ref, data)
        tx.set(head, dict(kind="HEAD", version=data["version"], effectiveFrom=effective))
        tx.create(db.collection("auditEvents").document(), dict(actorUid=actor, action="PUBLISH_SAVINGS_POLICY",
                  targetId=ref.id, reason="VERSIONED_DEMO_POLICY", createdAt=stamp, changedFields=list(data)))
        return dict(data, id=ref.id)
    return commit_transaction(db, commit)


def current_savings_policy(db, tx, stamp):
    query = (db.collection("policies").where(filter=FieldFilter("kind", "==", "SAVING"))
             .where(filter=FieldFilter("effectiveFrom", "<=", stamp))
             .order_by("effectiveFrom", direction=firestore.Query.DESCENDING)
             .order_by("version", direction=firestore.Query.DESCENDING).limit(1))
    rows = list(query.stream(transaction=tx))
    if not rows:
        raise HTTPException(409, "SAVINGS_POLICY_UNAVAILABLE")
    return dict(rows[0].to_dict(), id=rows[0].id)


def product_plan(db, tx, uid, payload, stamp, oid):
    """Read/validate/quote only. Proposed product writes join the engine's money commit."""
    kind = payload["kind"]
    source_id = payload["sourceAccountId"]
    target_id = payload.get("targetAccountId")
    day = vn_date(stamp)
    ids = {source_id}
    if target_id:
        ids.add(target_id)
    if kind.startswith("CASH_"):
        ids.add(CASH_VAULT)
    if kind == "SAVINGS_CLOSE":
        ids.add(INTEREST_VAULT)
    accounts = {aid: db.collection("accounts").document(aid).get(transaction=tx).to_dict() or {}
                for aid in ids}
    source = accounts[source_id]

    def own(aid, account_type):
        account = accounts.get(aid, {})
        if not account or account.get("ownerUid") != uid:
            raise HTTPException(404, "ACCOUNT_NOT_FOUND")
        if account.get("type") != account_type or account.get("status") != "ACTIVE":
            raise HTTPException(409, "PRODUCT_ACCOUNT_RESTRICTED")
        return account

    def vault(aid, purpose):
        data = accounts[aid]
        if (data.get("type") != "SYSTEM" or data.get("purpose") != purpose or data.get("status") != "ACTIVE"
                or data.get("ownerUid") != "__bank__"):
            raise HTTPException(409, "DEMO_FUND_UNAVAILABLE")
        return data

    writes, quote = [], dict(kind=kind)
    if kind in {"CASH_DEPOSIT", "CASH_WITHDRAW"}:
        own(source_id, "CHECKING")
        system = vault(CASH_VAULT, "CASH")
        amount = payload["amountVnd"]
        debit_id, credit_id = (CASH_VAULT, source_id) if kind == "CASH_DEPOSIT" else (source_id, CASH_VAULT)
        quote.update(amountVnd=amount)
    elif kind == "SAVINGS_OPEN":
        own(source_id, "CHECKING")
        saving = own(target_id, "SAVING")
        contract_ref = db.collection("savingsContracts").document(target_id)
        existing = contract_ref.get(transaction=tx)
        policy = current_savings_policy(db, tx, stamp)
        if existing.exists or saving.get("balanceVnd") != 0 or saving.get("reservedVnd") != 0:
            raise HTTPException(409, "SAVINGS_ALREADY_FUNDED")
        amount, term = payload["amountVnd"], payload["termMonths"]
        rate = policy[f"rate{term}Bps"]
        maturity = add_months(day, term)
        contract = dict(ownerUid=uid, accountId=target_id, state="OPEN", version=1, principalVnd=amount,
                        balanceVnd=amount, termMonths=term, openedOn=day.isoformat(), maturityOn=maturity.isoformat(),
                        rateBps=rate, earlyRateBps=policy["earlyRateBps"], policyId=policy["id"],
                        policyVersion=policy["version"], policyEffectiveFrom=policy["effectiveFrom"],
                        basis="ACTUAL_365", rounding="HALF_UP", postedInterestVnd=0,
                        projectedInterestVnd=interest_vnd(amount, rate, day, maturity),
                        monthlyInterest=savings_months(amount, rate, day, maturity), createdAt=stamp,
                        operationId=oid)
        quote.update(policyId=policy["id"], policyVersion=policy["version"], rateBps=rate,
                     earlyRateBps=policy["earlyRateBps"], openedOn=day.isoformat(), maturityOn=maturity.isoformat(),
                     termMonths=term, amountVnd=amount, projectedInterestVnd=contract["projectedInterestVnd"])
        writes.append(("create", contract_ref, contract))
        writes.append(("update", db.collection("accounts").document(target_id), {"hasContract": True}))
        debit_id, credit_id = source_id, target_id
    elif kind == "SAVINGS_CLOSE":
        saving = own(source_id, "SAVING")
        own(target_id, "CHECKING")
        contract_ref = db.collection("savingsContracts").document(source_id)
        contract = contract_ref.get(transaction=tx).to_dict() or {}
        if contract.get("ownerUid") != uid or contract.get("state") != "OPEN":
            raise HTTPException(409, "SAVINGS_NOT_OPEN")
        principal = contract["principalVnd"]
        if saving.get("balanceVnd") != principal or saving.get("reservedVnd") != 0:
            raise HTTPException(409, "SAVINGS_BALANCE_INVALID")
        start, maturity = date.fromisoformat(contract["openedOn"]), date.fromisoformat(contract["maturityOn"])
        early = day < maturity
        rate = contract["earlyRateBps"] if early else contract["rateBps"]
        paid = interest_vnd(principal, rate, start, min(day, maturity))
        amount = principal + paid
        if paid:
            vault(INTEREST_VAULT, "INTEREST")
        quote.update(contractVersion=contract["version"], closedOn=day.isoformat(), principalVnd=principal,
                     interestVnd=paid, amountVnd=amount, early=early, appliedRateBps=rate,
                     policyId=contract["policyId"], policyVersion=contract["policyVersion"])
        writes.append(("update", contract_ref, dict(state="CLOSED", version=contract["version"] + 1,
                       balanceVnd=0, postedInterestVnd=paid, closedOn=day.isoformat(), closeOperationId=oid,
                       interestPostings=[dict(month=day.strftime("%Y-%m"), postedInterestVnd=paid, operationId=oid)])))
        debit_id, credit_id = source_id, target_id
    else:
        raise HTTPException(422, "OPERATION_KIND_UNSUPPORTED")
    debit, credit = accounts[debit_id], accounts[credit_id]
    deltas = {debit_id: -amount, credit_id: amount}
    if kind == "SAVINGS_CLOSE":
        deltas[debit_id] = -principal
        if paid:
            deltas[INTEREST_VAULT] = -paid
        else:
            accounts.pop(INTEREST_VAULT)
    return dict(accounts=accounts, deltas=deltas, writes=writes, quote=quote, amount=amount,
                sourceId=debit_id, targetId=credit_id,
                sourceNumber=debit.get("accountNumber", "Quỹ mô phỏng"),
                targetNumber=credit.get("accountNumber", "Quỹ mô phỏng"),
                sourceOwner=debit.get("ownerUid"), targetOwner=credit.get("ownerUid"),
                recipientName="Tiết kiệm mô phỏng" if kind == "SAVINGS_OPEN" else
                              "Tất toán tiết kiệm" if kind == "SAVINGS_CLOSE" else "Quỹ tiền mặt mô phỏng")
