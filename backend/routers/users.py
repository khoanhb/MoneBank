from fastapi import APIRouter, Depends, Request, HTTPException

from backend.schemas import (
    SessionResponse,
    ContactPatch,
    PhoneLogin,
    PasswordReset,
    ErrorResponse,
    LoginResponse,
    ResetResponse,
    ProfileResponse,
    BirthdayResponse,
)
from backend.security import principal, login_phone, reset_phone_password
from backend.services import customer_service

router = APIRouter(tags=["users"])
ERRORS = {status: {"model": ErrorResponse} for status in (401, 403, 404, 409, 422, 429, 503)}


@router.post(
    "/api/v1/auth/login",
    response_model=LoginResponse,
    responses=ERRORS,
    summary="Đăng nhập bằng số điện thoại và mật khẩu",
)
def login(payload: PhoneLogin, request: Request):
    return login_phone(request, payload)


@router.post(
    "/api/v1/auth/password-reset",
    response_model=ResetResponse,
    responses=ERRORS,
    summary="Yêu cầu hướng dẫn khôi phục qua email đã đăng ký",
)
def password_reset(payload: PasswordReset, request: Request):
    return reset_phone_password(request, payload)


@router.get("/me", response_model=SessionResponse, responses=ERRORS)
def me(user=Depends(principal)):
    return user


@router.get(
    "/api/v1/me",
    response_model=ProfileResponse,
    responses=ERRORS,
    summary="Hồ sơ của phiên hiện tại, số giấy tờ được che",
)
def profile(request: Request, user=Depends(principal)):
    return customer_service.get_profile(request.app.state.db, user["uid"])


@router.patch(
    "/api/v1/me",
    response_model=ProfileResponse,
    responses=ERRORS,
    summary="Khách hàng cập nhật địa chỉ liên hệ với version",
)
def update_profile(payload: ContactPatch, request: Request, user=Depends(principal)):
    if user["role"] != "CUSTOMER":
        raise HTTPException(403, "CUSTOMER_REQUIRED")
    return customer_service.patch_profile(request.app.state.db, user["uid"], user["uid"], payload)


@router.post(
    "/api/v1/me/birthday-greeting",
    response_model=BirthdayResponse,
    responses=ERRORS,
    summary="Lời chúc sinh nhật trong app",
)
def birthday(request: Request, user=Depends(principal)):
    return customer_service.birthday_greeting(request.app.state.db, user["uid"])
