"""Service orders, DemoBank simulation and the VNPay sandbox adapter."""

from datetime import datetime, timedelta

from fastapi import HTTPException

KINDS = {"BILL_PAYMENT", "PHONE_TOPUP", "MOVIE_PURCHASE"}
SERVICE_VAULT = "demo-service-clearing"


def service_plan(db, tx, uid, payload, stamp, oid, confirming=False):
    kind, source_id = payload["kind"], payload["sourceAccountId"]
    source = db.collection("accounts").document(source_id).get(transaction=tx).to_dict() or {}
    vault = (db.collection("accounts").document(SERVICE_VAULT).get(transaction=tx).to_dict() or {}
             if payload.get("paymentMethod") == "INTERNAL" else {})
    order_ref = db.collection("orders").document(oid)
    order = order_ref.get(transaction=tx).to_dict() or {}
    if source.get("ownerUid") != uid:
        raise HTTPException(404, "ACCOUNT_NOT_FOUND")
    if source.get("type") != "CHECKING" or source.get("status") != "ACTIVE":
        raise HTTPException(409, "PRODUCT_ACCOUNT_RESTRICTED")
    if payload.get("paymentMethod") == "INTERNAL" and (vault.get("ownerUid") != "__bank__" or vault.get("type") != "SYSTEM"
            or vault.get("purpose") != "SERVICES" or vault.get("status") != "ACTIVE"):
        raise HTTPException(409, "DEMO_FUND_UNAVAILABLE")
    method = payload.get("paymentMethod")
    if method == "VNPAY":
        from backend.config import VNPaySettings
        if kind != "MOVIE_PURCHASE" or VNPaySettings.from_env() is None:
            raise HTTPException(409, "VNPAY_NOT_AVAILABLE")
    elif method != "INTERNAL":
        raise HTTPException(409, "PAYMENT_METHOD_INVALID")
    writes = []
    quote = dict(kind=kind, paymentMethod=method, simulation=True)
    if kind == "BILL_PAYMENT":
        item_ref = db.collection("bills").document(payload["billId"])
        item = item_ref.get(transaction=tx).to_dict() or {}
        if item.get("ownerUid") != uid:
            raise HTTPException(404, "BILL_NOT_FOUND")
        if (item.get("type") not in {"ELECTRICITY", "WATER"} or item.get("state") != "UNPAID"
                or item.get("simulation") is not True):
            raise HTTPException(409, "BILL_ALREADY_PAID_OR_UNAVAILABLE")
        amount = item.get("amountVnd")
        quote.update(billId=item_ref.id, type=item["type"], customerCode=item["customerCode"],
                     period=item["period"], amountVnd=amount)
        label = "Điện mô phỏng" if item["type"] == "ELECTRICITY" else "Nước mô phỏng"
        writes.append(("update", item_ref, dict(state="PAID", paidOrderId=oid, paidAt=stamp)))
    else:
        item_ref = db.collection("catalog").document(payload["catalogId"])
        item = item_ref.get(transaction=tx).to_dict() or {}
        expected = "TOPUP" if kind == "PHONE_TOPUP" else "MOVIE"
        if item.get("type") != expected or item.get("active") is not True or item.get("simulation") is not True:
            raise HTTPException(409, "CATALOG_UNAVAILABLE")
        price = item.get("unitPriceVnd")
        if type(price) is not int or price <= 0:
            raise HTTPException(409, "CATALOG_PRICE_INVALID")
        quantity = payload.get("quantity", 1)
        if type(quantity) is not int or not 1 <= quantity <= 10:
            raise HTTPException(422, "INVALID_QUANTITY")
        amount = price * quantity
        quote.update(catalogId=item_ref.id, title=item["title"], unitPriceVnd=price, quantity=quantity,
                     amountVnd=amount)
        label = item["title"]
        if kind == "PHONE_TOPUP":
            from backend.schemas import normalize_phone
            try:
                phone = normalize_phone(payload["phone"])
            except ValueError:
                raise HTTPException(422, "INVALID_PHONE") from None
            if price not in {10000, 20000, 50000, 100000, 200000, 500000} or quantity != 1:
                raise HTTPException(409, "INVALID_DENOMINATION")
            quote.update(phone=phone, carrier=item["carrier"])
        else:
            starts = item.get("startsAt")
            capacity, sold = item.get("capacity"), item.get("sold")
            if (not isinstance(starts, datetime) or starts.tzinfo is None or starts <= stamp
                    or type(capacity) is not int or type(sold) is not int
                    or not 0 <= sold <= capacity or quantity > capacity - sold):
                raise HTTPException(409, "MOVIE_SOLD_OUT_OR_STARTED")
            quote.update(startsAt=starts.isoformat(), cinema=item["cinema"])
            writes.append(("update", item_ref, dict(sold=sold + quantity)))
    if type(amount) is not int or not 0 < amount <= 9_000_000_000_000:
        raise HTTPException(409, "CATALOG_PRICE_INVALID")
    order_data = dict(ownerUid=uid, operationId=oid, kind=kind, paymentMethod=method,
                      sourceAccountId=source_id, amountVnd=amount, quote=quote, simulation=True, currency="VND")
    if confirming:
        if order.get("quote") != quote or order.get("amountVnd") != amount:
            raise HTTPException(409, "QUOTE_CHANGED_REVIEW_AGAIN")
        if (any(order.get(k) != v for k, v in order_data.items()) or order.get("state") != "AWAITING_AUTH"):
            raise HTTPException(409, "ORDER_BINDING_INVALID")
        writes.append(("update", order_ref, dict(state="SUCCEEDED", transactionId=oid, completedAt=stamp)))
    return dict(accounts={source_id: source, SERVICE_VAULT: vault},
                deltas={source_id: 0} if method == "VNPAY" else {source_id: -amount, SERVICE_VAULT: amount}, writes=writes, quote=quote,
                draftWrites=[("create", order_ref, dict(order_data, state="AWAITING_AUTH", createdAt=stamp,
                                                       expiresAt=stamp + timedelta(minutes=5)))],
                amount=amount, sourceId=source_id, targetId=SERVICE_VAULT,
                sourceNumber=source.get("accountNumber"), targetNumber="Dịch vụ mô phỏng",
                sourceOwner=uid, targetOwner="__bank__", recipientName=label)

