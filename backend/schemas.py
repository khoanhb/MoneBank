from typing import Literal

from typing import Annotated
from pydantic import BaseModel, ConfigDict, Field, SecretStr, StringConstraints, model_validator
from pydantic import field_validator
from datetime import date, datetime, timezone, timedelta
import re


class WalkingRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    longitude: float = Field(ge=-180, le=180, allow_inf_nan=False)
    latitude: float = Field(ge=-90, le=90, allow_inf_nan=False)


def normalize_phone(value: str) -> str:
    value = value.strip()
    if value.startswith("0"):
        value = "+84" + value[1:]
    if not re.fullmatch(r"\+84[35789][0-9]{8}", value):
        raise ValueError("A Vietnamese mobile number is required")
    return value


class HealthResponse(BaseModel):
    status: Literal["ok"]


class SessionResponse(BaseModel):
    uid: str
    role: Literal["CUSTOMER", "OFFICER"]
    status: Literal["ACTIVE"]
    displayName: str = ""
    phone: str = ""


class OfficerCheckResponse(BaseModel):
    role: Literal["OFFICER"]


Text = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]
Phone = Annotated[str, StringConstraints(pattern=r"^\+?[0-9]{9,15}$")]
Address = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=250)]
RequestId = Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{16,80}$")]
AccountType = Literal["CHECKING", "SAVING", "MORTGAGE"]


class InternalTransfer(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["INTERNAL_TRANSFER"]
    sourceAccountId: Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{1,100}$")]
    targetBank: Literal["MONEBANK"] = "MONEBANK"
    targetAccountNumber: Annotated[str, StringConstraints(pattern=r"^[0-9]{12}$")]
    amountVnd: int = Field(strict=True, gt=0, le=9_000_000_000_000)
    memo: Annotated[str, StringConstraints(strip_whitespace=True, max_length=140)] = ""


class ExternalTransfer(InternalTransfer):
    kind: Literal["EXTERNAL_TRANSFER"]
    targetBank: Literal["DEMOBANK"]


class ConfirmOperation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    otpCode: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]
    proofId: Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{1,100}$")] | None = None
    smartPin: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")] | None = None
    challengeId: Annotated[str, StringConstraints(pattern=r"^[a-f0-9]{32}$")] | None = None

    @model_validator(mode="after")
    def paired_smart_fields(self):
        if (self.smartPin is None) != (self.challengeId is None):
            raise ValueError("Incomplete Smart OTP confirmation")
        return self


class EnrollSmartOtp(BaseModel):
    model_config = ConfigDict(extra="forbid")
    pin: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]
    legacyOtp: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")] | None = None


class ActivateSmartOtp(BaseModel):
    model_config = ConfigDict(extra="forbid")
    enrollmentId: Annotated[str, StringConstraints(pattern=r"^[a-f0-9]{32}$")]
    otpCode: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]


class ReplaceSmartOtp(BaseModel):
    model_config = ConfigDict(extra="forbid")
    pin: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]
    requestId: RequestId


class VerifySmartOtpReplacement(BaseModel):
    model_config = ConfigDict(extra="forbid")
    otpCode: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]
    selfie: Annotated[str, StringConstraints(min_length=1, max_length=2796204)]


EnrollmentVersion = Annotated[str, StringConstraints(pattern=r"^(?:[a-f0-9]{32}|legacy)$")]


class EnrollTotp(BaseModel):
    model_config = ConfigDict(extra="forbid")
    replaceVersion: EnrollmentVersion | None = None


class ActivateTotp(BaseModel):
    model_config = ConfigDict(extra="forbid")
    enrollmentVersion: EnrollmentVersion
    otpCode: Annotated[str, StringConstraints(pattern=r"^[0-9]{6}$")]


KycId = Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{1,128}$")]
KycVersion = Annotated[int, Field(strict=True, ge=0)]
KycImage = Annotated[str, StringConstraints(min_length=1, max_length=2796204)]
KycChallengeId = Annotated[str, StringConstraints(pattern=r"^[a-f0-9]{32}$")]
KycPoseFrame = Annotated[str, StringConstraints(min_length=1, max_length=349528)]


class KycChallengeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: KycVersion


