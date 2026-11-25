from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4
from unittest.mock import patch

import pytest
from fastapi import HTTPException
from backend.schemas import OpenAccount
from backend.services.account_service import open_account, require_transactable


@pytest.mark.parametrize("kind", ["CHECKING", "SAVING", "MORTGAGE"])
def test_types_owner_and_pending(emulator, identities, kind):
    client, _, db = emulator
    h = {"Authorization": "Bearer " + identities["officer"]}
    body = dict(requestId=uuid4().hex, type=kind)
    route = "/api/v1/officer/customers/test-customer/accounts"
    r = client.post(route, headers=h, json=body)
    assert r.status_code == 200, r.text
    assert client.post(route, headers=h, json=body).json() == r.json()
    account_id = r.json()["accountId"]
    kh = {"Authorization": "Bearer " + identities["customer"]}
    detail = client.get("/api/v1/accounts/" + account_id, headers=kh).json()
    assert detail["type"] == kind and detail["balanceVnd"] == detail["reservedVnd"] == 0
    assert detail["status"] == "KYC_PENDING"
    assert (detail["availableVnd"] == 0) if kind == "CHECKING" else (detail["availableVnd"] is None)
    assert client.get("/api/v1/accounts/" + account_id, headers=h).status_code == 404
    assert all(
        a["ownerUid"] == "test-customer"
        for a in client.get("/api/v1/accounts?uid=test-officer", headers=kh).json()["accounts"]
    )
    assert (
        db.collection("accountNumbers")
        .document(detail["accountNumber"])
        .get()
        .to_dict()["accountId"]
        == account_id
    )
    assert client.post(route, headers=h, json=dict(body, balanceVnd=999)).status_code == 422


def test_p04_number_collision_at_commit(emulator, identities):
    db = emulator[2]
    number = "99" + str(int(uuid4().hex[:8], 16)).zfill(10)
    requests = [OpenAccount(requestId=uuid4().hex, type="CHECKING") for _ in range(2)]
    with patch("backend.services.account_service.account_number", return_value=number):

        def attempt(index):
            try:
                return open_account(db, "test-officer", "test-customer", requests[index])
            except HTTPException as e:
                return e.status_code

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(attempt, range(2)))
        results = [attempt(i) if result == 503 else result for i, result in enumerate(results)]
    assert sum(isinstance(r, dict) for r in results) == 1
    assert 503 in results
    assert len(list(db.collection("accounts").where("accountNumber", "==", number).stream())) == 1


@pytest.mark.parametrize("status", ["KYC_PENDING", "LOCKED"])
def test_p06_no_financial_permission(status):
    with pytest.raises(HTTPException) as error:
        require_transactable({"status": "ACTIVE", "kycStatus": "APPROVED"}, {"status": status})
    assert error.value.status_code == 403
    with pytest.raises(HTTPException):
        require_transactable(
            {"status": "ACTIVE", "kycStatus": "NOT_SUBMITTED"},
            {"status": "ACTIVE"},
        )


def test_controlled_opening_is_balanced_idempotent_emulator_only(emulator, identities):
    from backend.seed import demo_opening
    from backend.config import Settings

    db = emulator[2]
    result = open_account(
        db,
        "test-officer",
        "test-customer",
        OpenAccount(requestId=uuid4().hex, type="CHECKING"),
    )
    account_id = result["accountId"]
    settings = Settings("demo-monebank-test", "emulator")
    with pytest.raises(ValueError):
        demo_opening(db, Settings("real-project", "cloud"), "test-customer", account_id, True)
    assert demo_opening(db, settings, "test-customer", account_id) == "DRY_RUN"
    before = db.collection("accounts").document("demo-opening-capital").get()
    before_capital = before.to_dict()["balanceVnd"] if before.exists else 0
    assert demo_opening(db, settings, "test-customer", account_id, True) == "CREATED"
    assert demo_opening(db, settings, "test-customer", account_id, True) == "ALREADY_SEEDED"
    account = db.collection("accounts").document(account_id).get().to_dict()
    capital = db.collection("accounts").document("demo-opening-capital").get().to_dict()
    assert account["balanceVnd"] + capital["balanceVnd"] - before_capital == 0
    assert account["status"] == "KYC_PENDING" and "ownerUid" not in capital
    entries = [
        s.to_dict()
        for s in db.collection("transactions")
        .document("opening-" + account_id)
        .collection("entries")
        .stream()
    ]
    assert len(entries) == 2
    assert sum(e["amountVnd"] * (1 if e["side"] == "CREDIT" else -1) for e in entries) == 0


