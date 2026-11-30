"""Local officer bootstrap and controlled emulator opening ledger; never resets data."""

import argparse
import json

from firebase_admin import auth, delete_app
from google.api_core.exceptions import AlreadyExists
from firebase_admin import firestore
from backend.services.account_service import now

from backend.config import Settings
from backend.database import connect, commit_transaction
from backend.services.customer_service import client_profile


def demo_external_clearing(db, settings):
    from backend.services.transaction_service import EXTERNAL_VAULT
    if settings.mode != "emulator" or settings.project_id != "demo-monebank-test":
        raise ValueError("External simulation fixture requires the isolated emulator")
    try:
        db.collection("accounts").document(EXTERNAL_VAULT).create(dict(ownerUid="__bank__", type="SYSTEM",
              purpose="EXTERNAL", status="ACTIVE", currency="VND", balanceVnd=0, reservedVnd=0, simulation=True))
    except AlreadyExists:
        pass


def demo_services(db, settings, uid, prefix, starts_at):
    """Create-only isolated service fixtures; existing bills and stock are never reset."""
    from pathlib import Path
    from backend.services.integration_service import SERVICE_VAULT
    if settings.mode != "emulator" or settings.project_id != "demo-monebank-test":
        raise ValueError("Services fixtures require the isolated emulator project")
    if not prefix or "/" in prefix or not db.collection("users").document(uid).get().exists:
        raise ValueError("Existing isolated owner and safe prefix required")
    data = json.loads((Path(__file__).parent / "fixtures/data.json").read_text(encoding="utf-8"))
    docs = [(db.collection("accounts").document(SERVICE_VAULT), dict(ownerUid="__bank__", type="SYSTEM",
             status="ACTIVE", purpose="SERVICES", currency="VND", balanceVnd=0, reservedVnd=0))]
    for collection in ("bills", "catalog"):
        for raw in data[collection]:
            row = dict(raw)
            item_id = prefix + "-" + row.pop("id")
            if collection == "bills":
                row["ownerUid"] = uid
            if row.get("type") == "MOVIE":
                row["startsAt"] = starts_at
            docs.append((db.collection(collection).document(item_id), row))
    @firestore.transactional
    def commit(tx):
        missing = [(ref, row) for ref, row in docs if not ref.get(transaction=tx).exists]
        for ref, row in missing:
            tx.create(ref, row)
    commit_transaction(db, commit)


def migrate_client_profile(
    settings,
    project,
    mode,
    confirm_project,
    uid,
    confirm_uid,
    expected_email,
    apply=False,
):
    """Project one selected existing identity. No Auth, source-profile or money writes."""
    if (
        project != settings.project_id
        or mode != settings.mode
        or project != confirm_project
        or not uid
        or "/" in uid
        or uid != confirm_uid
    ):
        raise ValueError("Explicit mode, project and UID confirmations must match")
    firebase_app, db = connect(settings)
    try:
        identity = auth.get_user(uid, app=firebase_app)
        if not expected_email or identity.email != expected_email:
            raise ValueError("Selected Auth identity does not match expected email")
        source = db.collection("users").document(uid)
        view = db.collection("clientProfiles").document(uid)

        @firestore.transactional
        def commit(tx):
            original = source.get(transaction=tx)
            previous = view.get(transaction=tx)
            if not original.exists:
                raise ValueError("Existing authoritative profile required")
            desired = client_profile(uid, original.to_dict())
            old = previous.to_dict() or {}
            changed = sorted(
                key for key in set(old) | set(desired) if old.get(key) != desired.get(key)
            )
            if apply and changed:
                tx.set(view, desired)
            return dict(
                project=project,
                mode=mode,
                selectedCount=1,
                changedCount=int(bool(changed)),
                changedFields=changed,
                role=desired["role"],
                status=desired["status"],
                authDisabled=identity.disabled,
                sourceChanged=False,
                result=(
                    "APPLIED" if apply and changed else "UNCHANGED" if not changed else "DRY_RUN"
                ),
            )

        return commit_transaction(db, commit)
    finally:
        db.close()
        delete_app(firebase_app)