# The external adapter never treats a transport error as a definitive rejection.
class DemoBankClient:
    def __init__(self, settings, transport=None):
        self.settings = settings
        self.transport = transport

    def request(self, method, path, body=None):
        import time
        import httpx
        from backend.demobank import canonical, signature, authenticated
        raw = b"" if body is None else canonical(body)
        stamp = str(int(time.time()))
        headers = {"X-DemoBank-Timestamp": stamp,
                   "X-DemoBank-Signature": signature(self.settings.secret, stamp, method, path, raw),
                   "Content-Type": "application/json"}
        with httpx.Client(base_url=self.settings.base_url, timeout=3, trust_env=False,
                          transport=self.transport, follow_redirects=False) as client:
            response = client.request(method, path, content=raw, headers=headers)
        if (len(response.content) > 65536 or not authenticated(self.settings.secret,
                response.headers.get("X-DemoBank-Timestamp"), response.headers.get("X-DemoBank-Signature"),
                str(response.status_code), path, response.content)):
            raise ValueError("UNVERIFIED_PROVIDER_RESPONSE")
        return response.status_code, response.json()

    def lookup(self, number):
        code, data = self.request("GET", "/accounts/" + number)
        if code == 404:
            raise HTTPException(404, "RECIPIENT_NOT_FOUND")
        if (code != 200 or data.get("accountNumber") != number or data.get("bank") != "DEMOBANK"
                or data.get("simulation") is not True or not isinstance(data.get("displayName"), str)
                or not 1 <= len(data["displayName"]) <= 100):
            raise ValueError("UNVERIFIED_PROVIDER_RESPONSE")
        return data

    def receipt(self, oid):
        code, data = self.request("GET", "/transfers/" + oid)
        if code == 404 and data == {"detail": "TRANSFER_NOT_FOUND"}:
            return None
        if code != 200:
            raise ValueError("PROVIDER_QUERY_UNCERTAIN")
        return data

    def send(self, payload):
        code, data = self.request("POST", "/transfers", payload)
        if code != 200:
            raise ValueError("PROVIDER_SEND_UNCERTAIN")
        return data


def demo_client():
    from backend.config import DemoBankSettings
    settings = DemoBankSettings.from_env()
    if settings is None:
        raise HTTPException(503, "DEMOBANK_UNAVAILABLE")
    return DemoBankClient(settings)


def external_lookup(number, provider=None):
    import httpx
    try:
        return (provider or demo_client()).lookup(number)
    except (httpx.HTTPError, ValueError):
        raise HTTPException(503, "DEMOBANK_UNAVAILABLE") from None


