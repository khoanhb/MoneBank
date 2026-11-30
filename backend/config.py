"""Validate the cloud/emulator boundary before accepting requests."""

from dataclasses import dataclass, field
import os
from urllib.parse import urlsplit


def kyc_liveness_required():
    return (os.environ.get("MONEBANK_MODE") in {"emulator", "cloud"}
            and os.environ.get("KYC_LIVENESS_REQUIRED") == "true")


@dataclass(frozen=True)
class RoutingSettings:
    key: str = field(repr=False)
    endpoint: str = "https://api.heigit.org/openrouteservice/v2/directions/foot-walking/geojson"

    @classmethod
    def from_env(cls):
        key = os.environ.get("HEIGIT_API_KEY", "").strip()
        endpoint = os.environ.get("HEIGIT_DIRECTIONS_URL", cls.endpoint)
        if not key:
            return None
        if endpoint != cls.endpoint:
            raise RuntimeError("Unsupported routing endpoint; verify provider documentation")
        return cls(key, endpoint)


@dataclass(frozen=True)
class DemoBankSettings:
    base_url: str
    secret: str = field(repr=False)

    @classmethod
    def from_env(cls):
        url = os.environ.get("DEMOBANK_BASE_URL", "").rstrip("/")
        secret = os.environ.get("DEMOBANK_HMAC_SECRET", "")
        if not url and not secret:
            return None
        parsed = urlsplit(url)
        if (len(secret) < 32 or not parsed.hostname or parsed.username or parsed.password
                or parsed.path or parsed.query or parsed.fragment
                or not (parsed.scheme == "https" or
                        (parsed.scheme == "http" and parsed.hostname in {"127.0.0.1", "localhost", "::1"}))):
            raise RuntimeError("Valid DemoBank endpoint and server HMAC configuration required")
        return cls(url, secret)


@dataclass(frozen=True)
class VNPaySettings:
    merchant: str
    secret: str = field(repr=False)
    return_url: str
    payment_url: str = "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html"

    @classmethod
    def from_env(cls):
        merchant = os.environ.get("VNPAY_TMN_CODE", "")
        secret = os.environ.get("VNPAY_HASH_SECRET", "")
        url = os.environ.get("VNPAY_RETURN_URL", "")
        if not merchant and not secret and not url:
            return None
        parsed = urlsplit(url)
        payment = os.environ.get("VNPAY_PAYMENT_URL", cls.payment_url)
        if (not merchant.isalnum() or len(merchant) != 8 or len(secret) < 16
                or parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
                or parsed.path != "/api/v1/vnpay/return" or parsed.query or parsed.fragment
                or payment != cls.payment_url):
            raise RuntimeError("Valid VNPay sandbox merchant and HTTPS return configuration required")
        return cls(merchant, secret, url, payment)


@dataclass(frozen=True)
class Settings:
    project_id: str
    mode: str

    @classmethod
    def from_env(cls):
        project = os.environ.get("FIREBASE_PROJECT_ID", "").strip()
        mode = os.environ.get("MONEBANK_MODE", "cloud")
        if not project or mode not in {"cloud", "emulator"}:
            raise RuntimeError("Set FIREBASE_PROJECT_ID and a valid MONEBANK_MODE")
        hosts = [
            os.environ.get(key, "")
            for key in ("FIREBASE_AUTH_EMULATOR_HOST", "FIRESTORE_EMULATOR_HOST")
        ]
        if mode == "cloud" and (any(hosts) or project.startswith("demo-")):
            raise RuntimeError("Cloud mode cannot use emulator settings")
        if mode == "emulator":
            if not project.startswith("demo-") or not all(hosts):
                raise RuntimeError("Emulator mode requires a demo- project and both emulator hosts")
            for host in hosts:
                parsed = urlsplit("//" + host)
                if (
                    parsed.hostname not in {"127.0.0.1", "localhost", "::1"}
                    or not parsed.port
                    or parsed.path
                ):
                    raise RuntimeError("Emulators must use loopback host:port without a scheme")
        return cls(project, mode)
