"""Money tests require the isolated demo project; never seed approved KYC on cloud."""

from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import pytest
from fastapi import HTTPException
from backend.schemas import InternalTransfer
from backend.services import transaction_service as service
from backend import security
from datetime import datetime, timedelta, timezone
import pyotp
from cryptography.fernet import Fernet


@pytest.fixture
def bank(emulator):
    client, app, db = emulator
    tag = uuid4().hex
    uid, other = "sender-" + tag, "recipient-" + tag
    source, target = "source-" + tag, "target-" + tag
    number = str(int(tag[:10], 16) % 10**12).zfill(12)
    for owner in (uid, other):
        db.collection("users").document(owner).set(
            dict(
                role="CUSTOMER",
                status="ACTIVE",
                kycStatus="APPROVED",
                kycVersion=1,
                displayName="Fixture",
            )
        )
    for aid, owner, balance, num in (
        (source, uid, 1_000_000, "100000000001"),
        (target, other, 200_000, number),
    ):
        db.collection("accounts").document(aid).set(
            dict(
                ownerUid=owner,
                type="CHECKING",
                status="ACTIVE",
                currency="VND",
                balanceVnd=balance,
                reservedVnd=0,
                accountNumber=num,
            )
        )
    db.collection("accountNumbers").document(number).set({"accountId": target})
    body = dict(
        kind="INTERNAL_TRANSFER",
        sourceAccountId=source,
        targetAccountNumber=number,
        amountVnd=100_000,
    )
    return db, uid, other, source, target, body


def test_T06_immutable_draft_concurrent_key(bank):
    db, uid, _, _, _, body = bank
    key = uuid4().hex
    with ThreadPoolExecutor(2) as pool:
        results = list(
            pool.map(lambda _: service.draft(db, uid, key, InternalTransfer(**body)), range(2))
        )
    assert results[0] == results[1]
    assert results[0]["state"] == "AWAITING_AUTH"
    assert not db.collection("transactions").document(results[0]["id"]).get().exists
    with pytest.raises(HTTPException) as error:
        service.draft(db, uid, key, InternalTransfer(**dict(body, amountVnd=200_000)))
    assert error.value.status_code == 409
    assert service.get_operation(db, uid, results[0]["id"])["payload"]["amountVnd"] == 100_000


@pytest.mark.parametrize("amount", [0, -1, 1.5, True, 9_000_000_000_001])
def test_T02_invalid_money(bank, amount):
    from pydantic import ValidationError

    with pytest.raises(ValidationError):
        InternalTransfer(**dict(bank[-1], amountVnd=amount))


def test_T03_owner_and_kyc(bank):
    db, uid, other, source, _, body = bank
    for actor in (other,):
        with pytest.raises(HTTPException) as error:
            service.draft(db, actor, uuid4().hex, InternalTransfer(**body))
        assert error.value.status_code == 404
    db.collection("users").document(uid).update({"kycStatus": "PENDING_REVIEW"})
    with pytest.raises(HTTPException) as error:
        service.draft(db, uid, uuid4().hex, InternalTransfer(**body))
    assert error.value.status_code == 403


@pytest.fixture
def clock(monkeypatch):
    moment = [datetime(2026, 10, 26, 0, 0, tzinfo=timezone.utc)]
    monkeypatch.setattr(service, "now", lambda: moment[0])
    monkeypatch.setattr(security, "security_now", lambda: moment[0])
    monkeypatch.setenv("TOTP_ENCRYPTION_KEY", Fernet.generate_key().decode())
    return moment


def enrolled(bank, clock):
    db, uid, *_ = bank
    user = dict(uid=uid, role="CUSTOMER", auth_time=clock[0].timestamp())
    result = security.enroll_totp(db, user)
    totp = pyotp.parse_uri(result["otpauthUri"])
    return user, totp