def claim_outbox(db, oid):
    from uuid import uuid4
    from firebase_admin import firestore
    from backend.database import commit_transaction
    from backend.services.transaction_service import now
    ref = db.collection("outbox").document(oid)
    token = uuid4().hex
    @firestore.transactional
    def claim(tx):
        data = ref.get(transaction=tx).to_dict() or {}
        stamp = now()
        if (data.get("state") != "PENDING" or data.get("nextAttemptAt", stamp) > stamp
                or (data.get("leaseUntil") and data["leaseUntil"] > stamp)):
            return None
        changes = dict(leaseToken=token, leaseUntil=stamp + timedelta(seconds=30),
                       attempts=data.get("attempts", 0) + 1)
        tx.update(ref, changes)
        return dict(data, **changes, id=oid)
    return commit_transaction(db, claim)


def retry_outbox(db, job, reason):
    from firebase_admin import firestore
    from backend.database import commit_transaction
    from backend.services.transaction_service import now
    ref = db.collection("outbox").document(job["id"])
    @firestore.transactional
    def retry(tx):
        data = ref.get(transaction=tx).to_dict() or {}
        if data.get("state") != "PENDING" or data.get("leaseToken") != job["leaseToken"]:
            return
        delay = min(300, 2 ** min(8, data.get("attempts", 1)))
        tx.update(ref, dict(leaseToken=None, leaseUntil=None, lastError=reason,
                           nextAttemptAt=now() + timedelta(seconds=delay)))
    commit_transaction(db, retry)


def process_outbox(db, oid, provider=None):
    import httpx
    from backend.services import transaction_service as engine
    job = claim_outbox(db, oid)
    if job is None:
        return False
    try:
        if engine.digest(job["payload"]) != job["payloadHash"] or job["payload"].get("transferId") != oid:
            raise ValueError("OUTBOX_BINDING_INVALID")
        client = provider or demo_client()
        result = client.receipt(oid)
        if result is None:
            result = client.send(job["payload"])
        if (result.get("transferId") != oid or result.get("payloadHash") != job["payloadHash"]
                or type(result.get("amountVnd")) is not int or result["amountVnd"] != job["payload"]["amountVnd"]
                or result.get("targetAccountNumber") != job["payload"]["targetAccountNumber"]
                or result.get("currency") != "VND" or result.get("simulation") is not True
                or result.get("status") not in {"SUCCEEDED", "REJECTED"}):
            raise ValueError("RECEIPT_BINDING_INVALID")
        engine.finish_external(db, job, result)
        return True
    except (httpx.HTTPError, ValueError, HTTPException):
        retry_outbox(db, job, "PROVIDER_OR_SETTLEMENT_UNCERTAIN")
        return False
    except Exception:
        # Includes a local DB/history failure after the receiver has committed.
        # Lease/retry stays durable; the next worker queries the same transfer ID.
        retry_outbox(db, job, "SETTLEMENT_RETRY_REQUIRED")
        return False


def process_due(db, stop=None):
    from google.cloud.firestore_v1.base_query import FieldFilter
    from backend.services.transaction_service import now
    jobs = db.collection("outbox").where(filter=FieldFilter("state", "==", "PENDING"))
    jobs = jobs.where(filter=FieldFilter("nextAttemptAt", "<=", now())).order_by("nextAttemptAt").limit(20)
    for row in jobs.stream():
        if stop is not None and stop.is_set():
            break
        process_outbox(db, row.id)


async def worker_loop(db, stop):
    import asyncio
    from starlette.concurrency import run_in_threadpool
    while not stop.is_set():
        try:
            await run_in_threadpool(process_due, db, stop)
        except Exception:
            # Persisted jobs and leases survive dependency outages and process death.
            pass
        try:
            await asyncio.wait_for(stop.wait(), timeout=1)
        except asyncio.TimeoutError:
            pass

# VNPay PAY 2.1.0: the browser return has no authority to settle an order.
def vnpay_settings():
    from backend.config import VNPaySettings
    settings = VNPaySettings.from_env()
    if settings is None:
        raise HTTPException(503, 'VNPAY_NOT_AVAILABLE')
    return settings


def vnpay_canonical(params):
    from urllib.parse import urlencode
    return urlencode(sorted((k, v) for k, v in params.items()
                            if k.startswith('vnp_') and k not in {'vnp_SecureHash', 'vnp_SecureHashType'} and v != ''))


def vnpay_hash(text, secret):
    import hashlib, hmac
    return hmac.new(secret.encode(), text.encode(), hashlib.sha512).hexdigest()


def vnpay_date(stamp):
    from datetime import timezone
    return stamp.astimezone(timezone(timedelta(hours=7))).strftime('%Y%m%d%H%M%S')


