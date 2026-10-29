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