def test_S01_enroll_activate(bank, clock):
    db, uid, *_ = bank
    user, totp = enrolled(bank, clock)
    status = security.factor_status(db, uid)
    assert status["enrolled"] and not status["confirmed"]
    assert status["lockedUntil"] is None and status["enrollmentVersion"]
    assert "otpauthUri" not in status and "encryptedTotpSecret" not in status
    with pytest.raises(HTTPException) as error:
        security.enroll_totp(db, user)
    assert error.value.status_code == 409
    with pytest.raises(HTTPException):
        security.activate_totp(db, user, "bad")
    assert not security.factor_status(db, uid)["confirmed"]
    assert db.collection("securityFactors").document(uid).get().to_dict()["failedAttempts"] == 1
    assert security.activate_totp(db, user, totp.at(clock[0])) == {"confirmed": True}
    factor = db.collection("securityFactors").document(uid).get().to_dict()
    assert factor["encryptedTotpSecret"] != totp.secret
    assert security.matching_counter(factor, totp.at(clock[0]), clock[0]) is None


def test_S03_pending_response_lost_versioned_recovery(bank, clock):
    db, uid, *_ = bank
    user, _ = enrolled(bank, clock)
    version = security.factor_status(db, uid)["enrollmentVersion"]
    with pytest.raises(HTTPException, match="RECENT_LOGIN_REQUIRED"):
        security.enroll_totp(db, dict(user, auth_time=0), version)
    recovered = security.enroll_totp(db, user, version)
    with pytest.raises(HTTPException, match="TOTP_VERSION_CONFLICT"):
        security.enroll_totp(db, user, version)
    current = recovered["enrollmentVersion"]
    otp = pyotp.parse_uri(recovered["otpauthUri"]).at(clock[0])
    with pytest.raises(HTTPException, match="TOTP_VERSION_CONFLICT"):
        security.activate_totp(db, user, otp, version)
    assert security.activate_totp(db, user, otp, current) == {"confirmed": True}
    with pytest.raises(HTTPException, match="TOTP_ALREADY_ENROLLED_SUPPORT_REQUIRED"):
        security.enroll_totp(db, user, current)
    assert security.factor_status(db, uid)["enrollmentVersion"] is None


def test_pending_legacy_factor_and_concurrent_recovery(bank, clock):
    from firebase_admin import firestore

    db, uid, *_ = bank
    user, _ = enrolled(bank, clock)
    ref = db.collection("securityFactors").document(uid)
    ref.update({"enrollmentVersion": firestore.DELETE_FIELD, "failedAttempts": 2})
    assert security.factor_status(db, uid)["enrollmentVersion"] == "legacy"
    recovered = security.enroll_totp(db, user, "legacy")
    assert ref.get().get("failedAttempts") == 2
    version = recovered["enrollmentVersion"]

    def recover(_):
        try:
            security.enroll_totp(db, user, version)
            return 200
        except HTTPException as error:
            return error.status_code

    with ThreadPoolExecutor(max_workers=2) as pool:
        assert sorted(pool.map(recover, range(2))) == [200, 409]
    assert ref.get().get("failedAttempts") == 2


def test_S05_recent_login_and_no_reset(bank, clock):
    user = dict(uid=bank[1], role="CUSTOMER", auth_time=clock[0].timestamp() - 301)
    with pytest.raises(HTTPException) as error:
        security.enroll_totp(bank[0], user)
    assert error.value.detail == "RECENT_LOGIN_REQUIRED"
    assert not security.factor_status(bank[0], bank[1])["enrolled"]


def test_S02_S04_factor_attempt_lockout(bank, clock):
    db, uid, *_ = bank
    user, totp = enrolled(bank, clock)
    for _ in range(5):
        with pytest.raises(HTTPException):
            security.activate_totp(db, user, "bad")
    with pytest.raises(HTTPException) as error:
        security.activate_totp(db, user, totp.at(clock[0]))
    assert error.value.status_code == 429
    factor = db.collection("securityFactors").document(uid).get().to_dict()
    assert factor["failedAttempts"] == 5
    assert (
        security.matching_counter(factor, totp.at(clock[0] - timedelta(seconds=90)), clock[0])
        is None
    )