def migrate_login_profile(
    settings,
    project,
    mode,
    confirm_project,
    uid,
    confirm_uid,
    expected_email,
    login_phone,
    display_name,
    date_of_birth,
    identity_number,
    apply=False,
):
    """Explicit, non-destructive single-UID migration; never changes Auth/password/money."""
    from backend.schemas import normalize_phone, ProvisionCustomer
    from backend.security import phone_key
    import re

    if (
        settings.project_id != project
        or settings.mode != mode
        or project != confirm_project
        or not uid
        or uid != confirm_uid
    ):
        raise ValueError("Explicit target confirmations must match")
    phone = normalize_phone(login_phone)
    name = (display_name or "").strip()
    if not name or len(name) > 100 or not re.fullmatch(r"[0-9]{12}", identity_number or ""):
        raise ValueError("Registered name and a 12-digit demo identity number are required")
    ProvisionCustomer.birth_date(date_of_birth or "")
    firebase_app, db = connect(settings)
    try:
        identity = auth.get_user(uid, app=firebase_app)
        if identity.disabled or not expected_email or identity.email != expected_email:
            raise ValueError("Enabled Auth identity and expected email must match")
        profile = db.collection("users").document(uid)
        mapping = db.collection("loginPhones").document(phone_key(phone))
        desired = dict(
            phone=phone,
            email=expected_email,
            displayName=name,
            dateOfBirth=date_of_birth,
            identityType="NATIONAL_ID",
            identityNumber=identity_number,
        )

        @firestore.transactional
        def commit(tx):
            row = profile.get(transaction=tx)
            index = mapping.get(transaction=tx)
            data = row.to_dict() or {}
            if data.get("status") != "ACTIVE" or data.get("role") not in {"CUSTOMER", "OFFICER"}:
                raise ValueError("An existing active CUSTOMER/OFFICER profile is required")
            if index.exists and index.to_dict().get("uid") != uid:
                raise ValueError("Phone is reserved by a different identity")
            for key, value in desired.items():
                previous = data.get(key)
                if key == "phone" and previous:
                    previous = normalize_phone(previous)
                if previous and previous != value:
                    raise ValueError(
                        "Existing identity data differs; use reviewed correction instead of migration"
                    )
            if not apply:
                return "DRY_RUN"
            if (
                all(data.get(key) == value for key, value in desired.items())
                and index.exists
                and index.to_dict().get("state") == "ACTIVE"
            ):
                return "ALREADY_MIGRATED"
            updates = dict(desired, version=data.get("version", 0) + 1)
            tx.update(profile, updates)
            tx.set(
                db.collection("clientProfiles").document(uid),
                client_profile(uid, dict(data, **updates)),
            )
            tx.set(mapping, dict(uid=uid, state="ACTIVE", source="EXPLICIT_PROFILE_MIGRATION"))
            tx.create(
                db.collection("auditEvents").document(),
                dict(
                    actorUid="LOCAL_MIGRATION",
                    action="MIGRATE_PHONE_LOGIN",
                    targetId=uid,
                    changedFields=sorted(desired),
                    reason="EXPLICIT_TARGET_CONFIRMED",
                    createdAt=now(),
                ),
            )
            return "MIGRATED"

        return commit_transaction(db, commit)
    finally:
        db.close()
        delete_app(firebase_app)


def demo_opening(db, settings, uid, account_id, apply=False):
    """One fixed, balanced opening entry per checking account, isolated emulator only."""
    if settings.mode != "emulator" or settings.project_id != "demo-monebank-test":
        raise ValueError("Demo opening ledger is allowed only in the isolated test emulator")
    if not account_id or "/" in account_id:
        raise ValueError("An explicit account ID is required")
    account = db.collection("accounts").document(account_id)
    profile = db.collection("users").document(uid)
    transaction_id = "opening-" + account_id
    transaction = db.collection("transactions").document(transaction_id)
    capital = db.collection("accounts").document("demo-opening-capital")
    amount = 1_000_000

    @firestore.transactional
    def commit(tx):
        existing = transaction.get(transaction=tx)
        target = account.get(transaction=tx)
        customer = profile.get(transaction=tx)
        equity = capital.get(transaction=tx)
        if existing.exists:
            return "ALREADY_SEEDED"
        if (
            not target.exists
            or not customer.exists
            or customer.to_dict().get("role") != "CUSTOMER"
            or target.to_dict().get("ownerUid") != uid
            or target.to_dict().get("type") != "CHECKING"
            or target.to_dict().get("balanceVnd") != 0
            or target.to_dict().get("reservedVnd") != 0
        ):
            raise ValueError(
                "Opening requires the explicitly selected, empty customer checking account"
            )
        if not apply:
            return "DRY_RUN"
        capital_balance = equity.to_dict()["balanceVnd"] if equity.exists else 0
        if equity.exists and equity.to_dict().get("type") != "SYSTEM_EQUITY":
            raise ValueError("Capital account conflicts with existing data")
        tx.update(account, {"balanceVnd": amount})
        tx.set(
            capital,
            dict(
                type="SYSTEM_EQUITY",
                status="ACTIVE",
                currency="VND",
                balanceVnd=capital_balance - amount,
                reservedVnd=0,
                simulation=True,
            ),
        )
        tx.create(
            transaction,
            dict(
                kind="DEMO_OPENING",
                participantUids=[uid],
                amountVnd=amount,
                currency="VND",
                status="SUCCEEDED",
                simulation=True,
                createdAt=now(),
                completedAt=now(),
            ),
        )
        tx.create(
            transaction.collection("entries").document("capital"),
            dict(
                accountId=capital.id,
                side="DEBIT",
                amountVnd=amount,
                balanceAfterVnd=capital_balance - amount,
            ),
        )
        tx.create(
            transaction.collection("entries").document("customer"),
            dict(accountId=account_id, side="CREDIT", amountVnd=amount, balanceAfterVnd=amount),
        )
        tx.create(
            db.collection("auditEvents").document(transaction_id),
            dict(
                actorUid="LOCAL_SEED",
                action="DEMO_OPENING",
                targetId=account_id,
                changedFields=["openingLedger"],
                reason="CONTROLLED_EMULATOR_FIXTURE",
                createdAt=now(),
            ),
        )
        return "CREATED"

    return commit_transaction(db, commit)


