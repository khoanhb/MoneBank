from firebase_admin import credentials, firestore, initialize_app
from google.auth.credentials import AnonymousCredentials

from backend.config import Settings
from fastapi import HTTPException
from google.api_core.exceptions import Aborted


def commit_transaction(db, callback):
    """Firestore wraps exhausted contention retries in ValueError, not Aborted."""
    try:
        return callback(db.transaction())
    except ValueError as error:
        if isinstance(error.__cause__, Aborted):
            raise HTTPException(503, "TRANSACTION_BUSY_RETRY_SAME_REQUEST") from None
        raise


class _EmulatorCredential(credentials.Base):
    def get_credential(self):
        return AnonymousCredentials()


def connect(settings: Settings):
    credential = (
        _EmulatorCredential() if settings.mode == "emulator" else credentials.ApplicationDefault()
    )
    firebase_app = initialize_app(credential, {"projectId": settings.project_id}, name="monebank")
    try:
        return firebase_app, firestore.client(app=firebase_app)
    except Exception:
        from firebase_admin import delete_app

        delete_app(firebase_app)
        raise