# M4b reuses the isolated money fixtures and authenticator from M4a.
from backend.tests.test_transactions import bank, clock, active
from backend.services import account_service as products, transaction_service as engine
from backend.schemas import SavingsPolicy, SavingsOpen, SavingsClose, CashOperation
from datetime import date, timedelta


def test_B01_interest_actual365_months_half_up():
    assert products.interest_vnd(1_000_000, 400, date(2024, 2, 29), date(2024, 3, 31)) == 3397
    assert products.interest_vnd(1825, 1000, date(2024, 1, 1), date(2024, 1, 2)) == 1
    assert products.add_months(date(2024, 1, 31), 1) == date(2024, 2, 29)
    assert products.add_months(date(2023, 1, 31), 1) == date(2023, 2, 28)
    rows = products.savings_months(1_000_000, 400, date(2024, 1, 31), date(2024, 4, 30))
    assert [r["days"] for r in rows] == [1, 29, 31, 29]
    assert [r["projectedInterestVnd"] for r in rows] == [110, 3178, 3397, 3178]
    assert all(r["postedInterestVnd"] == 0 for r in rows)
    with pytest.raises(HTTPException):
        products.interest_vnd(True, 400, date(2024, 1, 1), date(2024, 2, 1))
    with pytest.raises(HTTPException):
        products.interest_vnd(100, 400, date(2024, 2, 1), date(2024, 1, 1))


def test_B03_B04_loan_calendar_schedule_remainder():
    rows = products.loan_schedule(1_000_003, 1200, date(2024, 1, 31), 3, "MONTHLY")
    assert [r["dueOn"] for r in rows] == ["2024-02-29", "2024-03-31", "2024-04-30"]
    assert [r["principalVnd"] for r in rows] == [333334, 333334, 333335]
    assert [r["interestVnd"] for r in rows] == [9534, 6795, 3288]
    assert sum(r["principalVnd"] for r in rows) == 1_000_003 and rows[-1]["outstandingAfterVnd"] == 0
    fortnight = products.loan_schedule(1_000_003, 1200, date(2024, 1, 31), 3, "FORTNIGHTLY")
    assert [r["dueOn"] for r in fortnight] == ["2024-02-14", "2024-02-28", "2024-03-13"]
    assert all(r["days"] == 14 for r in fortnight)
    assert products.loan_schedule(600, 0, date(2024, 1, 30), 4, "MONTHLY")[1]["dueOn"] == "2024-03-30"
    for periods, cadence in [(0, "MONTHLY"), (361, "MONTHLY"), (3, "HALF_MONTH")]:
        with pytest.raises(HTTPException):
            products.loan_schedule(1_000_003, 1200, date(2024, 1, 31), periods, cadence)


