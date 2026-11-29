"""U01–U04 against the explicit isolated Firebase project, without provider calls."""
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from uuid import uuid4

import pyotp
import pytest
from fastapi import HTTPException
from pydantic import ValidationError
from backend.tests.test_transactions import bank, clock
from backend.schemas import BillPayment, PhoneTopup, MoviePurchase
from backend.services import transaction_service as engine
from backend.services.integration_service import SERVICE_VAULT
from backend import security, seed
from backend.config import Settings


@pytest.fixture
def vnpay(services, monkeypatch):
    monkeypatch.setenv("VNPAY_TMN_CODE", "TESTM006")
    monkeypatch.setenv("VNPAY_HASH_SECRET", "isolated-vnpay-adapter-test-secret")
    monkeypatch.setenv("VNPAY_RETURN_URL", "https://example.test/api/v1/vnpay/return")
    from backend.services import integration_service as gateway
    db, uid, _, source, _, prefix, totp, _ = services
    op = draft(services, MoviePurchase, catalogId=prefix + "-movie-demo", quantity=1, paymentMethod="VNPAY")
    return services, op, gateway


def paid_params(op, gateway, clock):
    p = dict(vnp_TmnCode="TESTM006", vnp_TxnRef=op["id"], vnp_Amount=str(op["payload"]["amountVnd"] * 100),
             vnp_ResponseCode="00", vnp_TransactionStatus="00", vnp_TransactionNo="12345678",
             vnp_OrderInfo="Thanh toan phim " + op["id"], vnp_PayDate=gateway.vnpay_date(clock[0]))
    p["vnp_SecureHash"] = gateway.vnpay_hash(gateway.vnpay_canonical(p), gateway.vnpay_settings().secret)
    return p


def test_V01_auth_checkout_no_internal_debit_and_return_untrusted(vnpay, clock):
    s, op, gateway = vnpay
    db, uid, other, source, _, prefix, totp, _ = s
    with pytest.raises(HTTPException): gateway.vnpay_checkout(db, uid, op["id"], "127.0.0.1")
    with pytest.raises(HTTPException): gateway.vnpay_checkout(db, other, op["id"], "127.0.0.1")
    done = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert done["state"] == "PENDING_VNPAY"
    assert engine.confirm(db, uid, op["id"], "000000")["state"] == "PENDING_VNPAY"
    url = gateway.vnpay_checkout(db, uid, op["id"], "127.0.0.1")["checkoutUrl"]
    from urllib.parse import urlsplit, parse_qsl
    p = dict(parse_qsl(urlsplit(url).query))
    assert url.startswith("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?")
    assert gateway.vnpay_verify(p, gateway.vnpay_settings())
    assert p["vnp_Amount"] == "9000000" and p["vnp_CurrCode"] == "VND"
    from backend.routers.banking import vnpay_return
    assert vnpay_return().status_code == 200
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000
    assert db.document("catalog/" + prefix + "-movie-demo").get().get("sold") == 0
    clock[0] += timedelta(minutes=16)
    assert engine.get_operation(db, uid, op["id"])["state"] == "PENDING_VNPAY"
    with pytest.raises(HTTPException): gateway.vnpay_checkout(db, uid, op["id"], "127.0.0.1")


@pytest.mark.parametrize("field,value,code", [("vnp_SecureHash", "0"*128,"97"),
    ("vnp_TmnCode","BADM0006","97"), ("vnp_TxnRef","a"*64,"01"),
    ("vnp_Amount","1","04"), ("vnp_CurrCode","USD","04"),
    ("vnp_TransactionStatus","02","99"), ("vnp_TransactionStatus","XX","99"),
    ("vnp_ResponseCode","XX","99"), ("vnp_PayDate","20000101000000","99"),
    ("vnp_OrderInfo","another order","99"), ("vnp_TransactionNo","not-a-number","99")])
def test_V02_bad_callback_never_settles(vnpay, clock, field, value, code):
    s, op, gateway = vnpay
    db, uid, _, source, _, _, totp, _ = s
    engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    p = paid_params(op, gateway, clock)
    p[field] = value
    if field != "vnp_SecureHash": p["vnp_SecureHash"] = gateway.vnpay_hash(gateway.vnpay_canonical(p), gateway.vnpay_settings().secret)
    assert gateway.vnpay_ipn(db, p) == code
    assert engine.get_operation(db, uid, op["id"])["state"] == "PENDING_VNPAY"
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000


def test_V03_concurrent_duplicate_late_ipn_atomic_history(vnpay, clock, emulator):
    s, op, gateway = vnpay
    db, uid, _, source, _, prefix, totp, _ = s
    engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    p = paid_params(op, gateway, clock)
    clock[0] += timedelta(hours=1)
    client = emulator[0]
    with ThreadPoolExecutor(4) as pool:
        results = list(pool.map(lambda _: client.get('/api/v1/vnpay/ipn',params=p).json()['RspCode'], range(4)))
    # Firestore contention can return the documented retry ACK 99; the provider retries the same ref.
    assert set(results) <= {'00','02','99'}
    retried = [client.get('/api/v1/vnpay/ipn',params=p).json()['RspCode'] if code == '99' else code for code in results]
    assert sorted(retried) == ["00","02","02","02"]
    assert engine.get_operation(db, uid, op["id"])["state"] == "SUCCEEDED"
    assert db.document("catalog/" + prefix + "-movie-demo").get().get("sold") == 1
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000
    history = engine.transaction_detail(db, uid, op["id"])
    assert history["entries"] == [] and history["paymentMethod"] == "VNPAY"
    assert len(list(db.document("transactions/"+op["id"]).collection("entries").stream())) == 0


@pytest.mark.parametrize("issue", ["soldout", "started"])
def test_V04_paid_after_capacity_or_start_requires_review(vnpay, clock, issue):
    s, op, gateway = vnpay
    db, uid, _, _, _, prefix, totp, _ = s
    engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    p = paid_params(op, gateway, clock)
    movie = db.document("catalog/" + prefix + "-movie-demo")
    if issue == "soldout": movie.update({"sold": movie.get().get("capacity")})
    else: clock[0] += timedelta(days=2)
    assert gateway.vnpay_ipn(db,p) == "00"
    assert engine.get_operation(db,uid,op["id"])["state"] == "PAID_REVIEW"
    order = db.document("orders/" + op["id"]).get().to_dict()
    assert order["state"] == "PAID" and order["fulfillmentStatus"] == "REVIEW_REQUIRED"
    assert gateway.vnpay_ipn(db,p) == "02"