class KycRenewal(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: KycVersion
    requestId: RequestId
    reason: Annotated[str, StringConstraints(strip_whitespace=True, min_length=5, max_length=250)]


class KycSubmission(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: KycVersion
    reference: KycImage
    selfie: KycImage
    challengeId: KycChallengeId | None = None
    poseFrames: Annotated[list[KycPoseFrame], Field(min_length=4, max_length=4)] | None = None


class KycReview(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: KycVersion
    decision: Literal["APPROVED", "REJECTED"]
    reason: Annotated[str, StringConstraints(strip_whitespace=True, min_length=5, max_length=250)]


class KycSelfie(BaseModel):
    model_config = ConfigDict(extra="forbid")
    selfie: KycImage


class ContactPatch(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: int = Field(ge=0, strict=True)
    contactAddress: Address | None = None

    @model_validator(mode="after")
    def nonempty(self):
        fields = self.model_fields_set - {"version", "reason"}
        if not fields or any(getattr(self, key) is None for key in fields):
            raise ValueError("Contact changes must be nonempty and non-null")
        return self


class OfficerContactPatch(ContactPatch):
    reason: Annotated[str, StringConstraints(strip_whitespace=True, min_length=5, max_length=250)]


class OpenAccount(BaseModel):
    model_config = ConfigDict(extra="forbid")
    requestId: RequestId
    type: AccountType


class ProvisionCustomer(OpenAccount):
    email: Annotated[
        str,
        StringConstraints(
            strip_whitespace=True,
            to_lower=True,
            pattern=r"^[^\s@]+@[^\s@]+\.[^\s@]+$",
            max_length=254,
        ),
    ]
    password: SecretStr = Field(exclude=True)
    displayName: Text
    phone: Phone
    contactAddress: Address
    dateOfBirth: str
    identityType: Literal["NATIONAL_ID"]
    identityNumber: Annotated[str, StringConstraints(pattern=r"^[0-9]{12}$")]

    @field_validator("phone")
    @classmethod
    def mobile_number(cls, value):
        return normalize_phone(value)

    @field_validator("dateOfBirth")
    @classmethod
    def birth_date(cls, value):
        parsed = date.fromisoformat(value)
        if (
            parsed.isoformat() != value
            or parsed > datetime.now(timezone(timedelta(hours=7))).date()
        ):
            raise ValueError("Invalid birth date")
        return value

    @model_validator(mode="after")
    def password_length(self):
        if not 12 <= len(self.password.get_secret_value()) <= 128:
            raise ValueError("Temporary password must contain 12–128 characters")
        return self


class PhoneLogin(BaseModel):
    model_config = ConfigDict(extra="forbid")
    phone: str = Field(max_length=16)
    password: SecretStr = Field(min_length=1, max_length=128, exclude=True)

    @field_validator("phone")
    @classmethod
    def mobile_number(cls, value):
        return normalize_phone(value)


class PasswordReset(BaseModel):
    model_config = ConfigDict(extra="forbid")
    phone: str = Field(max_length=16)
    displayName: Text
    identityType: Literal["NATIONAL_ID"]
    identityNumber: Annotated[str, StringConstraints(pattern=r"^[0-9]{12}$")]

    @field_validator("phone")
    @classmethod
    def mobile_number(cls, value):
        return normalize_phone(value)


class ErrorResponse(BaseModel):
    code: str
    requestId: str


class LoginResponse(BaseModel):
    customToken: str


class ResetResponse(BaseModel):
    code: Literal["RESET_INSTRUCTIONS_IF_MATCHED"] = "RESET_INSTRUCTIONS_IF_MATCHED"


class ProfileResponse(BaseModel):
    uid: str
    role: str
    status: str
    displayName: str = ""
    phone: str = ""
    email: str = ""
    contactAddress: str = ""
    dateOfBirth: str = ""
    identityType: str = ""
    identityNumberMasked: str = ""
    version: int = 0
    kycStatus: str = "NOT_SUBMITTED"


class CustomerListResponse(BaseModel):
    customers: list[ProfileResponse]


class ProvisionResponse(BaseModel):
    requestId: str
    desiredUid: str
    accountId: str
    accountNumber: str | None = None
    state: str
    errorCode: str | None = None


class AccountResponse(BaseModel):
    id: str
    ownerUid: str
    accountNumber: str
    type: AccountType
    status: str
    currency: Literal["VND"]
    balanceVnd: int
    reservedVnd: int
    availableVnd: int | None
    product: dict | None


class AccountListResponse(BaseModel):
    accounts: list[AccountResponse]


class BirthdayResponse(BaseModel):
    eventId: str
    message: str


AccountId = Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{1,100}$")]
Money = Annotated[int, Field(strict=True, gt=0, le=9_000_000_000_000)]
Bps = Annotated[int, Field(strict=True, ge=0, le=10000)]


class CashOperation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["CASH_DEPOSIT", "CASH_WITHDRAW"]
    sourceAccountId: AccountId
    amountVnd: Money
    memo: Annotated[str, StringConstraints(strip_whitespace=True, max_length=140)] = ""


class SavingsOpen(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["SAVINGS_OPEN"]
    sourceAccountId: AccountId
    targetAccountId: AccountId
    amountVnd: Money
    termMonths: Literal[3, 6, 12]
    memo: Annotated[str, StringConstraints(strip_whitespace=True, max_length=140)] = ""


class SavingsClose(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["SAVINGS_CLOSE"]
    sourceAccountId: AccountId
    targetAccountId: AccountId
    memo: Annotated[str, StringConstraints(strip_whitespace=True, max_length=140)] = ""


class SavingsPolicy(BaseModel):
    model_config = ConfigDict(extra="forbid")
    requestId: RequestId
    expectedVersion: Annotated[int, Field(strict=True, ge=0)]
    effectiveOn: date
    rate3Bps: Bps
    rate6Bps: Bps
    rate12Bps: Bps
    earlyRateBps: Bps

    @model_validator(mode="after")
    def early_rate(self):
        if self.earlyRateBps > min(self.rate3Bps, self.rate6Bps, self.rate12Bps):
            raise ValueError("Early rate cannot exceed term rates")
        return self


class BillPayment(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["BILL_PAYMENT"]
    sourceAccountId: AccountId
    billId: AccountId
    paymentMethod: Literal["INTERNAL"] = "INTERNAL"


class PhoneTopup(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["PHONE_TOPUP"]
    sourceAccountId: AccountId
    catalogId: AccountId
    phone: str = Field(max_length=16)
    paymentMethod: Literal["INTERNAL"] = "INTERNAL"

    @field_validator("phone")
    @classmethod
    def mobile(cls, value):
        return normalize_phone(value)


class MoviePurchase(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["MOVIE_PURCHASE"]
    sourceAccountId: AccountId
    catalogId: AccountId
    quantity: Annotated[int, Field(strict=True, ge=1, le=10)]
    paymentMethod: Literal["INTERNAL", "VNPAY"] = "INTERNAL"