@pytest.fixture
def product_bank(bank, clock, monkeypatch):
    db, uid, _, source, _, _ = bank
    monkeypatch.setattr(products, "now", lambda: clock[0])
    monkeypatch.setattr(products, "CASH_VAULT", "cash-" + uid)
    monkeypatch.setattr(products, "INTEREST_VAULT", "interest-" + uid)
    for doc in db.collection("policies").stream():
        doc.reference.delete()
    officer = "policy-officer-" + uuid4().hex
    db.collection("users").document(officer).set(dict(role="OFFICER", status="ACTIVE"))
    policy = SavingsPolicy(requestId=uuid4().hex, expectedVersion=0, effectiveOn=products.vn_date(clock[0]),
                           rate3Bps=400, rate6Bps=450, rate12Bps=500, earlyRateBps=100)
    published = products.publish_savings_policy(db, officer, policy)
    saving = "saving-" + uuid4().hex
    db.collection("accounts").document(saving).set(dict(ownerUid=uid, type="SAVING", status="ACTIVE",
         currency="VND", balanceVnd=0, reservedVnd=0, accountNumber="100000000003"))
    for aid, purpose in [(products.CASH_VAULT, "CASH"), (products.INTEREST_VAULT, "INTEREST")]:
        db.collection("accounts").document(aid).set(dict(ownerUid="__bank__", type="SYSTEM", purpose=purpose,
             status="ACTIVE", currency="VND", balanceVnd=5_000_000, reservedVnd=0))
    totp = active(bank, clock)
    return db, uid, source, saving, officer, published, totp


def product_send(fixture, clock, request):
    db, uid, *_, totp = fixture
    op = engine.draft(db, uid, uuid4().hex, request)
    result = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    clock[0] += timedelta(seconds=30)
    return result


def test_B01_B02_savings_policy_snapshot_and_full_early_settlement(product_bank, clock):
    db, uid, source, saving, officer, policy, _ = product_bank
    opened = product_send(product_bank, clock, SavingsOpen(kind="SAVINGS_OPEN", sourceAccountId=source,
                          targetAccountId=saving, amountVnd=1_000_000, termMonths=3))
    assert opened["state"] == "SUCCEEDED"
    contract_ref = db.collection("savingsContracts").document(saving)
    contract = contract_ref.get().to_dict()
    assert contract["rateBps"] == 400 and contract["policyVersion"] == 1
    body = SavingsPolicy(requestId=uuid4().hex, expectedVersion=1, effectiveOn=products.vn_date(clock[0]),
                         rate3Bps=800, rate6Bps=900, rate12Bps=1000, earlyRateBps=200)
    newer = products.publish_savings_policy(db, officer, body)
    assert products.publish_savings_policy(db, officer, body) == newer
    assert contract_ref.get().to_dict() == contract
    clock[0] += timedelta(days=31)
    closed = product_send(product_bank, clock, SavingsClose(kind="SAVINGS_CLOSE", sourceAccountId=saving, targetAccountId=source))
    assert closed["state"] == "SUCCEEDED" and closed["quote"]["early"]
    assert closed["quote"]["interestVnd"] == 849 and closed["payload"]["amountVnd"] == 1_000_849
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 1_000_849
    assert db.collection("accounts").document(saving).get().get("balanceVnd") == 0
    assert contract_ref.get().get("postedInterestVnd") == 849
    detail = engine.transaction_detail(db, uid, closed["id"])
    assert len(detail["entries"]) == 2 and products.INTEREST_VAULT not in detail["accountIds"]
    ledger = [s.to_dict() for s in db.collection("transactions").document(closed["id"]).collection("entries").stream()]
    assert sum(e["amountVnd"] * (-1 if e["side"] == "DEBIT" else 1) for e in ledger) == 0
    assert engine.confirm(db, uid, closed["id"], "000000") == closed


def test_B05_cash_finite_fund_2fa_and_replay(product_bank, clock):
    db, uid, source, _, _, _, totp = product_bank
    cash = CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=200_000)
    op = engine.draft(db, uid, uuid4().hex, cash)
    with pytest.raises(HTTPException):
        engine.confirm(db, uid, op["id"], "invalid")
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 1_000_000
    result = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert result["state"] == "SUCCEEDED"
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 1_200_000
    assert db.collection("accounts").document(products.CASH_VAULT).get().get("balanceVnd") == 4_800_000
    assert len(engine.transaction_detail(db, uid, op["id"])["entries"]) == 1
    assert engine.confirm(db, uid, op["id"], "000000") == result
    clock[0] += timedelta(seconds=30)
    result = product_send(product_bank, clock, CashOperation(kind="CASH_WITHDRAW", sourceAccountId=source, amountVnd=200_000))
    assert result["state"] == "SUCCEEDED"
    db.collection("accounts").document(products.CASH_VAULT).update({"balanceVnd": 0})
    with pytest.raises(HTTPException, match="DEMO_FUND_INSUFFICIENT"):
        engine.draft(db, uid, uuid4().hex, cash)