def test_V03_history_failure_rolls_back_paid_and_capacity(vnpay, clock, monkeypatch):
    s, op, gateway = vnpay
    db, uid, _, _, _, prefix, totp, _ = s
    engine.confirm(db,uid,op["id"],totp.at(clock[0]))
    p = paid_params(op,gateway,clock)
    original = engine.mobile_history
    def fail(*args): raise RuntimeError("injected history failure")
    monkeypatch.setattr(engine,"mobile_history", fail)
    with pytest.raises(RuntimeError): gateway.vnpay_ipn(db,p)
    assert db.document("orders/"+op["id"]).get().get("state") == "PENDING_VNPAY"
    assert db.document("catalog/"+prefix+"-movie-demo").get().get("sold") == 0
    monkeypatch.setattr(engine,"mobile_history",original)
    assert gateway.vnpay_ipn(db,p) == "00"


def test_V04_http_fake_return_and_duplicate_parameters(vnpay, clock, emulator):
    s, op, gateway = vnpay
    db, uid, _, _, _, _, totp, _ = s
    engine.confirm(db,uid,op["id"],totp.at(clock[0]))
    client = emulator[0]
    p = paid_params(op,gateway,clock)
    assert client.get('/api/v1/vnpay/return',params=p).status_code == 200
    assert engine.get_operation(db,uid,op['id'])['state'] == 'PENDING_VNPAY'
    assert client.get('/api/v1/vnpay/ipn',params=list(p.items())+[('vnp_Amount','1')]).json()['RspCode'] == '99'
    assert client.get('/api/v1/vnpay/ipn',params=p).json()['RspCode'] == '00'
    assert client.get('/api/v1/vnpay/ipn',params=p).json()['RspCode'] == '02'


def test_V01_high_proof_totp_kyc_and_zero_balance(vnpay, clock):
    s, _, gateway = vnpay
    db, uid, _, source, _, prefix, totp, _ = s
    db.document('accounts/'+source).update({'balanceVnd':0})
    db.document('catalog/'+prefix+'-movie-demo').update({'unitPriceVnd':11000000})
    op = draft(s,MoviePurchase,catalogId=prefix+'-movie-demo',quantity=1,paymentMethod='VNPAY')
    with pytest.raises(HTTPException, match='BIOMETRIC_PROOF_REQUIRED'):
        engine.confirm(db,uid,op['id'],totp.at(clock[0]))
    proof = db.document('biometricProofs/'+uuid4().hex)
    proof.create(dict(ownerUid=uid,operationId=op['id'],payloadHash=op['payloadHash'],kycVersion=1,
                      expiresAt=clock[0]+timedelta(minutes=1),consumedAt=None))
    factor = db.document('securityFactors/'+uid)
    saved=factor.get().to_dict()
    factor.update({'confirmed':False})
    with pytest.raises(HTTPException, match='TOTP_NOT_ACTIVE'):
        engine.confirm(db,uid,op['id'],totp.at(clock[0]),proof.id)
    factor.set(saved)
    assert engine.confirm(db,uid,op['id'],totp.at(clock[0]),proof.id)['state']=='PENDING_VNPAY'
    assert proof.get().get('consumedAt') == clock[0]
    assert db.document('accounts/'+source).get().get('balanceVnd') == 0
    clock[0]+=timedelta(seconds=30)
    another=draft(s,MoviePurchase,catalogId=prefix+'-movie-demo',quantity=1,paymentMethod='VNPAY')
    with pytest.raises(HTTPException,match='BIOMETRIC_PROOF_REQUIRED'):
        engine.confirm(db,uid,another['id'],totp.at(clock[0]),proof.id)
    db.document('users/'+uid).update({'kycStatus':'REJECTED'})
    fresh = db.document('biometricProofs/'+uuid4().hex)
    fresh.create(dict(ownerUid=uid,operationId=another['id'],payloadHash=another['payloadHash'],kycVersion=1,
                      expiresAt=clock[0]+timedelta(minutes=1),consumedAt=None))
    assert engine.confirm(db,uid,another['id'],totp.at(clock[0]),fresh.id)['reason']=='KYC_OR_ACCOUNT_RESTRICTED'


@pytest.mark.parametrize('fault',['none','signature','amount','currency','status','timeout'])
def test_V04_querydr_verified_or_stays_pending(vnpay, clock, fault):
    import httpx, json
    s, op, gateway = vnpay
    db,uid,_,_,_,_,totp,_=s
    engine.confirm(db,uid,op['id'],totp.at(clock[0]))
    with pytest.raises(HTTPException,match='VNPAY_QUERY_WAIT'):
        gateway.vnpay_reconcile(db,uid,op['id'],'127.0.0.1')
    clock[0]+=timedelta(minutes=6)
    calls=[]
    def provider(request):
        calls.append(1)
        body=json.loads(request.content)
        keys=('vnp_RequestId','vnp_Version','vnp_Command','vnp_TmnCode','vnp_TxnRef','vnp_TransactionDate','vnp_CreateDate','vnp_IpAddr','vnp_OrderInfo')
        assert body['vnp_SecureHash']==gateway.vnpay_hash('|'.join(body[k] for k in keys),gateway.vnpay_settings().secret)
        if fault=='timeout':raise httpx.ReadTimeout('isolated timeout')
        result=paid_params(op,gateway,clock)
        result.update(vnp_ResponseId='response01',vnp_Command='querydr',vnp_Message='Success',vnp_BankCode='NCB',vnp_TransactionType='01')
        if fault=='amount':result['vnp_Amount']='1'
        if fault=='currency':result['vnp_CurrCode']='USD'
        if fault=='status':result['vnp_TransactionStatus']='01'
        keys=('vnp_ResponseId','vnp_Command','vnp_ResponseCode','vnp_Message','vnp_TmnCode','vnp_TxnRef','vnp_Amount','vnp_BankCode','vnp_PayDate','vnp_TransactionNo','vnp_TransactionType','vnp_TransactionStatus','vnp_OrderInfo','vnp_PromotionCode','vnp_PromotionAmount')
        result['vnp_SecureHash']=gateway.vnpay_hash('|'.join(result.get(k,'') for k in keys),gateway.vnpay_settings().secret)
        if fault=='signature':result['vnp_SecureHash']='0'*128
        return httpx.Response(200,json=result)
    if fault in {'signature','amount','currency','timeout'}:
        with pytest.raises(HTTPException,match='VNPAY_QUERY_UNCERTAIN'):
            gateway.vnpay_reconcile(db,uid,op['id'],'127.0.0.1',httpx.MockTransport(provider))
    else:
        gateway.vnpay_reconcile(db,uid,op['id'],'127.0.0.1',httpx.MockTransport(provider))
    assert len(calls)==1
    assert engine.get_operation(db,uid,op['id'])['state']==('SUCCEEDED' if fault=='none' else 'PENDING_VNPAY')