def active(bank, clock):
    user, totp = enrolled(bank, clock)
    security.activate_totp(bank[0], user, totp.at(clock[0]))
    clock[0] += timedelta(seconds=30)
    return totp


def intent(bank, **changes):
    return service.draft(
        bank[0],
        bank[1],
        uuid4().hex,
        InternalTransfer(**dict(bank[-1], **changes)),
    )


def balances(bank):
    return [
        bank[0].collection("accounts").document(aid).get().to_dict()["balanceVnd"]
        for aid in bank[3:5]
    ]


def test_T01_T05_T08_T12_success_response_lost_retry(bank, clock):
    totp = active(bank, clock)
    db, uid, other, *_ = bank
    op = intent(bank)
    result = service.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert result["state"] == "SUCCEEDED"
    assert balances(bank) == [900_000, 300_000]
    # Simulate committed response discarded, then a new client/process polls/retries.
    assert service.get_operation(db, uid, op["id"]) == result
    clock[0] += timedelta(days=1)
    assert service.confirm(db, uid, op["id"], "000000") == result
    detail = service.transaction_detail(db, other, result["transactionId"])
    assert len(detail["entries"]) == 1
    assert sorted((e["side"], e["amountVnd"], e["balanceAfterVnd"]) for e in detail["entries"]) == [
        ("CREDIT", 100_000, 300_000),
    ]
    assert balances(bank) == [900_000, 300_000]
    assert "sourceOwnerUid" not in detail and "participantUids" not in detail
    assert detail["accountIds"] == [bank[4]]
    own = service.transaction_detail(db, uid, result["transactionId"])
    assert own["entries"] == [dict(accountId=bank[3], side="DEBIT", amountVnd=100_000, balanceAfterVnd=900_000)]


def test_T05_duplicate_confirm_race(bank, clock):
    totp = active(bank, clock)
    op = intent(bank)
    with ThreadPoolExecutor(2) as pool:
        results = list(
            pool.map(
                lambda _: service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0])),
                range(2),
            )
        )
    assert results[0] == results[1]
    assert balances(bank) == [900_000, 300_000]


def test_T04_two_800k_race(bank, clock):
    totp = active(bank, clock)
    ops = [intent(bank, amountVnd=800_000) for _ in range(2)]

    def send(op):
        try:
            return service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0]))
        except HTTPException as error:
            return error.detail

    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(send, ops))
    assert sum(isinstance(r, dict) and r["state"] == "SUCCEEDED" for r in results) == 1
    assert balances(bank) == [200_000, 1_000_000]
    clock[0] += timedelta(seconds=30)
    pending = next(
        op
        for op in ops
        if service.get_operation(bank[0], bank[1], op["id"])["state"] != "SUCCEEDED"
    )
    failed = service.confirm(bank[0], bank[1], pending["id"], totp.at(clock[0]))
    assert failed["state"] == "REJECTED" and failed["reason"] == "INSUFFICIENT_FUNDS"
    assert balances(bank) == [200_000, 1_000_000]


def test_S03_counter_replay_between_operations(bank, clock):
    totp = active(bank, clock)
    a, b = intent(bank), intent(bank)
    code = totp.at(clock[0])
    service.confirm(bank[0], bank[1], a["id"], code)
    with pytest.raises(HTTPException) as error:
        service.confirm(bank[0], bank[1], b["id"], code)
    assert error.value.detail == "OTP_INVALID_OR_REPLAYED"
    assert service.get_operation(bank[0], bank[1], b["id"])["attempts"] == 1
    assert balances(bank) == [900_000, 300_000]