def authorize_vnpay(db, tx, op, profile, factor_ref, counter, proof_ref, stamp):
    from backend.services import transaction_service as engine
    settings = vnpay_settings()
    oid, uid = op['id'], op['ownerUid']
    checkout = dict(vnp_Version='2.1.0', vnp_Command='pay', vnp_TmnCode=settings.merchant,
                    vnp_Amount=str(op['payload']['amountVnd'] * 100), vnp_CurrCode='VND',
                    vnp_TxnRef=oid, vnp_OrderInfo='Thanh toan phim ' + oid, vnp_OrderType='other',
                    vnp_Locale='vn', vnp_ReturnUrl=settings.return_url, vnp_CreateDate=vnpay_date(stamp),
                    vnp_ExpireDate=vnpay_date(stamp + timedelta(minutes=15)))
    record = dict(id=oid, operationId=oid, kind=op['kind'], sourceAccountId=op['payload']['sourceAccountId'],
                  targetAccountId=SERVICE_VAULT, sourceOwnerUid=uid, targetOwnerUid='__bank__',
                  sourceAccountNumber=op['sourceAccountNumber'], targetAccountNumber='VNPay sandbox',
                  recipientName=op['recipientName'], memo='VNPay sandbox; khong tru so du MoneBank',
                  participantUids=[uid], amountVnd=op['payload']['amountVnd'], currency='VND',
                  status='PENDING_VNPAY', createdAt=stamp, completedAt=None, simulation=True,
                  feeVnd=0, paymentMethod='VNPAY')
    # Authorization, proof consumption and pending history are one commit. No account writes.
    tx.create(db.collection('transactions').document(oid), record)
    tx.create(db.collection('clientProfiles').document(uid).collection('history').document(oid),
              engine.mobile_history(record, uid, []))
    tx.update(db.collection('orders').document(oid), dict(state='PENDING_VNPAY', currency='VND',
              checkout=checkout, authorizedAt=stamp, checkoutExpiresAt=stamp + timedelta(minutes=15),
              paymentStatus='PENDING', fulfillmentStatus='UNFULFILLED', reservationPolicy='NO_HOLD'))
    tx.update(factor_ref, dict(lastUsedCounter=counter, failedAttempts=0, lockedUntil=None))
    if op['requiresBiometric']:
        tx.update(proof_ref, dict(consumedAt=stamp))
    changes = dict(state='PENDING_VNPAY', authorizedAt=stamp, transactionId=oid, reason=None)
    tx.update(db.collection('operations').document(oid), changes)
    return dict(op, **changes), None


def vnpay_checkout(db, uid, oid, ip):
    import ipaddress
    from backend.services import transaction_service as engine
    settings = vnpay_settings()
    op = engine.get_operation(db, uid, oid)
    order = db.collection('orders').document(oid).get().to_dict() or {}
    if (op['state'] != 'PENDING_VNPAY' or order.get('state') != 'PENDING_VNPAY'
            or order.get('ownerUid') != uid or order.get('paymentMethod') != 'VNPAY'
            or order.get('checkoutExpiresAt') <= engine.now()):
        raise HTTPException(409, 'VNPAY_CHECKOUT_UNAVAILABLE_QUERY_ORDER')
    params = dict(order['checkout'])
    if params['vnp_TmnCode'] != settings.merchant or params['vnp_ReturnUrl'] != settings.return_url:
        raise HTTPException(409, 'VNPAY_CONFIGURATION_CHANGED_QUERY_ORDER')
    try:
        params['vnp_IpAddr'] = str(ipaddress.ip_address(ip))
    except ValueError:
        raise HTTPException(422, 'INVALID_IP') from None
    signed = vnpay_canonical(params)
    return dict(checkoutUrl=settings.payment_url + '?' + signed + '&vnp_SecureHash=' + vnpay_hash(signed, settings.secret))


def vnpay_verify(params, settings):
    import hmac, re
    supplied = params.get('vnp_SecureHash', '')
    return (bool(re.fullmatch('[0-9a-fA-F]{128}', supplied))
            and hmac.compare_digest(vnpay_hash(vnpay_canonical(params), settings.secret), supplied.lower())
            and params.get('vnp_TmnCode') == settings.merchant)


def vnpay_ipn(db, params):
    settings = vnpay_settings()
    if not vnpay_verify(params, settings):
        return '97'
    return settle_vnpay(db, params, settings)