def test_V03_failure_then_late_success_is_not_lost(vnpay, clock):
    s,op,gateway=vnpay
    db,uid,_,_,_,_,totp,_=s
    engine.confirm(db,uid,op['id'],totp.at(clock[0]))
    p=paid_params(op,gateway,clock)
    failed=dict(p,vnp_ResponseCode='24',vnp_TransactionStatus='02')
    failed['vnp_SecureHash']=gateway.vnpay_hash(gateway.vnpay_canonical(failed),gateway.vnpay_settings().secret)
    assert gateway.vnpay_ipn(db,failed)=='00'
    assert engine.get_operation(db,uid,op['id'])['state']=='PAYMENT_FAILED'
    assert gateway.vnpay_ipn(db,p)=='00'
    assert engine.get_operation(db,uid,op['id'])['state']=='SUCCEEDED'
    assert gateway.vnpay_ipn(db,failed)=='99'


@pytest.fixture
def services(bank, clock):
    db, uid, other, source, target, _ = bank
    prefix = uuid4().hex
    seed.demo_services(db, Settings.from_env(), uid, prefix, clock[0] + timedelta(days=1))
    def enroll(actor):
        user = dict(uid=actor, role="CUSTOMER", auth_time=clock[0].timestamp())
        data = security.enroll_totp(db, user)
        totp = pyotp.parse_uri(data["otpauthUri"])
        security.activate_totp(db, user, totp.at(clock[0]), data["enrollmentVersion"])
        return totp
    totp = enroll(uid)
    other_totp = enroll(other)
    clock[0] += timedelta(seconds=30)
    return db, uid, other, source, target, prefix, totp, other_totp


def draft(s, cls, **fields):
    db, uid, _, source, _, prefix, *_ = s
    kind = {BillPayment: "BILL_PAYMENT", PhoneTopup: "PHONE_TOPUP", MoviePurchase: "MOVIE_PURCHASE"}[cls]
    return engine.draft(db, uid, uuid4().hex, cls(kind=kind, sourceAccountId=source, **fields))


@pytest.mark.parametrize("bill,amount", [("electricity", 325000), ("water", 125000)])
def test_U01_bill_owner_pay_once_atomic_history(services, clock, bill, amount):
    db, uid, other, source, _, prefix, totp, _ = services
    body = BillPayment(kind="BILL_PAYMENT", sourceAccountId=source, billId=prefix + "-" + bill)
    with pytest.raises(HTTPException):
        engine.draft(db, other, uuid4().hex, body)
    key = uuid4().hex
    op = engine.draft(db, uid, key, body)
    assert engine.draft(db, uid, key, body) == op
    assert op["payload"]["amountVnd"] == amount
    duplicate = engine.draft(db, uid, uuid4().hex, body)
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(lambda oid: engine.confirm(db, uid, oid, totp.at(clock[0])), [op["id"], duplicate["id"]]))
    assert sorted(r["state"] for r in results) == ["REJECTED", "SUCCEEDED"]
    winner = next(r for r in results if r["state"] == "SUCCEEDED")
    assert engine.confirm(db, uid, winner["id"], "000000")["state"] == "SUCCEEDED"
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000 - amount
    assert db.document("bills/" + body.billId).get().get("paidOrderId") == winner["id"]
    assert db.document("orders/" + winner["id"]).get().get("transactionId") == winner["id"]
    history = engine.transaction_detail(db, uid, winner["id"])
    assert history["amountVnd"] == amount and len(history["entries"]) == 1
    assert history["entries"][0]["accountId"] == source
    with pytest.raises(HTTPException):
        engine.transaction_detail(db, other, winner["id"])


@pytest.mark.parametrize("phone", ["0123456789", "090abc1234", "+14085551234", "", "09000000000"])
def test_U02_invalid_phone(phone):
    with pytest.raises(ValidationError):
        PhoneTopup(kind="PHONE_TOPUP", sourceAccountId="a", catalogId="topup", phone=phone)


def test_U02_topup_price_normalization_and_result(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    op = draft(services, PhoneTopup, catalogId=prefix + "-topup-50", phone="0900000001")
    assert op["quote"]["phone"] == "+84900000001"
    assert op["payload"]["amountVnd"] == 50000
    done = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert done["state"] == "SUCCEEDED"
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0])) == done
    assert db.document("accounts/" + source).get().get("balanceVnd") == 950000


@pytest.mark.parametrize("extra", [{"amountVnd": 1}, {"unitPriceVnd": 1}, {"state": "PAID"}, {"ownerUid": "other"}, {"transactionId": "fake"}])
def test_U04_client_cannot_supply_money_or_payment_state(extra):
    with pytest.raises(ValidationError):
        MoviePurchase(kind="MOVIE_PURCHASE", sourceAccountId="a", catalogId="m", quantity=1, **extra)


@pytest.mark.parametrize("quantity", [0, -1, 11, True, 1.5])
def test_U03_invalid_quantity(quantity):
    with pytest.raises(ValidationError):
        MoviePurchase(kind="MOVIE_PURCHASE", sourceAccountId="a", catalogId="m", quantity=quantity)


def test_U03_last_capacity_concurrent_buyers(services, clock):
    db, uid, other, source, target, prefix, totp, other_totp = services
    movie = prefix + "-movie-demo"
    db.document("catalog/" + movie).update({"capacity": 1})
    a = draft(services, MoviePurchase, catalogId=movie, quantity=1)
    b = engine.draft(db, other, uuid4().hex, MoviePurchase(kind="MOVIE_PURCHASE", sourceAccountId=target, catalogId=movie, quantity=1))
    assert db.document("catalog/" + movie).get().get("sold") == 0  # No reservation while awaiting OTP.
    with ThreadPoolExecutor(2) as pool:
        futures = [pool.submit(engine.confirm, db, actor, op["id"], otp.at(clock[0]))
                   for actor, op, otp in [(uid, a, totp), (other, b, other_totp)]]
        results = [f.result() for f in futures]
    assert sorted(r["state"] for r in results) == ["REJECTED", "SUCCEEDED"]
    assert db.document("catalog/" + movie).get().get("sold") == 1
    assert sum(db.document("accounts/" + aid).get().get("balanceVnd") for aid in (source, target)) == 1200000 - 90000
    for result in results:
        assert db.document("orders/" + result["id"]).get().get("state") == result["state"]
        assert db.document("transactions/" + result["id"]).get().exists == (result["state"] == "SUCCEEDED")


