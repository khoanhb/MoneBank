from fastapi import APIRouter, Depends

from backend.schemas import SessionResponse
from backend.security import principal


router = APIRouter(tags=["users"])


@router.get("/me", response_model=SessionResponse)
def me(user=Depends(principal)):
    return user