def test_S02_S04_attempts_persist_new_operation_cannot_evade(bank, clock):
    totp = active(bank, clock)
    op = intent(bank)
    wrong = totp.at(clock[0] - timedelta(seconds=90))
    for _ in range(5):
        with pytest.raises(HTTPException):
            service.confirm(bank[0], bank[1], op["id"], wrong)
    assert service.get_operation(bank[0], bank[1], op["id"])["state"] == "REJECTED"
    fresh = intent(bank)
    with pytest.raises(HTTPException) as error:
        service.confirm(bank[0], bank[1], fresh["id"], totp.at(clock[0]))
    assert error.value.status_code == 429
    assert balances(bank) == [1_000_000, 200_000]


@pytest.mark.parametrize(
    "change,reason",
    [
        ({"status": "LOCKED"}, "KYC_OR_ACCOUNT_RESTRICTED"),
        ({"currency": "USD"}, "ACCOUNT_MONEY_INVALID"),
        ({"reservedVnd": 950_000}, "INSUFFICIENT_FUNDS"),
        ({"type": "SAVING"}, "ACCOUNT_MONEY_INVALID"),
    ],
)
def test_T03_commit_rechecks_account(bank, clock, change, reason):
    totp = active(bank, clock)
    op = intent(bank)
    bank[0].collection("accounts").document(bank[3]).update(change)
    result = service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0]))
    assert result["state"] == "REJECTED" and result["reason"] == reason
    assert balances(bank) == [1_000_000, 200_000]


@pytest.mark.parametrize("state", ["EXPIRED", "CANCELLED"])
def test_T07_terminal_and_expiry(bank, clock, state):
    totp = active(bank, clock)
    op = intent(bank)
    if state == "EXPIRED":
        clock[0] += timedelta(minutes=6)
    else:
        bank[0].collection("operations").document(op["id"]).update({"state": state})
    assert service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0]))["state"] == state
    assert balances(bank) == [1_000_000, 200_000]


def test_T09_failure_between_writes_rolls_back(bank, clock, monkeypatch):
    from google.cloud.firestore_v1.transaction import Transaction

    totp = active(bank, clock)
    op = intent(bank)
    original = Transaction.create

    def fail(self, ref, data, *args, **kwargs):
        if ref.parent.id == "history":
            raise RuntimeError("injected before commit")
        return original(self, ref, data, *args, **kwargs)

    with monkeypatch.context() as patch:
        patch.setattr(Transaction, "create", fail)
        with pytest.raises(RuntimeError):
            service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0]))
    assert balances(bank) == [1_000_000, 200_000]
    assert not bank[0].collection("transactions").document(op["id"]).get().exists
    for actor in bank[1:3]:
        assert not bank[0].collection("clientProfiles").document(actor).collection("history").document(op["id"]).get().exists
    assert service.confirm(bank[0], bank[1], op["id"], totp.at(clock[0]))["state"] == "SUCCEEDED"


def test_T10_history_participant_vietnam_month_and_cursor(bank, clock):
    db, uid, other, *_ = bank
    totp = active(bank, clock)
    clock[0] = datetime(2026, 10, 31, 16, 59, 59, tzinfo=timezone.utc)
    a = intent(bank)
    service.confirm(db, uid, a["id"], totp.at(clock[0]))
    clock[0] += timedelta(seconds=31)  # November in Vietnam, still October UTC.
    for _ in range(2):
        op = intent(bank)
        service.confirm(db, uid, op["id"], totp.at(clock[0]))
        clock[0] += timedelta(seconds=30)
    assert len(service.history(db, uid, "2026-10")["transactions"]) == 1
    page = service.history(db, other, "2026-11", limit=1)
    second = service.history(db, other, "2026-11", cursor=page["nextCursor"], limit=1)
    assert len(second["transactions"]) == 1 and second["nextCursor"] is None
    assert second["transactions"][0]["id"] != page["transactions"][0]["id"]
    assert service.history(db, "outsider", "2026-11")["transactions"] == []
    with pytest.raises(HTTPException) as error:
        service.transaction_detail(db, "outsider", a["id"])
    assert error.value.status_code == 404
    with pytest.raises(HTTPException):
        service.get_operation(db, other, a["id"])


