"""Validate the cloud/emulator boundary before accepting requests."""

from dataclasses import dataclass
import os
from urllib.parse import urlsplit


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