def demo_product_funds(db, settings, apply=False):
    """One finite, balanced fund opening. No reset/top-up, and never available on cloud."""
    if settings.mode != "emulator" or settings.project_id != "demo-monebank-test":
        raise ValueError("Product funds require the isolated demo emulator")
    from backend.services.account_service import CASH_VAULT, INTEREST_VAULT
    ledger = db.collection("transactions").document("opening-product-funds")
    capital = db.collection("accounts").document("demo-opening-capital")
    funds = [(CASH_VAULT, "CASH", 50_000_000), (INTEREST_VAULT, "INTEREST", 5_000_000)]

    @firestore.transactional
    def commit(tx):
        old = ledger.get(transaction=tx)
        equity = capital.get(transaction=tx).to_dict() or {}
        existing = [db.collection("accounts").document(aid).get(transaction=tx) for aid, _, _ in funds]
        if old.exists:
            return "ALREADY_SEEDED"
        if any(doc.exists for doc in existing) or (equity and equity.get("type") != "SYSTEM_EQUITY"):
            raise ValueError("Existing fund data requires an explicit migration, never a reset")
        if not apply:
            return "DRY_RUN"
        total = sum(amount for _, _, amount in funds)
        balance = equity.get("balanceVnd", 0) - total
        tx.set(capital, dict(type="SYSTEM_EQUITY", status="ACTIVE", currency="VND", balanceVnd=balance,
                            reservedVnd=0, simulation=True))
        tx.create(ledger, dict(kind="DEMO_PRODUCT_OPENING", amountVnd=total, currency="VND", status="SUCCEEDED",
                              simulation=True, participantUids=[], createdAt=now()))
        tx.create(ledger.collection("entries").document("capital"),
                  dict(accountId=capital.id, side="DEBIT", amountVnd=total, balanceAfterVnd=balance))
        for aid, purpose, amount in funds:
            tx.create(db.collection("accounts").document(aid), dict(ownerUid="__bank__", type="SYSTEM", purpose=purpose,
                      status="ACTIVE", currency="VND", balanceVnd=amount, reservedVnd=0, simulation=True))
            tx.create(ledger.collection("entries").document(purpose.lower()),
                      dict(accountId=aid, side="CREDIT", amountVnd=amount, balanceAfterVnd=amount))
        return "SEEDED"
    return commit_transaction(db, commit)


