from fastapi import APIRouter, Depends, Request
from backend.security import principal
from backend.schemas import WalkingRequest
from backend.services import integration_service

router = APIRouter(prefix="/api/v1/integrations", tags=["walking"])


@router.post("/walking")
def walking(body: WalkingRequest, request: Request, user=Depends(principal)):
    return integration_service.walking_routes(request.app.state.db, user["uid"],
                                              [body.longitude, body.latitude])
