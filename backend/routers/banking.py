import base64
from typing import Literal

from pydantic import ValidationError
from starlette.concurrency import run_in_threadpool

from fastapi import APIRouter, Depends, Request, Header, Query, HTTPException
from typing import Annotated
from backend.schemas import InternalTransfer, ExternalTransfer, RequestId, ActivateTotp, ConfirmOperation, EnrollTotp
from backend.schemas import ActivateSmartOtp, EnrollSmartOtp, ReplaceSmartOtp, VerifySmartOtpReplacement
from backend.schemas import AccountResponse, AccountListResponse, ErrorResponse
from backend.schemas import CashOperation, SavingsOpen, SavingsClose, SavingsPolicy
from backend.schemas import BillPayment, PhoneTopup, MoviePurchase
from pydantic import Field
from backend.services import account_service as products
from backend.schemas import KycChallengeRequest, KycId, KycReview, KycSelfie, KycSubmission, KycRenewal
from backend import security
from backend.services import kyc_service as kyc
from backend.services import transaction_service as operations
from backend.security import officer, principal
from backend.services.account_service import get_account, list_accounts

router = APIRouter(
    prefix="/api/v1/accounts",
    tags=["accounts"],
    responses={s: {"model": ErrorResponse} for s in (401, 403, 404, 409, 422, 503)},
)
money = APIRouter(prefix="/api/v1", tags=["operations"])


@money.get("/vnpay/ipn")
def vnpay_ipn(request: Request):
    from backend.services import integration_service as integrations
    pairs = list(request.query_params.multi_items())
    if len(pairs) > 32 or len({k for k, _ in pairs}) != len(pairs) or len(request.url.query) > 8192:
        code = "99"
    else:
        try:
            code = integrations.vnpay_ipn(request.app.state.db, dict(pairs))
        except Exception:
            # No callback/query/credential logging; VNPay must retry if commit is uncertain.
            code = "99"
    messages = {"00": "Confirm Success", "01": "Order not found", "02": "Order already confirmed",
                "04": "Invalid amount or currency", "97": "Invalid signature or merchant", "99": "Retry required"}
    return {"RspCode": code, "Message": messages[code]}


@money.get("/vnpay/return")
def vnpay_return():
    from fastapi.responses import HTMLResponse
    # No browser parameters are reflected or used to update state.
    return HTMLResponse('<!doctype html><html lang="vi"><meta charset="utf-8"><title>MoneBank</title>'
                        '<p>Quay lại MoneBank để tra trạng thái đã được máy chủ xác minh.</p>'
                        '<p>Đóng trình duyệt không hủy thanh toán.</p>'
                        '<a href="monebank://vnpay/return">Quay lại MoneBank</a></html>',
                        headers={"Content-Security-Policy": "default-src 'none'; base-uri 'none'; frame-ancestors 'none'",
                                 "Referrer-Policy": "no-referrer"})


@money.post("/orders/{order_id}/checkout")
def vnpay_checkout(order_id: str, request: Request, user=Depends(principal)):
    from backend.services import integration_service as integrations
    require_customer(user)
    throttle(request, user, "draft")
    return integrations.vnpay_checkout(request.app.state.db, user["uid"], order_id,
                                       request.client.host if request.client else "127.0.0.1")


@money.post("/orders/{order_id}/reconcile")
def vnpay_reconcile(order_id: str, request: Request, user=Depends(principal)):
    from backend.services import integration_service as integrations
    require_customer(user)
    throttle(request, user, "draft")
    return integrations.vnpay_reconcile(request.app.state.db, user["uid"], order_id,
                                        request.client.host if request.client else "127.0.0.1")


@money.post("/operations")
def create_operation(
    body: Annotated[InternalTransfer | ExternalTransfer | CashOperation | SavingsOpen | SavingsClose | BillPayment | PhoneTopup | MoviePurchase, Field(discriminator="kind")],
    request: Request,
    idempotency_key: Annotated[RequestId, Header()],
    user=Depends(principal),
):
    throttle(request, user, "draft")
    return operations.draft(request.app.state.db, user["uid"], idempotency_key, body)


@money.get("/operations/{operation_id}")
def operation(operation_id: str, request: Request, user=Depends(principal)):
    return operations.get_operation(request.app.state.db, user["uid"], operation_id)


def throttle(request, user, action):
    security.rate_limit(
        request.app.state.db,
        user["uid"],
        request.client.host if request.client else "unknown",
        action,
    )


@money.get("/security/smart-otp")
def smart_otp_status(request: Request, user=Depends(principal)):
    require_customer(user)
    return security.smart_status(request.app.state.db, user["uid"])