def settle_vnpay(db, params, settings):
    import re, hashlib
    from firebase_admin import firestore
    from backend.database import commit_transaction
    from backend.services import transaction_service as engine
    oid = params.get('vnp_TxnRef', '')
    if not re.fullmatch('[a-f0-9]{64}', oid):
        return '01'
    @firestore.transactional
    def commit(tx):
        order_ref = db.collection('orders').document(oid)
        order = order_ref.get(transaction=tx).to_dict() or {}
        op_ref = db.collection('operations').document(oid)
        op = op_ref.get(transaction=tx).to_dict() or {}
        record_ref = db.collection('transactions').document(oid)
        record = record_ref.get(transaction=tx).to_dict() or {}
        checkout = order.get('checkout', {})
        if (order.get('paymentMethod') != 'VNPAY' or order.get('kind') != 'MOVIE_PURCHASE'
                or order.get('operationId') != oid or op.get('ownerUid') != order.get('ownerUid')
                or checkout.get('vnp_TxnRef') != oid or checkout.get('vnp_TmnCode') != settings.merchant
                or order.get('state') not in {'PENDING_VNPAY', 'PAYMENT_FAILED', 'PAID'}
                or not record or not op.get('authorizedAt')
                or engine.digest([op['ownerUid'], op['payload']]) != op.get('payloadHash')
                or op['payload'].get('paymentMethod') != 'VNPAY'
                or op['payload'].get('amountVnd') != order.get('amountVnd')
                or op.get('quote') != order.get('quote')):
            return '01'
        # PAY callbacks do not specify CurrCode in the documented required fields.
        # Bind VND to the stored signed checkout and reject any conflicting extension.
        if (order.get('currency') != 'VND' or checkout.get('vnp_CurrCode') != 'VND'
                or params.get('vnp_CurrCode', 'VND') != 'VND'):
            return '04'
        if (params.get('vnp_Amount') != str(order['amountVnd'] * 100)
                or checkout.get('vnp_Amount') != params.get('vnp_Amount')):
            return '04'
        response, status = params.get('vnp_ResponseCode'), params.get('vnp_TransactionStatus')
        if (response not in {'00','07','09','10','11','12','13','24','51','65','75','79','99'}
                or status not in {'00','01','02','04','05','06','07','09'}
                or (response == '00') != (status == '00')
                or not re.fullmatch('[0-9]{1,15}', params.get('vnp_TransactionNo', ''))
                or params.get('vnp_OrderInfo') != checkout.get('vnp_OrderInfo')):
            return '99'
        paid = response == status == '00'
        if paid:
            try:
                paydate = datetime.strptime(params.get('vnp_PayDate', ''), '%Y%m%d%H%M%S')
                created = datetime.strptime(checkout['vnp_CreateDate'], '%Y%m%d%H%M%S')
                from datetime import timezone
                current = engine.now().astimezone(timezone(timedelta(hours=7))).replace(tzinfo=None)
                if not created <= paydate <= current + timedelta(minutes=5):
                    return '99'
            except ValueError:
                return '99'
        if order['state'] == 'PAID':
            return '02' if (paid and order.get('providerTransactionNo') == params['vnp_TransactionNo']) else '99'
        if not paid:
            # Unfinished, suspicious and reversal/refund statuses require reconciliation.
            # A verified error is distinct from browser close/local expiry.
            state = 'PAYMENT_FAILED' if status == '02' else 'PENDING_VNPAY'
            if order['state'] == state and order.get('providerStatus') == status:
                return '02'
            stamp = engine.now()
            changes = dict(state=state, providerStatus=status, providerResponse=response,
                           reason='VNPAY_VERIFIED_ERROR' if state == 'PAYMENT_FAILED' else 'VNPAY_RECONCILIATION_REQUIRED')
            updated = dict(record, status=state, completedAt=None)
            tx.update(order_ref, changes)
            tx.update(op_ref, changes)
            tx.set(record_ref, updated)
            tx.set(db.collection('clientProfiles').document(order['ownerUid']).collection('history').document(oid),
                   engine.mobile_history(updated, order['ownerUid'], []))
            return '00'
        item_ref = db.collection('catalog').document(order['quote']['catalogId'])
        item = item_ref.get(transaction=tx).to_dict() or {}
        stamp = engine.now()
        q = order['quote']
        capacity, sold = item.get('capacity'), item.get('sold')
        fulfill = (item.get('type') == 'MOVIE' and item.get('active') is True
                   and isinstance(item.get('startsAt'), datetime) and item['startsAt'] > stamp
                   and item['startsAt'].isoformat() == q['startsAt']
                   and type(capacity) is int and type(sold) is int and 0 <= sold <= capacity
                   and q['quantity'] <= capacity - sold)
        state = 'SUCCEEDED' if fulfill else 'PAID_REVIEW'
        changes = dict(state='PAID', paymentStatus='PAID', fulfillmentStatus='FULFILLED' if fulfill else 'REVIEW_REQUIRED',
                       providerTransactionNo=params['vnp_TransactionNo'], paidAt=stamp, completedAt=stamp,
                       providerStatus=status, providerResponse=response,
                       callbackDigest=hashlib.sha256(vnpay_canonical(params).encode()).hexdigest(),
                       reason=None if fulfill else 'PAID_FULFILLMENT_REVIEW_REQUIRED')
        updated = dict(record, status=state, completedAt=stamp)
        # No checking/vault ledger entries: this is a payment to the merchant, never a bank topup.
        history = engine.mobile_history(updated, order['ownerUid'], [])
        if fulfill:
            tx.update(item_ref, dict(sold=sold + q['quantity']))
        tx.update(order_ref, changes)
        tx.update(op_ref, dict(state=state, completedAt=stamp, reason=changes['reason']))
        tx.set(record_ref, updated)
        tx.set(db.collection('clientProfiles').document(order['ownerUid']).collection('history').document(oid), history)
        return '00'
    return commit_transaction(db, commit)