def initialize_report_cash_fund(db, settings, confirmed_project, apply=False):
    """Approved report-only opening; no customer account writes and no replenishment."""
    if (settings.mode != "cloud" or settings.project_id != "monebank-20d81"
            or confirmed_project != settings.project_id or db.project != settings.project_id):
        raise ValueError("Approved report cloud project must match exactly")
    from backend.services.account_service import CASH_VAULT
    amount = 200_000_000
    opening_id = "demo-cash-opening-200m-v1"
    ledger = db.collection("transactions").document(opening_id)
    capital = db.collection("accounts").document("demo-opening-capital")
    fund = db.collection("accounts").document(CASH_VAULT)
    debit = ledger.collection("entries").document("capital")
    credit = ledger.collection("entries").document("cash")
    audit = db.collection("auditEvents").document(opening_id)

    @firestore.transactional
    def commit(tx):
        refs = [ledger, capital, fund, debit, credit, audit]
        snapshots = [ref.get(transaction=tx) for ref in refs]
        if any(doc.exists for doc in snapshots):
            if not all(doc.exists for doc in snapshots):
                raise ValueError("Incomplete existing opening; abort without repair/reset")
            record, equity, cash, out, incoming, event = [doc.to_dict() for doc in snapshots]
            expected_debit = dict(accountId=capital.id, side="DEBIT", amountVnd=amount, balanceAfterVnd=-amount)
            expected_credit = dict(accountId=fund.id, side="CREDIT", amountVnd=amount, balanceAfterVnd=amount)
            if (record.get("kind") != "DEMO_CASH_OPENING" or record.get("amountVnd") != amount
                    or record.get("status") != "SUCCEEDED" or record.get("simulation") is not True
                    or equity.get("openingId") != opening_id or equity.get("type") != "SYSTEM_EQUITY"
                    or equity.get("balanceVnd") != -amount or equity.get("currency") != "VND"
                    or cash.get("openingId") != opening_id or cash.get("type") != "SYSTEM"
                    or cash.get("purpose") != "CASH" or cash.get("ownerUid") != "__bank__"
                    or cash.get("currency") != "VND" or cash.get("status") != "ACTIVE"
                    or type(cash.get("balanceVnd")) is not int or not 0 <= cash["balanceVnd"] <= amount
                    or cash.get("reservedVnd") != 0 or out != expected_debit or incoming != expected_credit
                    or event.get("action") != "APPROVED_DEMO_CASH_OPENING"):
                raise ValueError("Existing opening differs from approval; abort without writes")
            return dict(result="ALREADY_INITIALIZED", openingId=opening_id, openingAmountVnd=amount,
                        currentFundVnd=cash["balanceVnd"], signedOpeningTotalVnd=0, writes=0)
        if not apply:
            return dict(result="DRY_RUN_READY", openingId=opening_id, openingAmountVnd=amount,
                        signedOpeningTotalVnd=0, plannedDocumentWrites=6, writes=0)
        stamp = now()
        tx.create(capital, dict(type="SYSTEM_EQUITY", ownerUid="__bank__", currency="VND", status="ACTIVE",
                               balanceVnd=-amount, reservedVnd=0, simulation=True, openingId=opening_id))
        tx.create(fund, dict(type="SYSTEM", purpose="CASH", ownerUid="__bank__", currency="VND", status="ACTIVE",
                            balanceVnd=amount, reservedVnd=0, simulation=True, openingId=opening_id))
        tx.create(ledger, dict(kind="DEMO_CASH_OPENING", amountVnd=amount, currency="VND", status="SUCCEEDED",
                              simulation=True, participantUids=[], createdAt=stamp, completedAt=stamp))
        tx.create(debit, dict(accountId=capital.id, side="DEBIT", amountVnd=amount, balanceAfterVnd=-amount))
        tx.create(credit, dict(accountId=fund.id, side="CREDIT", amountVnd=amount, balanceAfterVnd=amount))
        tx.create(audit, dict(action="APPROVED_DEMO_CASH_OPENING", actorUid="LOCAL_APPROVED_BOOTSTRAP",
                             targetId=opening_id, amountVnd=amount, simulation=True, createdAt=stamp))
        return dict(result="INITIALIZED", openingId=opening_id, openingAmountVnd=amount,
                    currentFundVnd=amount, signedOpeningTotalVnd=0, writes=6)
    return commit_transaction(db, commit)