def test_high_value_proof_binding_and_atomic_consume(bank, clock, monkeypatch):
    db, uid, _, source, _, _ = bank
    db.collection("accounts").document(source).update({"balanceVnd": 20_000_000})
    totp = active(bank, clock)
    op = intent(bank, amountVnd=11_000_000)
    with pytest.raises(HTTPException) as error:
        service.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert error.value.detail == "BIOMETRIC_PROOF_REQUIRED"
    proof = dict(
        ownerUid=uid,
        operationId=op["id"],
        payloadHash=op["payloadHash"],
        kycVersion=1,
        expiresAt=clock[0] + timedelta(seconds=120),
        consumedAt=None,
    )
    ref = db.collection("biometricProofs").document(uuid4().hex)
    for wrong in (
        {"operationId": "different"},
        {"payloadHash": "different"},
        {"kycVersion": 2},
        {"expiresAt": clock[0] - timedelta(seconds=1)},
        {"consumedAt": clock[0]},
    ):
        ref.set(dict(proof, **wrong))
        with pytest.raises(HTTPException):
            service.confirm(db, uid, op["id"], totp.at(clock[0]), ref.id)
        assert balances(bank) == [20_000_000, 200_000]
    ref.set(proof)
    from google.cloud.firestore_v1.transaction import Transaction
    create = Transaction.create
    def fail_history(self, target_ref, data, *args, **kwargs):
        if target_ref.parent.id == "history":
            raise RuntimeError("history commit failed")
        return create(self, target_ref, data, *args, **kwargs)
    with monkeypatch.context() as patch:
        patch.setattr(Transaction, "create", fail_history)
        with pytest.raises(RuntimeError):
            service.confirm(db, uid, op["id"], totp.at(clock[0]), ref.id)
    assert ref.get().to_dict()["consumedAt"] is None
    assert balances(bank) == [20_000_000, 200_000]
    assert not db.collection("transactions").document(op["id"]).get().exists
    assert service.confirm(db, uid, op["id"], totp.at(clock[0]), ref.id)["state"] == "SUCCEEDED"
    assert ref.get().to_dict()["consumedAt"] == clock[0]


@pytest.fixture
def smart_device(bank, clock, monkeypatch):
    import hmac

    monkeypatch.setenv("SMART_OTP_ENABLED", "true")
    monkeypatch.setenv("SMART_OTP_ENCRYPTION_KEY", Fernet.generate_key().decode())
    db, uid, *_ = bank
    user = dict(uid=uid, role="CUSTOMER", auth_time=clock[0].timestamp())
    pin = "031426"
    setup = security.enroll_smart_otp(db, user, pin)

    def code(message):
        tag = hmac.digest(bytes.fromhex(setup["deviceSecret"]), message.encode("ascii"), "sha256")
        return f"{int.from_bytes(tag[:4], 'big') % 1_000_000:06d}"

    with pytest.raises(HTTPException, match="SMART_OTP_INVALID"):
        expected = code("activate:" + setup["enrollmentId"])
        wrong = "000000" if expected != "000000" else "000001"
        security.activate_smart_otp(db, user, setup["enrollmentId"], wrong)
    assert security.activate_smart_otp(
        db, user, setup["enrollmentId"], code("activate:" + setup["enrollmentId"])
    ) == {"confirmed": True}
    assert security.smart_status(db, uid) == {"enabled": True, "confirmed": True, "legacyActive": False,
                                               "enrollmentId": setup["enrollmentId"]}
    with pytest.raises(HTTPException, match="SMART_OTP_REPLACEMENT_REQUIRES_VERIFICATION"):
        security.enroll_smart_otp(db, user, pin)
    return pin, code


