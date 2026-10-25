from firebase_admin import credentials, firestore, initialize_app
from google.auth.credentials import AnonymousCredentials

from backend.config import Settings


class _EmulatorCredential(credentials.Base):
    def get_credential(self):
        return AnonymousCredentials()


def connect(settings: Settings):
    credential = (_EmulatorCredential() if settings.mode == "emulator"
                  else credentials.ApplicationDefault())
    firebase_app = initialize_app(credential, {"projectId": settings.project_id}, name="monebank")
    try:
        return firebase_app, firestore.client(app=firebase_app)
    except Exception:
        from firebase_admin import delete_app
        delete_app(firebase_app)
        raise