def test_U04_method_exclusion_idempotency_and_price_change(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    body = MoviePurchase(kind="MOVIE_PURCHASE", sourceAccountId=source, catalogId=prefix + "-movie-demo", quantity=1)
    key = uuid4().hex
    op = engine.draft(db, uid, key, body)
    with pytest.raises(HTTPException, match="IDEMPOTENCY_CONFLICT"):
        engine.draft(db, uid, key, body.model_copy(update={"paymentMethod": "VNPAY"}))
    with pytest.raises(HTTPException, match="VNPAY_NOT_AVAILABLE"):
        engine.draft(db, uid, uuid4().hex, body.model_copy(update={"paymentMethod": "VNPAY"}))
    db.document("catalog/" + body.catalogId).update({"unitPriceVnd": 100000})
    done = engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert done["state"] == "REJECTED" and done["reason"] in {"ORDER_BINDING_INVALID", "QUOTE_CHANGED_REVIEW_AGAIN"}
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000
    assert db.document("catalog/" + body.catalogId).get().get("sold") == 0


def test_U03_expired_and_failed_auth_never_consume_capacity(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    op = draft(services, MoviePurchase, catalogId=prefix + "-movie-demo", quantity=2)
    accepted_window = {totp.at(clock[0] + timedelta(seconds=offset)) for offset in (-30, 0, 30)}
    wrong = next(str(i).zfill(6) for i in range(100) if str(i).zfill(6) not in accepted_window)
    with pytest.raises(HTTPException):
        engine.confirm(db, uid, op["id"], wrong)
    assert db.document("catalog/" + prefix + "-movie-demo").get().get("sold") == 0
    clock[0] += timedelta(minutes=6)
    assert engine.get_operation(db, uid, op["id"])["state"] == "EXPIRED"
    assert db.document("orders/" + op["id"]).get().get("state") == "EXPIRED"
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000


def test_U04_history_failure_rolls_back_all_writes(services, clock, monkeypatch):
    db, uid, _, source, _, prefix, totp, _ = services
    op = draft(services, BillPayment, billId=prefix + "-electricity")
    factor_before = db.document("securityFactors/" + uid).get().to_dict()
    def fail(*args):
        raise RuntimeError("injected history construction failure")
    monkeypatch.setattr(engine, "mobile_history", fail)
    with pytest.raises(RuntimeError):
        engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    assert db.document("accounts/" + source).get().get("balanceVnd") == 1000000
    assert db.document("bills/" + prefix + "-electricity").get().get("state") == "UNPAID"
    assert db.document("orders/" + op["id"]).get().get("state") == "AWAITING_AUTH"
    assert db.document("operations/" + op["id"]).get().get("state") == "AWAITING_AUTH"
    assert not db.document("transactions/" + op["id"]).get().exists
    assert db.document("securityFactors/" + uid).get().to_dict() == factor_before


def test_U01_foreign_bill_with_own_source_and_kyc_restriction(services):
    db, uid, other, source, target, prefix, *_ = services
    foreign = BillPayment(kind="BILL_PAYMENT", sourceAccountId=target, billId=prefix + "-water")
    with pytest.raises(HTTPException, match="BILL_NOT_FOUND"):
        engine.draft(db, other, uuid4().hex, foreign)
    db.document("users/" + uid).update({"kycStatus": "PENDING_REVIEW"})
    with pytest.raises(HTTPException, match="KYC_OR_ACCOUNT_RESTRICTED"):
        draft(services, BillPayment, billId=prefix + "-water")


def test_U03_high_value_requires_bound_proof_and_active_totp(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    db.document("accounts/" + source).update({"balanceVnd": 20000000})
    db.document("catalog/" + prefix + "-movie-demo").update({"unitPriceVnd": 11000000})
    op = draft(services, MoviePurchase, catalogId=prefix + "-movie-demo", quantity=1)
    assert op["requiresBiometric"] is True
    db.document("securityFactors/" + uid).update({"confirmed": False})
    with pytest.raises(HTTPException, match="TOTP_NOT_ACTIVE"):
        engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    db.document("securityFactors/" + uid).update({"confirmed": True})
    with pytest.raises(HTTPException, match="BIOMETRIC_PROOF_REQUIRED"):
        engine.confirm(db, uid, op["id"], totp.at(clock[0]))
    with pytest.raises(HTTPException, match="BIOMETRIC_PROOF_REQUIRED"):
        engine.confirm(db, uid, op["id"], totp.at(clock[0]), "foreign-proof")
    assert db.document("accounts/" + source).get().get("balanceVnd") == 20000000
    assert db.document("catalog/" + prefix + "-movie-demo").get().get("sold") == 0
    # Isolated engine fixture only; photo matching is tested separately through KYC endpoints.
    proof = db.collection("biometricProofs").document(uuid4().hex)
    proof.create(dict(ownerUid=uid, operationId=op["id"], payloadHash=op["payloadHash"],
                      kycVersion=1, expiresAt=clock[0] + timedelta(minutes=1), consumedAt=None))
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0]), proof.id)["state"] == "SUCCEEDED"
    assert proof.get().get("consumedAt") == clock[0]
    assert db.document("orders/" + op["id"]).get().get("state") == "SUCCEEDED"
    assert engine.transaction_detail(db, uid, op["id"])["amountVnd"] == 11000000


def test_U04_api_rejects_extra_fields_and_anonymous_access(emulator, identities):
    client, _, db = emulator
    body = dict(kind="MOVIE_PURCHASE", sourceAccountId="a", catalogId="b", quantity=1, state="SUCCEEDED")
    assert client.post("/api/v1/operations", json=body).status_code == 401
    headers = {"Authorization": "Bearer " + identities["customer"], "Idempotency-Key": uuid4().hex}
    assert client.post("/api/v1/operations", headers=headers, json=body).status_code == 422
    assert client.post("/api/v1/operations", headers=headers, json=dict(body, quantity=True)).status_code == 422


@pytest.mark.parametrize("price", [True, 0, -50000, 15000, 50000.5])
def test_U02_invalid_server_denomination(services, price):
    db, _, _, _, _, prefix, *_ = services
    db.document("catalog/" + prefix + "-topup-50").update({"unitPriceVnd": price})
    with pytest.raises(HTTPException):
        draft(services, PhoneTopup, catalogId=prefix + "-topup-50", phone="0900000001")


def test_U03_showtime_insufficient_balance_and_confirm_kyc(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    movie = db.document("catalog/" + prefix + "-movie-demo")
    movie.update({"startsAt": clock[0]})
    with pytest.raises(HTTPException, match="MOVIE_SOLD_OUT_OR_STARTED"):
        draft(services, MoviePurchase, catalogId=movie.id, quantity=1)
    movie.update({"startsAt": clock[0] + timedelta(days=1)})
    op = draft(services, MoviePurchase, catalogId=movie.id, quantity=1)
    db.document("accounts/" + source).update({"balanceVnd": 0})
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0]))["reason"] == "INSUFFICIENT_FUNDS"
    assert movie.get().get("sold") == 0
    db.document("accounts/" + source).update({"balanceVnd": 1000000})
    op = draft(services, MoviePurchase, catalogId=movie.id, quantity=1)
    db.document("users/" + uid).update({"kycStatus": "REJECTED"})
    assert engine.confirm(db, uid, op["id"], totp.at(clock[0]))["reason"] == "KYC_OR_ACCOUNT_RESTRICTED"
    assert movie.get().get("sold") == 0


