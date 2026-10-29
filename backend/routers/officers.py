from fastapi import APIRouter, Depends, Request, Query

from backend.schemas import OfficerCheckResponse
from backend.security import officer
from backend.schemas import ProvisionCustomer, OfficerContactPatch, OpenAccount
from backend.schemas import ErrorResponse, CustomerListResponse, ProfileResponse, ProvisionResponse
from backend.services import customer_service, account_service

router = APIRouter(prefix="/officer", tags=["officers"])


@router.get("/check", response_model=OfficerCheckResponse)
def officer_check(user=Depends(officer)):
    """Read-only access probe; no customer data or financial operations."""
    return {"role": user["role"]}


business = APIRouter(
    prefix="/api/v1/officer",
    tags=["customers"],
    responses={s: {"model": ErrorResponse} for s in (401, 403, 404, 409, 422, 429, 503)},
)


@business.get(
    "/customers",
    response_model=CustomerListResponse,
    summary="Nhân viên tìm khách hàng theo email hoặc SĐT chính xác",
)
def search(
    request: Request, query: str = Query(min_length=5, max_length=254), user=Depends(officer)
):
    return {
        "customers": customer_service.search_customers(
            request.app.state.db,
            request.app.state.firebase_app,
            query,
        )
    }


@business.post(
    "/customers",
    response_model=ProvisionResponse,
    response_model_exclude_unset=True,
    summary="Tạo khách hàng và tài khoản nền bằng requestId có thể tiếp tục",
)
def create(payload: ProvisionCustomer, request: Request, user=Depends(officer)):
    return customer_service.provision(
        request.app.state.db,
        request.app.state.firebase_app,
        user["uid"],
        payload,
    )


@business.get(
    "/provisioning/{request_id}",
    response_model=ProvisionResponse,
    summary="Tra trạng thái yêu cầu của chính nhân viên đang đăng nhập",
)
def status(request_id: str, request: Request, user=Depends(officer)):
    return customer_service.get_request(request.app.state.db, user["uid"], request_id)


@business.patch(
    "/customers/{uid}",
    response_model=ProfileResponse,
    summary="Nhân viên cập nhật địa chỉ liên hệ với version và lý do",
)
def update(uid: str, payload: OfficerContactPatch, request: Request, user=Depends(officer)):
    return customer_service.patch_profile(
        request.app.state.db,
        user["uid"],
        uid,
        payload,
        officer=True,
    )


@business.post(
    "/customers/{uid}/accounts",
    response_model=ProvisionResponse,
    response_model_exclude_unset=True,
    summary="Mở thêm tài khoản số dư 0 cho khách hàng đang hoạt động",
)
def open_account(uid: str, payload: OpenAccount, request: Request, user=Depends(officer)):
    return account_service.open_account(request.app.state.db, user["uid"], uid, payload)
