import os

from fastapi.testclient import TestClient
from firebase_admin import auth
import httpx
import pytest

from backend.main import app


@pytest.fixture(scope="module")
def emulator():
    if os.environ.get("MONEBANK_MODE") != "emulator":
        pytest.skip("Requires explicit isolated Firebase emulators")
    assert os.environ.get("FIREBASE_PROJECT_ID") == "demo-monebank-test"
    with TestClient(app) as client:
        yield client, app.state.firebase_app, app.state.db


@pytest.fixture(scope="module")
def identities(emulator):
    _, firebase_app, db = emulator
    tokens = {}
    cases = {
        "customer": ("CUSTOMER", "ACTIVE"),
        "officer": ("OFFICER", "ACTIVE"),
        "locked": ("CUSTOMER", "LOCKED"),
        "invalid-role": ("ADMIN", "ACTIVE"),
        "missing-role": (None, "ACTIVE"),
        "missing-profile": None,
        "disabled": ("CUSTOMER", "ACTIVE"),
        "space-password": ("CUSTOMER", "ACTIVE"),
    }
    for label, profile in cases.items():
        uid = "test-" + label
        password = "  emulator-space-password!  " if label == "space-password" else "emulator-only-fixture-123!"
        try:
            auth.get_user(uid, app=firebase_app)
        except auth.UserNotFoundError:
            auth.create_user(uid=uid, email=label + "@test.invalid",
                             password=password, app=firebase_app)
        auth.update_user(uid, disabled=False, app=firebase_app)
        if profile:
            db.collection("users").document(uid).set({"status": profile[1], "role": profile[0]})
        if label == "customer":
            # Even an OFFICER claim is ignored: the authoritative role is in Firestore.
            auth.set_custom_user_claims(uid, {"role": "OFFICER"}, app=firebase_app)
        response = httpx.post(
            "http://" + os.environ["FIREBASE_AUTH_EMULATOR_HOST"]
            + "/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=emulator-only-key",
            json={"email": label + "@test.invalid", "password": password, "returnSecureToken": True},
            timeout=15,
        )
        response.raise_for_status()
        tokens[label] = response.json()["idToken"]
    auth.update_user("test-disabled", disabled=True, app=firebase_app)
    return tokens