def test_B05_product_history_failure_rolls_back_contract_factor_and_money(product_bank, clock, monkeypatch):
    from google.cloud.firestore_v1.transaction import Transaction
    db, uid, source, saving, _, _, totp = product_bank
    body = SavingsOpen(kind="SAVINGS_OPEN", sourceAccountId=source, targetAccountId=saving, amountVnd=100_000, termMonths=6)
    op = engine.draft(db, uid, uuid4().hex, body)
    create = Transaction.create
    def failure(self, ref, data, *args, **kwargs):
        if ref.parent.id == "history":
            raise RuntimeError("injected history failure")
        return create(self, ref, data, *args, **kwargs)
    with monkeypatch.context() as patcher:
        patcher.setattr(Transaction, "create", failure)
        with pytest.raises(RuntimeError):
            engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert not db.collection("savingsContracts").document(saving).get().exists
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 1_000_000
    assert db.collection("accounts").document(saving).get().get("balanceVnd") == 0
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0]))["state"] == "SUCCEEDED"


def test_B05_restricted_products_and_loan_no_cash(product_bank, clock):
    db, uid, source, saving, _, _, _ = product_bank
    for account_id in (saving,):
        with pytest.raises(HTTPException):
            engine.draft(db, uid, uuid4().hex, CashOperation(kind="CASH_WITHDRAW", sourceAccountId=account_id, amountVnd=1))
    db.collection("accounts").document(source).update({"type": "MORTGAGE"})
    with pytest.raises(HTTPException):
        engine.draft(db, uid, uuid4().hex, CashOperation(kind="CASH_WITHDRAW", sourceAccountId=source, amountVnd=1))
    db.collection("accounts").document(source).update({"type": "CHECKING", "status": "KYC_PENDING"})
    with pytest.raises(HTTPException):
        engine.draft(db, uid, uuid4().hex, CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=1))
    db.collection("accounts").document(source).update({"status": "ACTIVE"})
    db.collection("users").document(uid).update({"kycStatus": "PENDING_REVIEW"})
    with pytest.raises(HTTPException):
        engine.draft(db, uid, uuid4().hex, CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=1))



def test_B02_maturity_caps_days_and_policy_conflict(product_bank, clock):
    db, uid, source, saving, officer, _, _ = product_bank
    opened = product_send(product_bank, clock, SavingsOpen(kind="SAVINGS_OPEN", sourceAccountId=source,
                           targetAccountId=saving, amountVnd=1_000_000, termMonths=3))
    contract = db.collection("savingsContracts").document(saving).get().to_dict()
    clock[0] += timedelta(days=120)
    settled = product_send(product_bank, clock, SavingsClose(kind="SAVINGS_CLOSE", sourceAccountId=saving, targetAccountId=source))
    assert settled["state"] == "SUCCEEDED" and not settled["quote"]["early"]
    assert settled["quote"]["interestVnd"] == contract["projectedInterestVnd"]
    with pytest.raises(HTTPException, match="SAVINGS_NOT_OPEN"):
        engine.draft(db, uid, uuid4().hex, SavingsClose(kind="SAVINGS_CLOSE", sourceAccountId=saving, targetAccountId=source))
    with pytest.raises(HTTPException, match="POLICY_VERSION_CONFLICT"):
        products.publish_savings_policy(db, officer, SavingsPolicy(requestId=uuid4().hex, expectedVersion=0,
            effectiveOn=products.vn_date(clock[0]), rate3Bps=500, rate6Bps=500, rate12Bps=500, earlyRateBps=0))


