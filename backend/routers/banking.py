from fastapi import APIRouter, Depends, Request, Header, Query
from typing import Annotated
from backend.schemas import InternalTransfer, RequestId, ActivateTotp, ConfirmOperation
from backend.schemas import AccountResponse, AccountListResponse, ErrorResponse
from backend import security
from backend.services import transaction_service as operations
from backend.security import principal
from backend.services.account_service import get_account, list_accounts

router = APIRouter(
    prefix="/api/v1/accounts",
    tags=["accounts"],
    responses={s: {"model": ErrorResponse} for s in (401, 403, 404, 409, 422, 503)},
)
money = APIRouter(prefix="/api/v1", tags=["operations"])


@money.post("/operations")
def create_operation(
    body: InternalTransfer,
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


@money.get("/security/totp")
def totp_status(request: Request, user=Depends(principal)):
    return security.factor_status(request.app.state.db, user["uid"])


@money.post("/security/totp/enroll")
def totp_enroll(request: Request, user=Depends(principal)):
    throttle(request, user, "enroll")
    return security.enroll_totp(request.app.state.db, user)


@money.post("/security/totp/activate")
def totp_activate(body: ActivateTotp, request: Request, user=Depends(principal)):
    throttle(request, user, "otp")
    return security.activate_totp(request.app.state.db, user, body.otpCode)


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
    )


@money.get("/recipients")
def lookup(
    request: Request,
    accountNumber: Annotated[str, Query(pattern=r"^[0-9]{12}$")],
    bank: Annotated[str, Query(pattern=r"^MONEBANK$")] = "MONEBANK",
    user=Depends(principal),
):
    throttle(request, user, "lookup")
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