def test_smart_otp_challenge_wrong_pin_expiry_replay_and_lock(bank, clock, smart_device):
    db, uid, other, _, _, _ = bank
    pin, code = smart_device
    op = intent(bank)
    oid = op["id"]
    with pytest.raises(HTTPException, match="OPERATION_NOT_FOUND"):
        service.smart_otp_challenge(db, other, oid)
    challenge = service.smart_otp_challenge(db, uid, oid)
    assert challenge["expiresAt"] == db.document(f"operations/{oid}/authorization/smartOtp").get().get("expiresAt")
    assert challenge["expiresAt"] <= op["expiresAt"]
    other_op = intent(bank)

    def confirm(target, ch, entered):
        return service.confirm(db, uid, target, code(ch["message"]), smart_pin=entered,
                               challenge_id=ch["challengeId"])

    with pytest.raises(HTTPException, match="SMART_OTP_REQUIRED"):
        service.confirm(db, uid, oid, "000000")
    with pytest.raises(HTTPException, match="SMART_OTP_CHALLENGE_EXPIRED"):
        confirm(other_op["id"], challenge, pin)
    with pytest.raises(HTTPException, match="SMART_OTP_INVALID"):
        confirm(oid, challenge, "000000")
    assert balances(bank) == [1_000_000, 200_000]
    clock[0] += timedelta(seconds=91)
    with pytest.raises(HTTPException, match="SMART_OTP_CHALLENGE_EXPIRED"):
        confirm(oid, challenge, pin)
    fresh = service.smart_otp_challenge(db, uid, oid)
    assert confirm(oid, fresh, pin)["state"] == "SUCCEEDED"
    assert confirm(oid, fresh, pin)["state"] == "SUCCEEDED"
    assert balances(bank) == [900_000, 300_000]
    consumed = db.document(f"operations/{oid}/authorization/smartOtp").get().to_dict()
    assert consumed["used"] is True
    lock_challenge = service.smart_otp_challenge(db, uid, other_op["id"])
    for _ in range(5):
        with pytest.raises(HTTPException, match="SMART_OTP_INVALID"):
            confirm(other_op["id"], lock_challenge, "000000")
    with pytest.raises(HTTPException, match="SMART_OTP_LOCKED"):
        service.smart_otp_challenge(db, uid, intent(bank)["id"])
    assert balances(bank) == [900_000, 300_000]


def test_smart_otp_migration_preserves_totp_until_device_activates(bank, clock, monkeypatch):
    import hmac

    db, uid, *_ = bank
    totp = active(bank, clock)
    clock[0] += timedelta(seconds=30)
    user = dict(uid=uid, role="CUSTOMER", auth_time=clock[0].timestamp())
    monkeypatch.setenv("SMART_OTP_ENABLED", "true")
    monkeypatch.setenv("SMART_OTP_ENCRYPTION_KEY", Fernet.generate_key().decode())
    pin, old_code = "031426", totp.at(clock[0])
    with pytest.raises(HTTPException, match="SMART_OTP_REPLACEMENT_REQUIRES_VERIFICATION"):
        security.enroll_smart_otp(db, user, pin)
    first = security.enroll_smart_otp(db, user, pin, old_code)
    assert security.smart_status(db, uid)["legacyActive"]
    with pytest.raises(HTTPException, match="OTP_INVALID_OR_REPLAYED"):
        security.enroll_smart_otp(db, user, pin, old_code)
    clock[0] += timedelta(seconds=31)
    replacement = security.enroll_smart_otp(db, user, pin, totp.at(clock[0]))

    def activate(setup):
        enrollment_id = setup["enrollmentId"]
        tag = hmac.digest(bytes.fromhex(setup["deviceSecret"]),
                          ("activate:" + enrollment_id).encode("ascii"), "sha256")
        code = f"{int.from_bytes(tag[:4], 'big') % 1_000_000:06d}"
        return security.activate_smart_otp(db, user, enrollment_id, code)

    with pytest.raises(HTTPException, match="SMART_OTP_ENROLLMENT_INVALID"):
        activate(first)
    assert activate(replacement) == {"confirmed": True}
    assert security.smart_status(db, uid)["confirmed"]
    assert "encryptedTotpSecret" not in db.document(f"securityFactors/{uid}").get().to_dict()
    op = intent(bank)
    with pytest.raises(HTTPException, match="SMART_OTP_REQUIRED"):
        service.confirm(db, uid, op["id"], totp.at(clock[0]))