def test_U04_same_movie_order_concurrent_confirm_is_one_sale(services, clock):
    db, uid, _, source, _, prefix, totp, _ = services
    op = draft(services, MoviePurchase, catalogId=prefix + "-movie-demo", quantity=2)
    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(lambda _: engine.confirm(db, uid, op["id"], totp.at(clock[0])), range(2)))
    assert results[0] == results[1] and results[0]["state"] == "SUCCEEDED"
    assert db.document("catalog/" + prefix + "-movie-demo").get().get("sold") == 2
    assert db.document("accounts/" + source).get().get("balanceVnd") == 820000
    assert len(list(db.document("transactions/" + op["id"]).collection("entries").stream())) == 2

# External transfer tests share the existing engine fixtures; all money stays isolated.
from backend import demobank
from backend.config import DemoBankSettings
from backend.schemas import ExternalTransfer
from backend.services import integration_service as external_service
from fastapi.testclient import TestClient
import httpx
import time


def provider_transport(receiver, fault=None):
    def send(request):
        response = receiver.request(request.method, request.url.raw_path.decode(), content=request.content, headers=dict(request.headers))
        if fault:
            fault(request, response)
        return httpx.Response(response.status_code, content=response.content, headers=dict(response.headers))
    return httpx.MockTransport(send)


@pytest.fixture
def receiver(tmp_path):
    path = str(tmp_path / 'receiver.sqlite3')
    demobank.seed_accounts(path)
    secret = 'isolated-emulator-demobank-hmac-secret-v1'
    with TestClient(demobank.create_app(path, secret)) as client:
        yield path, secret, client


@pytest.fixture
def external(bank, clock, receiver, monkeypatch):
    db, uid, other, source, target, _ = bank
    monkeypatch.setattr(engine, 'EXTERNAL_VAULT', 'external-fixture-' + uid)
    db.document('accounts/' + engine.EXTERNAL_VAULT).set(dict(ownerUid='__bank__', type='SYSTEM', purpose='EXTERNAL',
        status='ACTIVE', currency='VND', balanceVnd=0, reservedVnd=0))
    user=dict(uid=uid,role='CUSTOMER',auth_time=clock[0].timestamp())
    data=security.enroll_totp(db,user)
    otp=pyotp.parse_uri(data['otpauthUri'])
    security.activate_totp(db,user,otp.at(clock[0]),data['enrollmentVersion'])
    clock[0]+=timedelta(seconds=30)
    path, secret, client=receiver
    provider=external_service.DemoBankClient(DemoBankSettings('http://demobank',secret),provider_transport(client))
    body=ExternalTransfer(kind='EXTERNAL_TRANSFER',sourceAccountId=source,targetBank='DEMOBANK',
                          targetAccountNumber='200000000001',amountVnd=100000)
    try:
        yield db,uid,source,body,otp,provider
    finally:
        from google.cloud.firestore_v1.base_query import FieldFilter
        for row in db.collection('outbox').where(filter=FieldFilter('ownerUid','==',uid)).stream():
            row.reference.delete()


def external_intent(external):
    db,uid,_,body,_,provider=external
    return engine.draft(db,uid,uuid4().hex,body,provider)


def authorize(external,clock,op=None):
    db,uid,_,_,otp,_=external
    op=op or external_intent(external)
    return engine.confirm(db,uid,op['id'],otp.at(clock[0]))


def remote_history(provider):
    code,data=provider.request('GET','/accounts/200000000001/history')
    assert code==200
    return data


def test_E01_authorized_hold_then_atomic_settle(external,clock):
    db,uid,source,_,otp,provider=external
    op=authorize(external,clock)
    assert op['state']=='PENDING_EXTERNAL'
    assert db.document('accounts/'+source).get().get('balanceVnd')==1000000
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    assert engine.transaction_detail(db,uid,op['id'])['status']=='PENDING_EXTERNAL'
    assert engine.transaction_detail(db,uid,op['id'])['entries']==[]
    assert engine.confirm(db,uid,op['id'],'000000')['state']=='PENDING_EXTERNAL'
    assert external_service.process_outbox(db,op['id'],provider)
    assert db.document('accounts/'+source).get().get('balanceVnd')==900000
    assert db.document('accounts/'+source).get().get('reservedVnd')==0
    assert remote_history(provider)['balanceVnd']==100000
    assert len(remote_history(provider)['entries'])==1
    assert engine.get_operation(db,uid,op['id'])['state']=='SUCCEEDED'
    detail=engine.transaction_detail(db,uid,op['id'])
    assert detail['status']=='SUCCEEDED' and len(detail['entries'])==1
    assert not external_service.process_outbox(db,op['id'],provider)
    assert engine.confirm(db,uid,op['id'],'000000')['state']=='SUCCEEDED'
    assert remote_history(provider)['balanceVnd']==100000


def test_E02_confirm_and_worker_races_no_double_money(external,clock):
    db,uid,source,_,otp,provider=external
    op=external_intent(external)
    with ThreadPoolExecutor(2) as pool:
        states=list(pool.map(lambda _:engine.confirm(db,uid,op['id'],otp.at(clock[0]))['state'],range(2)))
    assert states==['PENDING_EXTERNAL']*2
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    with ThreadPoolExecutor(2) as pool:
        list(pool.map(lambda _:external_service.process_outbox(db,op['id'],provider),range(2)))
    assert remote_history(provider)['balanceVnd']==100000
    assert len(remote_history(provider)['entries'])==1
    assert db.document('accounts/'+source).get().get('balanceVnd')==900000


