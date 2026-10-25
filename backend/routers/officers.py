from fastapi import APIRouter, Depends

from backend.schemas import OfficerCheckResponse
from backend.security import officer


router = APIRouter(prefix="/officer", tags=["officers"])


@router.get("/check", response_model=OfficerCheckResponse)
def officer_check(user=Depends(officer)):
    """Read-only access probe; no customer data or financial operations."""
    return {"role": user["role"]}