@money.post("/security/smart-otp/enroll")
def enroll_smart_otp(body: EnrollSmartOtp, request: Request, user=Depends(principal)):
    throttle(request, user, "smart-otp-enroll")
    return security.enroll_smart_otp(request.app.state.db, user, body.pin, body.legacyOtp)


@money.post("/security/smart-otp/activate")
def activate_smart_otp(body: ActivateSmartOtp, request: Request, user=Depends(principal)):
    throttle(request, user, "smart-otp-activate")
    return security.activate_smart_otp(request.app.state.db, user, body.enrollmentId, body.otpCode)


@money.post("/security/smart-otp/replace")
def replace_smart_otp(body: ReplaceSmartOtp, request: Request, user=Depends(principal)):
    throttle(request, user, "smart-otp-replace")
    return security.start_smart_replacement(request.app.state.db, user, body.pin, body.requestId)


@money.post("/security/smart-otp/replace/{replacement_id}/verify")
async def verify_smart_replacement(replacement_id: KycId, request: Request, user=Depends(principal)):
    await run_in_threadpool(throttle, request, user, "smart-otp-replace-proof")
    body = await image_payload(request, VerifySmartOtpReplacement, kyc.MAX_BODY)
    return await run_in_threadpool(security.finish_smart_replacement,
                                  request.app.state.db, user, replacement_id, body)


@money.get("/security/totp")
def totp_status(request: Request, user=Depends(principal)):
    if user["role"] != "CUSTOMER":
        raise HTTPException(403, "CUSTOMER_REQUIRED")
    return security.factor_status(request.app.state.db, user["uid"])


@money.post("/security/totp/enroll")
def totp_enroll(request: Request, body: EnrollTotp | None = None, user=Depends(principal)):
    if security.smart_otp_required(user["uid"]):
        raise HTTPException(403, "SMART_OTP_REQUIRED")
    throttle(request, user, "enroll")
    return security.enroll_totp(request.app.state.db, user, body.replaceVersion if body else None)


@money.post("/security/totp/activate")
def totp_activate(body: ActivateTotp, request: Request, user=Depends(principal)):
    if security.smart_otp_required(user["uid"]):
        raise HTTPException(403, "SMART_OTP_REQUIRED")
    throttle(request, user, "otp")
    return security.activate_totp(request.app.state.db, user, body.otpCode, body.enrollmentVersion)


def require_customer(user):
    if user["role"] != "CUSTOMER":
        raise HTTPException(403, "CUSTOMER_REQUIRED")


async def image_payload(request, schema, maximum):
    if request.headers.get("content-type", "").split(";")[0].strip() != "application/json":
        raise HTTPException(415, "KYC_IMAGE_TYPE")
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > maximum:
            raise HTTPException(413, "KYC_IMAGE_SIZE")
        body.extend(chunk)
    try:
        return schema.model_validate_json(body)
    except ValidationError:
        raise HTTPException(422, "INVALID_REQUEST") from None


@money.get("/kyc")
def kyc_status(request: Request, user=Depends(principal)):
    require_customer(user)
    return kyc.status(request.app.state.db, user["uid"])


@money.post("/kyc/liveness/challenges")
def kyc_challenge(body: KycChallengeRequest, request: Request, user=Depends(principal)):
    require_customer(user)
    throttle(request, user, "kyc-challenge")
    return kyc.start_challenge(request.app.state.db, user["uid"], user["uid"], body.version)


@money.post("/kyc/renew")
def kyc_renew(body: KycRenewal, request: Request, user=Depends(principal)):
    security.require_recent(user)
    throttle(request, user, "kyc-renew")
    return kyc.renew(request.app.state.db, user["uid"], body)


@money.post(
    "/kyc",
    openapi_extra={
        "requestBody": {
            "required": True,
            "content": {"application/json": {"schema": KycSubmission.model_json_schema()}},
        }
    },
)
async def kyc_submit(request: Request, user=Depends(principal)):
    require_customer(user)
    await run_in_threadpool(throttle, request, user, "kyc-submit")
    body = await image_payload(request, KycSubmission, kyc.submission_limit())
    return await run_in_threadpool(kyc.submit, request.app.state.db, user["uid"], user["uid"], body)


@money.get("/officer/kyc")
def kyc_queue(request: Request, user=Depends(officer)):
    return {"cases": kyc.queue(request.app.state.db)}


@money.get("/officer/kyc/customers/{uid}")
def assisted_status(uid: KycId, request: Request, user=Depends(officer)):
    return kyc.status(request.app.state.db, uid)


@money.post("/officer/kyc/customers/{uid}/liveness/challenges")
def assisted_challenge(uid: KycId, body: KycChallengeRequest, request: Request, user=Depends(officer)):
    throttle(request, user, "kyc-challenge")
    return kyc.start_challenge(request.app.state.db, user["uid"], uid, body.version)