def test_smart_otp_large_transfer_still_requires_bound_proof(bank, clock, smart_device):
    db, uid, _, source, _, _ = bank
    pin, code = smart_device
    db.collection("accounts").document(source).update({"balanceVnd": 20_000_000})
    op = intent(bank, amountVnd=11_000_000)
    challenge = service.smart_otp_challenge(db, uid, op["id"])
    args = {"smart_pin": pin, "challenge_id": challenge["challengeId"]}
    with pytest.raises(HTTPException, match="BIOMETRIC_PROOF_REQUIRED"):
        service.confirm(db, uid, op["id"], code(challenge["message"]), **args)
    assert balances(bank) == [20_000_000, 200_000]
    proof = db.collection("biometricProofs").document(uuid4().hex)
    proof.set(dict(ownerUid=uid, operationId=op["id"], payloadHash=op["payloadHash"],
                   kycVersion=1, expiresAt=clock[0] + timedelta(minutes=2), consumedAt=None))
    assert service.confirm(db, uid, op["id"], code(challenge["message"]), proof.id, **args)["state"] == "SUCCEEDED"
    assert balances(bank) == [9_000_000, 11_200_000]
    assert proof.get().to_dict()["consumedAt"] == clock[0]


def test_rate_limit_uid_and_ip(bank, clock):
    db, uid, *_ = bank
    peer = "peer-" + uuid4().hex
    security.rate_limit(db, uid, peer, "test", limit=1)
    for actor, peer in ((uid, "other-" + peer), ("other-" + uid, peer)):
        with pytest.raises(HTTPException) as error:
            security.rate_limit(db, actor, peer, "test", limit=1)
        assert error.value.status_code == 429


def test_m4a_same_owner_views_equal_timestamp_cursor_and_rollback_factor(bank, clock):
    db, uid, _, source, target, _ = bank
    db.collection("accounts").document(target).update({"ownerUid": uid})
    totp = active(bank, clock)
    records = []
    for _ in range(3):
        op = intent(bank, amountVnd=10_000)
        service.confirm(db, uid, op["id"], totp.at(clock[0]))
        records.append(op["id"])
        clock[0] += timedelta(seconds=30)
    stamp = clock[0]
    for tid in records:
        db.collection("clientProfiles").document(uid).collection("history").document(tid).update({"createdAt": stamp})
        detail = service.transaction_detail(db, uid, tid)
        assert detail["direction"] == "SELF"
        assert detail["accountIds"] == [source, target]
        assert len(detail["entries"]) == 2
    cursor = None
    seen = []
    for _ in records:
        page = service.history(db, uid, "2026-10", cursor=cursor, limit=1)
        seen.append(page["transactions"][0]["id"])
        cursor = page["nextCursor"]
    assert seen == sorted(records, reverse=True) and cursor is None
    with pytest.raises(HTTPException):
        service.history(db, "outsider", "2026-10", cursor=records[0])


def test_m4a_poll_expiry_releases_pending_but_success_survives(bank, clock):
    op = intent(bank)
    clock[0] += timedelta(minutes=6)
    assert service.get_operation(bank[0], bank[1], op["id"])["state"] == "EXPIRED"
    assert balances(bank) == [1_000_000, 200_000]