def test_B05_product_high_value_proof_and_uid_idempotency(product_bank, clock):
    db, uid, source, _, _, _, totp = product_bank
    request = CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=11_000_000)
    db.collection("accounts").document(products.CASH_VAULT).update({"balanceVnd": 20_000_000})
    key = uuid4().hex
    op = engine.draft(db, uid, key, request)
    assert engine.draft(db, uid, key, request) == op
    with pytest.raises(HTTPException, match="IDEMPOTENCY_CONFLICT"):
        engine.draft(db, uid, key, CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=10_000_000))
    with pytest.raises(HTTPException, match="BIOMETRIC_PROOF_REQUIRED"):
        engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    proof = db.collection("biometricProofs").document(uuid4().hex)
    proof.set(dict(ownerUid=uid, operationId=op["id"], payloadHash=op["payloadHash"], kycVersion=1,
                   expiresAt=clock[0] + timedelta(minutes=2), consumedAt=None))
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0]), proof.id)["state"] == "SUCCEEDED"
    assert proof.get().get("consumedAt") == clock[0]
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 12_000_000


def test_B02_quote_midnight_change_and_owner_deny(product_bank, clock):
    db, uid, source, saving, _, _, totp = product_bank
    body = SavingsOpen(kind="SAVINGS_OPEN", sourceAccountId=source, targetAccountId=saving, amountVnd=100_000, termMonths=3)
    op = engine.draft(db, uid, uuid4().hex, body)
    clock[0] = clock[0].replace(hour=16, minute=59, second=30)
    # This operation was issued earlier, so use a fresh immutable quote at the day boundary.
    op = engine.draft(db, uid, uuid4().hex, body)
    clock[0] += timedelta(seconds=31)
    result = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert result["state"] == "REJECTED" and result["reason"] == "QUOTE_CHANGED_REVIEW_AGAIN"
    assert not db.collection("savingsContracts").document(saving).get().exists
    db.collection("accounts").document(saving).update({"ownerUid": "other"})
    with pytest.raises(HTTPException, match="ACCOUNT_NOT_FOUND"):
        engine.draft(db, uid, uuid4().hex, body)



def test_B05_two_cash_commands_race_never_overdraw_finite_fund(bank, clock, monkeypatch):
    db, uid, _, source, _, _ = bank
    vault_id = "cash-race-" + uid
    monkeypatch.setattr(products, "CASH_VAULT", vault_id)
    db.collection("accounts").document(vault_id).set(dict(ownerUid="__bank__", type="SYSTEM", purpose="CASH",
         status="ACTIVE", currency="VND", balanceVnd=1_000_000, reservedVnd=0))
    totp = active(bank, clock)
    ops = [engine.draft(db, uid, uuid4().hex, CashOperation(kind="CASH_DEPOSIT", sourceAccountId=source, amountVnd=800_000))
           for _ in range(2)]
    def send(op):
        for attempt in range(3):
            try:
                return engine.confirm(db, uid, op["id"], totp.at(clock[0]))
            except HTTPException as error:
                if error.status_code != 503 or attempt == 2:
                    return error.detail
        raise AssertionError("unreachable")
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(send, ops))
    assert sum(isinstance(result, dict) and result["state"] == "SUCCEEDED" for result in results) == 1
    assert db.collection("accounts").document(vault_id).get().get("balanceVnd") == 200_000
    assert db.collection("accounts").document(source).get().get("balanceVnd") == 1_800_000
    clock[0] += timedelta(seconds=30)
    pending = next(op for op in ops if engine.get_operation(db, uid, op["id"])["state"] != "SUCCEEDED")
    result = engine.confirm(db, uid, pending["id"], totp.at(clock[0]))
    assert result["state"] == "REJECTED" and result["reason"] == "DEMO_FUND_INSUFFICIENT"
    assert db.collection("accounts").document(vault_id).get().get("balanceVnd") == 200_000