@money.post(
    "/officer/kyc/customers/{uid}",
    openapi_extra={
        "requestBody": {
            "required": True,
            "content": {"application/json": {"schema": KycSubmission.model_json_schema()}},
        }
    },
)
async def assisted_submit(uid: KycId, request: Request, user=Depends(officer)):
    await run_in_threadpool(throttle, request, user, "kyc-submit")
    body = await image_payload(request, KycSubmission, kyc.submission_limit())
    return await run_in_threadpool(kyc.submit, request.app.state.db, user["uid"], uid, body)


@money.get("/kyc/cases/{case_id}")
def kyc_case(case_id: KycId, request: Request, user=Depends(principal)):
    return kyc.case_for(request.app.state.db, case_id, user["uid"], user["role"] == "OFFICER")


@money.get("/kyc/cases/{case_id}/images/{kind}")
def kyc_image(
    case_id: KycId, kind: Literal["reference", "selfie"], request: Request, user=Depends(principal)
):
    kyc.case_for(request.app.state.db, case_id, user["uid"], user["role"] == "OFFICER")
    return {"image": base64.b64encode(kyc.read_evidence(case_id, kind)).decode("ascii")}


@money.post("/officer/kyc/{case_id}/review")
def kyc_review(case_id: KycId, body: KycReview, request: Request, user=Depends(officer)):
    return kyc.review(request.app.state.db, user["uid"], case_id, body)


@money.post(
    "/operations/{operation_id}/biometric-proof",
    openapi_extra={
        "requestBody": {
            "required": True,
            "content": {"application/json": {"schema": KycSelfie.model_json_schema()}},
        }
    },
)
async def biometric_proof(operation_id: KycId, request: Request, user=Depends(principal)):
    require_customer(user)
    await run_in_threadpool(throttle, request, user, "kyc-proof")
    body = await image_payload(request, KycSelfie, (kyc.MAX_BODY // 2))
    return await run_in_threadpool(
        kyc.issue_proof, request.app.state.db, user["uid"], operation_id, body
    )


@money.post("/operations/{operation_id}/smart-otp/challenge")
def issue_smart_otp(operation_id: KycId, request: Request, user=Depends(principal)):
    require_customer(user)
    throttle(request, user, "smart-otp-challenge")
    return operations.smart_otp_challenge(request.app.state.db, user["uid"], operation_id)


@money.post("/operations/{operation_id}/confirm")
def confirm_operation(
    operation_id: str, body: ConfirmOperation, request: Request, user=Depends(principal)
):
    throttle(request, user, "otp")
    return operations.confirm(
        request.app.state.db,
        user["uid"],
        operation_id,
        body.otpCode,
        body.proofId,
            smart_pin=body.smartPin,
            challenge_id=body.challengeId,
    )


@money.get("/recipients")
def lookup(
    request: Request,
    accountNumber: Annotated[str, Query(pattern=r"^[0-9]{12}$")],
    bank: Annotated[str, Query(pattern=r"^(MONEBANK|DEMOBANK)$")] = "MONEBANK",
    user=Depends(principal),
):
    throttle(request, user, "lookup")
    if bank == "DEMOBANK":
        require_customer(user)
        from backend.services.integration_service import external_lookup
        return external_lookup(accountNumber)
    return operations.recipient(request.app.state.db, accountNumber)


@money.get("/transactions")
def transactions(
    request: Request,
    month: str,
    cursor: Annotated[str | None, Query(pattern=r"^[a-zA-Z0-9_-]{1,100}$")] = None,
    limit: Annotated[int, Query(ge=1, le=50)] = 20,
    user=Depends(principal),
):
    return operations.history(request.app.state.db, user["uid"], month, cursor, limit)


@money.get("/transactions/{transaction_id}")
def transaction(transaction_id: str, request: Request, user=Depends(principal)):
    return operations.transaction_detail(request.app.state.db, user["uid"], transaction_id)


@router.get(
    "",
    response_model=AccountListResponse,
    summary="Danh sách tài khoản của chính chủ phiên",
)
def accounts(request: Request, user=Depends(principal)):
    return {"accounts": list_accounts(request.app.state.db, user["uid"])}


@router.get(
    "/{account_id}",
    response_model=AccountResponse,
    summary="Chi tiết tài khoản; tài khoản người khác trả 404",
)
def detail(account_id: str, request: Request, user=Depends(principal)):
    return get_account(request.app.state.db, user["uid"], account_id)


@money.post("/officer/policies/savings")
def publish_policy(body: SavingsPolicy, request: Request, user=Depends(officer)):
    throttle(request, user, "policy")
    return products.publish_savings_policy(request.app.state.db, user["uid"], body)