def vnpay_reconcile(db, uid, oid, ip, transport=None):
    """Explicit owner query; transport uncertainty never changes payment state."""
    import httpx, hmac
    from uuid import uuid4
    from firebase_admin import firestore
    from backend.database import commit_transaction
    from backend.services import transaction_service as engine
    settings = vnpay_settings()
    ref = db.collection('orders').document(oid)
    @firestore.transactional
    def claim(tx):
        order = ref.get(transaction=tx).to_dict() or {}
        if order.get('ownerUid') != uid or order.get('paymentMethod') != 'VNPAY':
            raise HTTPException(404, 'ORDER_NOT_FOUND')
        if order['state'] not in {'PENDING_VNPAY', 'PAYMENT_FAILED'}:
            return None
        stamp = engine.now()
        if order.get('nextQueryAt', order['authorizedAt'] + timedelta(minutes=5)) > stamp:
            raise HTTPException(409, 'VNPAY_QUERY_WAIT')
        tx.update(ref, dict(nextQueryAt=stamp + timedelta(minutes=5)))
        return order
    order = commit_transaction(db, claim)
    if order is None:
        return engine.get_operation(db, uid, oid)
    checkout = order['checkout']
    body = dict(vnp_RequestId=uuid4().hex, vnp_Version='2.1.0', vnp_Command='querydr',
                vnp_TmnCode=settings.merchant, vnp_TxnRef=oid, vnp_TransactionDate=checkout['vnp_CreateDate'],
                vnp_CreateDate=vnpay_date(engine.now()), vnp_IpAddr=ip, vnp_OrderInfo=checkout['vnp_OrderInfo'])
    keys = ('vnp_RequestId','vnp_Version','vnp_Command','vnp_TmnCode','vnp_TxnRef','vnp_TransactionDate',
            'vnp_CreateDate','vnp_IpAddr','vnp_OrderInfo')
    body['vnp_SecureHash'] = vnpay_hash('|'.join(body[k] for k in keys), settings.secret)
    try:
        with httpx.Client(timeout=8, trust_env=False, transport=transport, follow_redirects=False) as client:
            response = client.post('https://sandbox.vnpayment.vn/merchant_webapi/api/transaction', json=body)
        if response.status_code != 200 or len(response.content) > 65536:
            raise ValueError()
        result = response.json()
        keys = ('vnp_ResponseId','vnp_Command','vnp_ResponseCode','vnp_Message','vnp_TmnCode','vnp_TxnRef',
                'vnp_Amount','vnp_BankCode','vnp_PayDate','vnp_TransactionNo','vnp_TransactionType',
                'vnp_TransactionStatus','vnp_OrderInfo','vnp_PromotionCode','vnp_PromotionAmount')
        expected = vnpay_hash('|'.join(str(result.get(k, '')) for k in keys), settings.secret)
        if (not hmac.compare_digest(expected, str(result.get('vnp_SecureHash', '')).lower())
                or result.get('vnp_Command') != 'querydr' or result.get('vnp_TmnCode') != settings.merchant
                or result.get('vnp_TxnRef') != oid or result.get('vnp_TransactionType') != '01'
                or not result.get('vnp_ResponseId')):
            raise ValueError()
        # QUERYDR response code describes the query; transaction status describes the payment.
        if result.get('vnp_ResponseCode') == '00' and result.get('vnp_TransactionStatus') == '00':
            if settle_vnpay(db, {k: str(v) for k, v in result.items()}, settings) not in {'00', '02'}:
                raise ValueError()
    except (httpx.HTTPError, ValueError, TypeError, KeyError):
        raise HTTPException(503, 'VNPAY_QUERY_UNCERTAIN') from None
    return engine.get_operation(db, uid, oid)

