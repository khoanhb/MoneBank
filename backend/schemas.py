from typing import Literal

from pydantic import BaseModel


class HealthResponse(BaseModel):
    status: Literal["ok"]


class SessionResponse(BaseModel):
    uid: str
    role: Literal["CUSTOMER", "OFFICER"]
    status: Literal["ACTIVE"]


class OfficerCheckResponse(BaseModel):
    role: Literal["OFFICER"]
