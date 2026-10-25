"""Local-only officer bootstrap for one existing Auth identity; never resets data."""

import argparse

from firebase_admin import auth, delete_app
from google.api_core.exceptions import AlreadyExists

from backend.config import Settings
from backend.database import connect


def bootstrap_officer(settings, project, mode, confirm_project, uid, confirm_uid,
                      expected_email, apply=False):
    if (project != settings.project_id or mode != settings.mode
            or confirm_project != project or not uid or uid != confirm_uid):
        raise ValueError("Explicit mode, project and UID confirmations must match the configured target")
    firebase_app, db = connect(settings)
    try:
        user = auth.get_user(uid, app=firebase_app)
        if user.disabled or not expected_email or user.email != expected_email:
            raise ValueError("Auth identity does not match the enabled, explicitly selected user")
        ref = db.collection("users").document(uid)
        snapshot = ref.get(timeout=5)
        desired = {"role": "OFFICER", "status": "ACTIVE"}
        if snapshot.exists:
            existing = snapshot.to_dict() or {}
            if any(existing.get(key) != value for key, value in desired.items()):
                raise ValueError("Existing profile differs; bootstrap cannot promote, unlock or overwrite it")
            return "ALREADY_PROVISIONED"
        if not apply:
            return "DRY_RUN"
        try:
            ref.create(desired, timeout=5)
        except AlreadyExists:
            raise ValueError("Profile changed concurrently; inspect the target before retrying") from None
        return "CREATED"
    finally:
        db.close()
        delete_app(firebase_app)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    parser.add_argument("--mode", required=True, choices=["cloud", "emulator"])
    parser.add_argument("--confirm-project", required=True)
    parser.add_argument("--uid", required=True)
    parser.add_argument("--confirm-uid", required=True)
    parser.add_argument("--expected-email", required=True)
    parser.add_argument("--apply", action="store_true", help="Create only the selected missing profile")
    args = parser.parse_args()
    try:
        result = bootstrap_officer(Settings.from_env(), **vars(args))
    except (ValueError, auth.UserNotFoundError) as error:
        parser.exit(2, str(error) + "\n")
    print(result)


if __name__ == "__main__":
    main()