# Routing retains only short-lived results in memory; origins are never logged or persisted.
import math
import time
import threading
import copy

_walk_lock = threading.Lock()
_walk_cache = {}
_walk_users = {}
_walk_blocked_until = 0.0
_walk_day = (0, 0)


def published_branches(db):
    rows = []
    for doc in db.collection("branches").where("published", "==", True).stream():
        row = doc.to_dict()
        point = row.get("coordinates")
        if (not isinstance(point, list) or len(point) != 2
                or any(type(x) not in (int, float) or not math.isfinite(x) for x in point)
                or not -180 <= point[0] <= 180 or not -90 <= point[1] <= 90
                or not isinstance(row.get("name"), str) or not row["name"]):
            raise HTTPException(503, "BRANCH_CATALOG_INVALID")
        rows.append(dict(id=doc.id, name=row["name"], coordinates=point,
                         entranceVerified=row.get("entranceVerified") is True,
                         source=row.get("source", ""), version=str(row.get("version", ""))))
    rows.sort(key=lambda b: b["id"])
    if not rows or len(rows) > 20:
        # Never silently truncate the published comparison set.
        raise HTTPException(503, "BRANCH_CATALOG_EMPTY_OR_TOO_LARGE")
    return rows


def _snap_metres(a, b):
    # Local tangent-plane displacement validates snapping only, never ranks routes.
    return math.hypot((a[0] - b[0]) * 111320 * math.cos(math.radians(b[1])),
                      (a[1] - b[1]) * 110540)


def normalize_walking(data, origin, branch):
    query = data["metadata"]["query"]
    if (query.get("profile") != "foot-walking" or query.get("preference") != "shortest"
            or query.get("coordinates") != [origin, branch["coordinates"]]):
        raise ValueError("Unproven walking preference or binding")
    features = data["features"]
    if len(features) != 1:
        raise ValueError("Ambiguous route")
    feature = features[0]
    geometry = feature["geometry"]
    coords = geometry["coordinates"]
    if geometry["type"] != "LineString" or not 2 <= len(coords) <= 10000:
        raise ValueError("Invalid route geometry")
    for p in coords:
        if (len(p) < 2 or any(type(x) not in (int, float) or not math.isfinite(x) for x in p[:2])
                or not -180 <= p[0] <= 180 or not -90 <= p[1] <= 90):
            raise ValueError("Invalid coordinate")
    summary = feature["properties"]["summary"]
    distance, duration = summary["distance"], summary["duration"]
    if any(type(x) not in (int, float) or not math.isfinite(x) or x <= 0 for x in (distance, duration)):
        raise ValueError("Invalid summary")
    start_snap, end_snap = _snap_metres(coords[0], origin), _snap_metres(coords[-1], branch["coordinates"])
    if max(start_snap, end_snap) > 20:
        raise ValueError("Snap too far from requested entrance")
    return dict(branchId=branch["id"], name=branch["name"], geometry=geometry,
                distanceMetres=distance, durationSeconds=duration,
                originSnapMetres=round(start_snap, 1), entranceSnapMetres=round(end_snap, 1),
                entranceVerified=branch["entranceVerified"], shortestEvidence=True,
                engine=data["metadata"].get("engine", {}))