def test_E02_receiver_duplicate_hash_conflict_and_hmac(receiver):
    path,secret,client=receiver
    provider=external_service.DemoBankClient(DemoBankSettings('http://demobank',secret),provider_transport(client))
    raw=dict(transferId=uuid4().hex*2,sourceBank='MONEBANK',sourceAccountNumber='100000000001',
             targetAccountNumber='200000000001',senderName='Fixture',amountVnd=100000,currency='VND',memo='')
    result=provider.send(raw)
    assert provider.send(raw)==result
    code,_=provider.request('POST','/transfers',dict(raw,amountVnd=200000))
    assert code==409
    assert remote_history(provider)['balanceVnd']==100000
    assert client.post('/transfers',json=raw).status_code==401
    stamp=str(int(time.time())-120)
    body=demobank.canonical(raw)
    headers={'X-DemoBank-Timestamp':stamp,'X-DemoBank-Signature':demobank.signature(secret,stamp,'POST','/transfers',body)}
    assert client.post('/transfers',content=body,headers=headers).status_code==401
    headers['X-DemoBank-Timestamp']=str(int(time.time()))
    assert client.post('/transfers',content=body,headers=headers).status_code==401
    headers['X-DemoBank-Signature']='not-a-valid-mac'
    assert client.post('/transfers',content=body,headers=headers).status_code==401
    headers['X-DemoBank-Signature']=demobank.signature(secret,headers['X-DemoBank-Timestamp'],'POST','/transfers',body)
    assert client.post('/transfers',content=demobank.canonical(dict(raw,amountVnd=200000)),headers=headers).status_code==401
    assert client.get('/accounts/200000000001/history').status_code==401


def test_E03_response_lost_after_receive_restart_and_query(external,clock,receiver):
    db,uid,source,_,_,provider=external
    path,secret,client=receiver
    calls=[]
    def lost(request,response):
        calls.append(request.method)
        if request.method=='POST':
            assert response.status_code==200
            raise httpx.ReadTimeout('isolated response loss')
    broken=external_service.DemoBankClient(DemoBankSettings('http://demobank',secret),provider_transport(client,lost))
    op=authorize(external,clock)
    assert not external_service.process_outbox(db,op['id'],broken)
    assert remote_history(provider)['balanceVnd']==100000
    assert db.document('accounts/'+source).get().get('balanceVnd')==1000000
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    clock[0]+=timedelta(seconds=31)
    # Reopen an independent receiver app on the same durable SQLite database.
    with TestClient(demobank.create_app(path,secret)) as restarted:
        restored=external_service.DemoBankClient(DemoBankSettings('http://demobank',secret),provider_transport(restarted,
            lambda request,response:calls.append(request.method)))
        assert external_service.process_outbox(db,op['id'],restored)
    assert calls.count('POST')==1
    assert db.document('accounts/'+source).get().get('balanceVnd')==900000
    assert remote_history(provider)['balanceVnd']==100000
    assert len(remote_history(provider)['entries'])==1


def test_E04_definite_rejection_releases_once(external,clock,receiver):
    db,uid,source,_,_,provider=external
    op=external_intent(external)
    with demobank.connection(receiver[0]) as sql:
        sql.execute("UPDATE accounts SET status='LOCKED' WHERE account_number='200000000001'")
    op=authorize(external,clock,op)
    assert external_service.process_outbox(db,op['id'],provider)
    assert engine.get_operation(db,uid,op['id'])['state']=='REJECTED'
    assert db.document('accounts/'+source).get().get('balanceVnd')==1000000
    assert db.document('accounts/'+source).get().get('reservedVnd')==0
    assert engine.transaction_detail(db,uid,op['id'])['status']=='REJECTED'
    assert not external_service.process_outbox(db,op['id'],provider)
    assert len(remote_history(provider)['entries'])==0


def test_E03_unverified_or_wrong_receipt_never_releases(external,clock):
    db,uid,source,_,_,provider=external
    op=authorize(external,clock)
    invalid=external_service.DemoBankClient(provider.settings,httpx.MockTransport(
        lambda request:httpx.Response(200,json={'status':'REJECTED'})))
    assert not external_service.process_outbox(db,op['id'],invalid)
    assert engine.get_operation(db,uid,op['id'])['state']=='PENDING_EXTERNAL'
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    clock[0]+=timedelta(seconds=31)
    class WrongReceipt:
        def receipt(self,oid):
            return dict(transferId=oid,payloadHash='wrong',status='REJECTED',amountVnd=100000,
                        targetAccountNumber='200000000001',currency='VND',simulation=True)
    assert not external_service.process_outbox(db,op['id'],WrongReceipt())
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    clock[0]+=timedelta(days=1)
    assert engine.get_operation(db,uid,op['id'])['state']=='PENDING_EXTERNAL'


def test_E04_settlement_history_failure_keeps_hold_then_recovers(external,clock,monkeypatch):
    db,uid,source,_,_,provider=external
    op=authorize(external,clock)
    original=engine.mobile_history
    def fail(*args):
        raise RuntimeError('isolated history failure')
    monkeypatch.setattr(engine,'mobile_history',fail)
    assert not external_service.process_outbox(db,op['id'],provider)
    assert remote_history(provider)['balanceVnd']==100000
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    assert db.document('accounts/'+source).get().get('balanceVnd')==1000000
    assert not list(db.document('transactions/'+op['id']).collection('entries').stream())
    monkeypatch.setattr(engine,'mobile_history',original)
    clock[0]+=timedelta(seconds=31)
    assert external_service.process_outbox(db,op['id'],provider)
    assert db.document('accounts/'+source).get().get('balanceVnd')==900000
    assert len(remote_history(provider)['entries'])==1


def test_E01_owner_kyc_proof_and_available_balance(external,clock):
    db,uid,source,body,otp,provider=external
    with pytest.raises(HTTPException):
        engine.draft(db,'wrong-owner',uuid4().hex,body,provider)
    db.document('accounts/'+source).update({'balanceVnd':20000000})
    high=engine.draft(db,uid,uuid4().hex,body.model_copy(update={'amountVnd':11000000}),provider)
    with pytest.raises(HTTPException,match='BIOMETRIC_PROOF_REQUIRED'):
        engine.confirm(db,uid,high['id'],otp.at(clock[0]))
    assert db.document('accounts/'+source).get().get('reservedVnd')==0
    proof=db.collection('biometricProofs').document(uuid4().hex)
    proof.create(dict(ownerUid=uid,operationId=high['id'],payloadHash=high['payloadHash'],kycVersion=1,
                      expiresAt=clock[0]+timedelta(minutes=1),consumedAt=None))
    assert engine.confirm(db,uid,high['id'],otp.at(clock[0]),proof.id)['state']=='PENDING_EXTERNAL'
    assert proof.get().get('consumedAt')==clock[0]
    # Pending money cannot fund another transfer even with a new operation and counter.
    with pytest.raises(HTTPException,match='INSUFFICIENT_FUNDS'):
        engine.draft(db,uid,uuid4().hex,body.model_copy(update={'amountVnd':10000000}),provider)
    assert external_service.process_outbox(db,high['id'],provider)
    assert db.document('accounts/'+source).get().get('balanceVnd')==9000000