def bootstrap_officer(
    settings,
    project,
    mode,
    confirm_project,
    uid,
    confirm_uid,
    expected_email,
    apply=False,
    demo_account_id=None,
):
    if (
        project != settings.project_id
        or mode != settings.mode
        or confirm_project != project
        or not uid
        or uid != confirm_uid
    ):
        raise ValueError(
            "Explicit mode, project and UID confirmations must match the configured target"
        )
    firebase_app, db = connect(settings)
    try:
        user = auth.get_user(uid, app=firebase_app)
        if user.disabled or not expected_email or user.email != expected_email:
            raise ValueError("Auth identity does not match the enabled, explicitly selected user")
        if demo_account_id:
            return demo_opening(db, settings, uid, demo_account_id, apply)
        ref = db.collection("users").document(uid)
        snapshot = ref.get(timeout=5)
        desired = {"role": "OFFICER", "status": "ACTIVE"}
        if snapshot.exists:
            existing = snapshot.to_dict() or {}
            if any(existing.get(key) != value for key, value in desired.items()):
                raise ValueError(
                    "Existing profile differs; bootstrap cannot promote, unlock or overwrite it"
                )
            return "ALREADY_PROVISIONED"
        if not apply:
            return "DRY_RUN"
        try:
            batch = db.batch()
            batch.create(ref, desired)
            batch.set(db.collection("clientProfiles").document(uid), client_profile(uid, desired))
            batch.commit(timeout=5)
        except AlreadyExists:
            raise ValueError(
                "Profile changed concurrently; inspect the target before retrying"
            ) from None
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
    parser.add_argument(
        "--client-profile-view",
        action="store_true",
        help="Project only the selected existing profile; defaults to a read-only dry-run",
    )
    parser.add_argument(
        "--apply",
        action="store_true",
        help="Create only the selected missing profile",
    )
    parser.add_argument(
        "--demo-account-id",
        help="Instead seed one fixed balanced opening in the test emulator",
    )
    parser.add_argument(
        "--login-phone",
        help="Instead migrate the explicitly selected existing login profile",
    )
    parser.add_argument("--display-name")
    parser.add_argument("--date-of-birth", help="YYYY-MM-DD")
    parser.add_argument(
        "--identity-number",
        help="12-digit demo identity; do not put personal values in shared commands",
    )
    args = parser.parse_args()
    try:
        options = vars(args).copy()
        details = {
            key: options.pop(key)
            for key in ("login_phone", "display_name", "date_of_birth", "identity_number")
        }
        view_only = options.pop("client_profile_view")
        if view_only:
            if options.pop("demo_account_id") or any(details.values()):
                raise ValueError("View migration cannot be combined with other operations")
            if options["apply"] and options["mode"] == "cloud":
                expected = options["project"] + "/" + options["uid"]
                if input("Confirm selected project/UID locally: ").strip() != expected:
                    raise ValueError("Cloud target confirmation did not match")
            result = migrate_client_profile(Settings.from_env(), **options)
        elif details["login_phone"]:
            if options.pop("demo_account_id"):
                raise ValueError("Choose migration or demo opening, not both")
            result = migrate_login_profile(Settings.from_env(), **options, **details)
        else:
            if any(details.values()):
                raise ValueError("Profile details require --login-phone")
            result = bootstrap_officer(Settings.from_env(), **options)
    except (ValueError, auth.UserNotFoundError) as error:
        parser.exit(2, str(error) + "\n")
    print(json.dumps(result, ensure_ascii=False) if isinstance(result, dict) else result)


if __name__ == "__main__":
    main()


def demo_branches(db, settings, replace_catalog=False):
    """Publish the reference catalog only on the isolated emulator; preserve reviewed records."""
    from pathlib import Path
    if settings.mode != "emulator" or settings.project_id != "demo-monebank-test":
        raise ValueError("Branch fixtures require the isolated emulator")
    rows = json.loads((Path(__file__).parent / "fixtures/data.json").read_text(encoding="utf-8"))["branches"]
    new_ids = {row["id"] for row in rows}
    legacy_ids = {"osm-4595293633", "osm-6318163396", "osm-5003536522", "osm-6315685194", "osm-6318125513"}
    @firestore.transactional
    def commit(tx):
        existing = {doc.id: doc for doc in db.collection("branches").stream(transaction=tx)}
        retire = []
        for branch_id, snapshot in existing.items():
            row = snapshot.to_dict()
            if row.get("published") is not True or branch_id in new_ids:
                continue
            if (not replace_catalog or branch_id not in legacy_ids or row.get("simulation") is not True
                    or row.get("version") != "1" or row.get("entranceVerified") is not False):
                raise ValueError("Existing published/reviewed branch requires explicit catalog review")
            retire.append(snapshot.reference)
        for ref in retire:
            tx.update(ref, dict(published=False, supersededBy="hcm-tdtu-nguyenhue-2026"))
        created = 0
        for raw in rows:
            row = dict(raw)
            branch_id = row.pop("id")
            if branch_id not in existing:
                tx.create(db.collection("branches").document(branch_id), row)
                created += 1
        return dict(created=created, retired=len(retire))
    return commit_transaction(db, commit)