def walking_routes(db, uid, origin):
    import httpx
    from backend.config import RoutingSettings
    global _walk_blocked_until, _walk_day
    settings = RoutingSettings.from_env()
    if settings is None:
        raise HTTPException(503, "ROUTING_NOT_CONFIGURED")
    branches = published_branches(db)
    if (len(origin) != 2 or any(type(x) not in (int, float) or not math.isfinite(x) for x in origin)
            or not -180 <= origin[0] <= 180 or not -90 <= origin[1] <= 90):
        raise HTTPException(422, "INVALID_ORIGIN")
    fingerprint = tuple((b["id"], tuple(b["coordinates"]), b["entranceVerified"], b["version"], b["name"]) for b in branches)
    key = (uid, tuple(origin), fingerprint)
    stamp = time.monotonic()
    with _walk_lock:
        for old_uid, (last_call, running) in list(_walk_users.items()):
            if not running and stamp - last_call > 600:
                del _walk_users[old_uid]
        for old in list(_walk_cache):
            if _walk_cache[old][0] <= stamp:
                del _walk_cache[old]
        cached = _walk_cache.get(key)
        if cached:
            result = copy.deepcopy(cached[1]); result["cached"] = True
            return result
        if stamp < _walk_blocked_until:
            raise HTTPException(429, "ROUTING_QUOTA_WAIT", headers={"Retry-After": "60"})
        last, running = _walk_users.get(uid, (-1000, False))
        if running or stamp - last < 60:
            raise HTTPException(429, "ROUTING_REQUEST_WAIT", headers={"Retry-After": "60"})
        day, count = _walk_day
        today = int(time.time() // 86400)
        if day != today: count = 0
        if count + len(branches) > 100:
            raise HTTPException(429, "ROUTING_LOCAL_BUDGET", headers={"Retry-After": "3600"})
        _walk_day = (today, count + len(branches))
        _walk_users[uid] = (stamp, True)
    routes, failures, calls, quota = [], [], 0, {}
    stop_reason = None
    try:
        # One explicit search, one bounded comparison set, no automatic retries/fallback.
        deadline = time.monotonic() + 11
        with httpx.Client(follow_redirects=False) as client:
            for branch in branches:
                if stop_reason or deadline <= time.monotonic():
                    failures.append(dict(branchId=branch["id"], reason=stop_reason or "TIMEOUT"))
                    continue
                try:
                    calls += 1
                    response = client.post(settings.endpoint,
                        headers={"Authorization": settings.key, "User-Agent": "MoneBank/1.0 (server-walking)"},
                        json={"coordinates": [origin, branch["coordinates"]], "preference": "shortest",
                              "instructions": False, "radiuses": [20, 20]},
                        timeout=httpx.Timeout(min(4, max(.1, deadline - time.monotonic()))))
                    quota = {k: response.headers[k] for k in ("x-ratelimit-limit", "x-ratelimit-remaining", "x-ratelimit-reset")
                             if k in response.headers}
                    if response.status_code == 429:
                        stop_reason = "QUOTA"
                        with _walk_lock: _walk_blocked_until = time.monotonic() + 60
                    elif response.status_code in (401, 403):
                        stop_reason = "PROVIDER_AUTH"
                    elif response.status_code != 200:
                        failures.append(dict(branchId=branch["id"], reason="NO_ROUTE" if response.status_code == 404 else "PROVIDER_ERROR"))
                        continue
                    if stop_reason:
                        failures.append(dict(branchId=branch["id"], reason=stop_reason)); continue
                    if len(response.content) > 1_000_000:
                        raise ValueError("Route too large")
                    routes.append(normalize_walking(response.json(), origin, branch))
                    if quota.get("x-ratelimit-remaining") == "0":
                        stop_reason = "QUOTA"
                        try:
                            wait = max(60, min(86400, int(quota.get("x-ratelimit-reset", "0")) - time.time()))
                        except ValueError:
                            wait = 60
                        with _walk_lock: _walk_blocked_until = time.monotonic() + wait
                except httpx.TimeoutException:
                    stop_reason = "TIMEOUT"
                    failures.append(dict(branchId=branch["id"], reason=stop_reason))
                except httpx.RequestError:
                    stop_reason = "NETWORK"
                    failures.append(dict(branchId=branch["id"], reason=stop_reason))
                except (KeyError, ValueError, TypeError, IndexError):
                    failures.append(dict(branchId=branch["id"], reason="SHORTEST_OR_SNAP_UNVERIFIED"))
        routes.sort(key=lambda r: (r["distanceMetres"], r["branchId"]))
        complete = len(routes) == len(branches) and all(b["entranceVerified"] for b in branches)
        result = dict(status="COMPLETE" if complete else "PARTIAL", profile="foot-walking", preference="shortest",
                      origin=origin, publishedCount=len(branches), comparedCount=len(routes), providerCalls=calls,
                      routes=routes, failures=failures, nearestBranchId=routes[0]["branchId"] if complete else None,
                      candidateBranchId=routes[0]["branchId"] if routes else None, cached=False, quota=quota,
                      attribution="© OpenStreetMap contributors | openrouteservice by HeiGIT",
                      limitation="Theo graph của provider; cổng vào/quyền đi qua cần xác minh. Thiếu tuyến không xác định gần nhất toàn tập.")
        with _walk_lock:
            if len(_walk_cache) >= 100: _walk_cache.pop(next(iter(_walk_cache)))
            _walk_cache[key] = (time.monotonic() + (300 if complete else 60), copy.deepcopy(result))
        return result
    finally:
        with _walk_lock:
            _walk_users[uid] = (time.monotonic(), False)