def test_E03_dead_worker_lease_and_fenced_late_response(external,clock):
    db,uid,source,_,_,provider=external
    op=authorize(external,clock)
    dead=external_service.claim_outbox(db,op['id'])
    paid=provider.send(dead['payload'])
    assert external_service.claim_outbox(db,op['id']) is None
    clock[0]+=timedelta(seconds=31)
    replacement=external_service.claim_outbox(db,op['id'])
    assert replacement['leaseToken']!=dead['leaseToken']
    engine.finish_external(db,dead,paid)
    assert db.document('accounts/'+source).get().get('reservedVnd')==100000
    engine.finish_external(db,replacement,provider.receipt(op['id']))
    assert db.document('accounts/'+source).get().get('balanceVnd')==900000
    assert len(remote_history(provider)['entries'])==1


def test_E01_hold_history_failure_rolls_back_auth_reservation_and_outbox(external,clock,monkeypatch):
    db,uid,source,_,otp,_=external
    op=external_intent(external)
    before=db.document('securityFactors/'+uid).get().to_dict()
    def fail(*args):
        raise RuntimeError('isolated reservation history failure')
    monkeypatch.setattr(engine,'mobile_history',fail)
    with pytest.raises(RuntimeError):
        engine.confirm(db,uid,op['id'],otp.at(clock[0]))
    assert db.document('accounts/'+source).get().get('reservedVnd')==0
    assert not db.document('outbox/'+op['id']).get().exists
    assert not db.document('transactions/'+op['id']).get().exists
    assert db.document('securityFactors/'+uid).get().to_dict()==before
    assert engine.get_operation(db,uid,op['id'])['state']=='AWAITING_AUTH'


def test_E01_auth_and_kyc_rechecked_before_hold(external,clock):
    db,uid,source,_,otp,_=external
    op=external_intent(external)
    db.document('securityFactors/'+uid).update({'confirmed':False})
    with pytest.raises(HTTPException,match='TOTP_NOT_ACTIVE'):
        engine.confirm(db,uid,op['id'],otp.at(clock[0]))
    assert db.document('accounts/'+source).get().get('reservedVnd')==0
    db.document('securityFactors/'+uid).update({'confirmed':True})
    db.document('users/'+uid).update({'kycStatus':'REJECTED'})
    assert engine.confirm(db,uid,op['id'],otp.at(clock[0]))['state']=='REJECTED'
    assert not db.document('outbox/'+op['id']).get().exists


def test_E02_draft_key_conflict_and_retry_without_provider(external):
    db,uid,_,body,_,provider=external
    key=uuid4().hex
    op=engine.draft(db,uid,key,body,provider)
    class Offline:
        def lookup(self,number):
            raise AssertionError('Existing intent must not need another lookup')
    assert engine.draft(db,uid,key,body,Offline())==op
    with pytest.raises(HTTPException,match='IDEMPOTENCY_CONFLICT'):
        engine.draft(db,uid,key,body.model_copy(update={'amountVnd':200000}),provider)


@pytest.fixture
def walking(monkeypatch):
    from backend.services import integration_service as maps
    import httpx
    monkeypatch.setenv('HEIGIT_API_KEY', 'isolated-routing-fixture-key')
    monkeypatch.setattr(maps, '_walk_cache', {})
    monkeypatch.setattr(maps, '_walk_users', {})
    monkeypatch.setattr(maps, '_walk_blocked_until', 0)
    monkeypatch.setattr(maps, '_walk_day', (0, 0))
    branches = [dict(id=str(i), name='Branch '+str(i), coordinates=[106.695+i*.001,10.776],
                     entranceVerified=True, version='1') for i in range(1, 6)]
    monkeypatch.setattr(maps, 'published_branches', lambda db: branches)
    calls, replies = [], []
    class Client:
        def __init__(self, **kwargs): pass
        def __enter__(self): return self
        def __exit__(self, *args): pass
        def post(self, url, **kwargs):
            calls.append(kwargs)
            if replies:
                value = replies.pop(0)
                if isinstance(value, Exception): raise value
                return value
            query = kwargs['json']; dest = query['coordinates'][1]
            index = round((dest[0]-106.695)*1000)
            data = dict(metadata=dict(query=dict(query, profile='foot-walking'), engine=dict(version='fixture')),
                features=[dict(geometry=dict(type='LineString', coordinates=query['coordinates']),
                    properties=dict(summary=dict(distance=1000-index*100, duration=1000)))])
            return httpx.Response(200, json=data, headers={'x-ratelimit-remaining':'1995'})
    monkeypatch.setattr(httpx, 'Client', Client)
    return maps, branches, calls, replies


def test_N03_compare_every_published_branch_by_road_distance_and_cache(walking):
    maps, branches, calls, _ = walking
    result = maps.walking_routes(None, 'fixture', [106.695,10.776])
    assert result['nearestBranchId'] == '5' and result['status'] == 'COMPLETE'
    assert result['publishedCount'] == result['comparedCount'] == len(calls) == 5
    assert all(c['json']['preference']=='shortest' and c['json']['radiuses']==[20,20] for c in calls)
    assert maps.walking_routes(None, 'fixture', [106.695,10.776])['cached']
    assert len(calls)==5
    with pytest.raises(HTTPException) as error:
        maps.walking_routes(None, 'fixture', [106.696,10.776])
    assert error.value.status_code == 429 and len(calls)==5


def test_N03_unverified_entrance_never_claims_nearest(walking):
    maps, branches, _, _ = walking
    branches[-1]['entranceVerified']=False
    result=maps.walking_routes(None,'fixture',[106.695,10.776])
    assert result['status']=='PARTIAL' and result['nearestBranchId'] is None
    assert result['candidateBranchId']=='5'


@pytest.mark.parametrize('issue', ['fastest','profile','binding','snap','nan','negative','straight-label','empty','missing'])
def test_N03_reject_unbound_or_unproven_route(walking, issue):
    maps, branches, _, _=walking
    origin=[106.695,10.776]; branch=branches[0]
    data=dict(metadata=dict(query=dict(profile='foot-walking',preference='shortest',coordinates=[origin,branch['coordinates']])),
        features=[dict(geometry=dict(type='LineString',coordinates=[origin,branch['coordinates']]), properties=dict(summary=dict(distance=500,duration=300)))])
    if issue=='fastest': data['metadata']['query']['preference']='fastest'
    elif issue=='profile': data['metadata']['query']['profile']='driving-car'
    elif issue=='binding': data['metadata']['query']['coordinates']=[origin,origin]
    elif issue=='snap': data['features'][0]['geometry']['coordinates']=[origin,[107,11]]
    elif issue=='nan': data['features'][0]['properties']['summary']['distance']=float('nan')
    elif issue=='negative': data['features'][0]['properties']['summary']['duration']=-1
    elif issue=='straight-label': data['features'][0]['geometry']['type']='Point'
    elif issue=='empty': data['features']=[]
    elif issue=='missing': data.pop('metadata')
    with pytest.raises((ValueError,KeyError,TypeError,IndexError)): maps.normalize_walking(data,origin,branch)


@pytest.mark.parametrize('issue', ['429','timeout','missing','auth'])
def test_N04_failure_partial_no_automatic_retry_or_false_nearest(walking, issue):
    import httpx
    maps, _, calls, replies=walking
    replies.append(httpx.ReadTimeout('fixture') if issue=='timeout' else httpx.Response({'429':429,'missing':404,'auth':403}[issue]))
    result=maps.walking_routes(None,'fixture',[106.695,10.776])
    assert result['status']=='PARTIAL' and result['nearestBranchId'] is None
    assert result['providerCalls']==len(calls)==(5 if issue=='missing' else 1)
    assert result['failures']
    maps.walking_routes(None,'fixture',[106.695,10.776])
    assert len(calls)==(5 if issue=='missing' else 1)


def test_N04_no_key_no_provider_request(walking, monkeypatch):
    maps,_,calls,_=walking
    monkeypatch.delenv('HEIGIT_API_KEY')
    with pytest.raises(HTTPException) as error: maps.walking_routes(None,'fixture',[106.695,10.776])
    assert error.value.detail=='ROUTING_NOT_CONFIGURED' and not calls


def test_N04_inflight_and_budget_deny_before_provider(walking):
    import time
    maps,_,calls,_=walking
    maps._walk_users['fixture']=(time.monotonic(), True)
    with pytest.raises(HTTPException): maps.walking_routes(None,'fixture',[106.695,10.776])
    maps._walk_users.clear();maps._walk_day=(int(time.time()//86400),99)
    with pytest.raises(HTTPException): maps.walking_routes(None,'fixture',[106.695,10.776])
    assert not calls


def test_N01_branch_rules_published_only_and_no_client_write(emulator, identities):
    import os, httpx
    _,_,db=emulator
    db.document('branches/m7-hidden-fixture').set(dict(published=False,name='Hidden',coordinates=[106.695,10.776]))
    base='http://'+os.environ['FIRESTORE_EMULATOR_HOST']+'/v1/projects/demo-monebank-test/databases/(default)/documents'
    headers={'Authorization':'Bearer '+identities['customer']}
    query={'structuredQuery':{'from':[{'collectionId':'branches'}], 'where':{'fieldFilter':{'field':{'fieldPath':'published'},'op':'EQUAL','value':{'booleanValue':True}}}}}
    response=httpx.post(base+':runQuery',headers=headers,json=query,timeout=10)
    assert response.status_code==200
    assert httpx.post(base+':runQuery',json=query,timeout=10).status_code==403
    assert httpx.get(base+'/branches/m7-hidden-fixture',headers=headers,timeout=10).status_code==403
    assert httpx.patch(base+'/branches/m7-client-write',headers=headers,json={'fields':{'published':{'booleanValue':True}}},timeout=10).status_code==403


def test_N04_walking_api_requires_identity_and_valid_coordinates(emulator, identities, monkeypatch):
    from backend.services import integration_service as maps
    client=emulator[0]
    calls=[]
    monkeypatch.setattr(maps,'walking_routes',lambda db,uid,origin: calls.append(origin) or {'status':'PARTIAL'})
    assert client.post('/api/v1/integrations/walking',json={'longitude':106.695,'latitude':10.776}).status_code==401
    headers={'Authorization':'Bearer '+identities['customer']}
    for body in ({'longitude':181,'latitude':10}, {'longitude':10,'latitude':91}, {'longitude':10,'latitude':10,'preference':'fastest'}):
        assert client.post('/api/v1/integrations/walking',headers=headers,json=body).status_code==422
    assert not calls
    assert client.post('/api/v1/integrations/walking',headers=headers,json={'longitude':106.695,'latitude':10.776}).json()['status']=='PARTIAL'
    assert calls==[[106.695,10.776]]


def test_N04_zero_quota_header_stops_remaining_set_and_other_users(walking):
    import httpx,time
    maps,branches,calls,replies=walking
    origin=[106.695,10.776]
    query=dict(profile='foot-walking',preference='shortest',coordinates=[origin,branches[0]['coordinates']])
    data=dict(metadata=dict(query=query),features=[dict(geometry=dict(type='LineString',coordinates=query['coordinates']),properties=dict(summary=dict(distance=500,duration=300)))])
    replies.append(httpx.Response(200,json=data,headers={'x-ratelimit-remaining':'0','x-ratelimit-reset':str(int(time.time()+3600))}))
    result=maps.walking_routes(None,'fixture',origin)
    assert result['status']=='PARTIAL' and result['comparedCount']==1 and len(calls)==1
    with pytest.raises(HTTPException) as error: maps.walking_routes(None,'other',origin)
    assert error.value.status_code==429 and len(calls)==1


def test_N01_reference_catalog_replacement_is_explicit_atomic_and_idempotent(emulator):
    import json
    from pathlib import Path
    from backend import seed
    from backend.config import Settings
    _,_,db=emulator
    settings=Settings.from_env()
    expected={b['id'] for b in json.loads((Path(seed.__file__).parent/'fixtures/data.json').read_text(encoding='utf-8'))['branches']}
    old=db.document('branches/osm-4595293633')
    original=old.get().to_dict()
    old.set(dict(name='Legacy reference',published=True,simulation=True,version='1',entranceVerified=False,coordinates=[106.6963579,10.7738985]))
    before={d.id for d in db.collection('branches').stream() if d.to_dict().get('published') is True}
    with pytest.raises(ValueError): seed.demo_branches(db,settings)
    assert {d.id for d in db.collection('branches').stream() if d.to_dict().get('published') is True}==before
    seed.demo_branches(db,settings,replace_catalog=True)
    assert {d.id for d in db.collection('branches').stream() if d.to_dict().get('published') is True}==expected
    assert seed.demo_branches(db,settings,replace_catalog=True)==dict(created=0,retired=0)
    for bid in expected: assert db.document('branches/'+bid).get().get('entranceVerified') is False
    protected=db.document('branches/m7-protected-'+uuid4().hex)
    protected.create(dict(name='Reviewed outside reference',published=True,simulation=False,version='1',entranceVerified=True,coordinates=[106.7,10.77]))
    try:
        with pytest.raises(ValueError): seed.demo_branches(db,settings,replace_catalog=True)
        assert protected.get().get('published') is True
    finally: protected.delete()
    if original is not None: old.set(dict(original,published=False,supersededBy='hcm-tdtu-nguyenhue-2026'))
    with pytest.raises(ValueError): seed.demo_branches(db,Settings('real-project','cloud'),replace_catalog=True)
