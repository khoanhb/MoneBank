"""Independent, authenticated simulated receiving bank with durable SQLite receipts."""
import hashlib
import hmac
import json
import os
import re
import sqlite3
import time
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Annotated, Literal

from fastapi import FastAPI, HTTPException
from fastapi.responses import Response, JSONResponse
from pydantic import BaseModel, ConfigDict, Field, StringConstraints


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()


def payload_hash(value):
    return hashlib.sha256(canonical(value)).hexdigest()


def signature(secret, stamp, method, path, body):
    message = f"{stamp}\n{method}\n{path}\n{hashlib.sha256(body).hexdigest()}".encode()
    return hmac.new(secret.encode(), message, hashlib.sha256).hexdigest()


def authenticated(secret, stamp, mac, method, path, body):
    return bool(stamp and stamp.isascii() and stamp.isdigit() and len(stamp) <= 12
                and abs(time.time() - int(stamp)) <= 60 and mac and re.fullmatch(r"[0-9a-f]{64}", mac)
                and hmac.compare_digest(signature(secret, stamp, method, path, body), mac))


class IncomingTransfer(BaseModel):
    model_config = ConfigDict(extra="forbid")
    transferId: Annotated[str, StringConstraints(pattern=r"^[a-f0-9]{64}$")]
    sourceBank: Literal["MONEBANK"]
    sourceAccountNumber: Annotated[str, StringConstraints(pattern=r"^[0-9]{12}$")]
    targetAccountNumber: Annotated[str, StringConstraints(pattern=r"^[0-9]{12}$")]
    senderName: str = Field(max_length=100)
    amountVnd: int = Field(strict=True, gt=0, le=9_000_000_000_000)
    currency: Literal["VND"]
    memo: str = Field(max_length=140)


class ClosingConnection(sqlite3.Connection):
    def __exit__(self, *args):
        try:
            return super().__exit__(*args)
        finally:
            self.close()


def connection(path):
    db = sqlite3.connect(path, timeout=10, factory=ClosingConnection)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    return db


def initialize(path):
    with connection(path) as db:
        db.executescript(Path(__file__).with_name("schema.sql").read_text(encoding="utf-8"))


def seed_accounts(path):
    initialize(path)
    fixture = json.loads((Path(__file__).parent / "fixtures/data.json").read_text(encoding="utf-8"))
    with connection(path) as db:
        for row in fixture["demobankAccounts"]:
            db.execute("INSERT OR IGNORE INTO accounts VALUES (?,?,?,0)",
                       (row["accountNumber"], row["displayName"], row["status"]))


def receipt(row):
    return dict(transferId=row["transfer_id"], payloadHash=row["payload_hash"],
                targetAccountNumber=row["target_account_number"], amountVnd=row["amount_vnd"],
                currency=row["currency"], status=row["status"], reason=row["reason"], simulation=True)


def accept(path, body):
    raw = body.model_dump()
    hashed = payload_hash(raw)
    db = connection(path)
    try:
        db.execute("BEGIN IMMEDIATE")
        old = db.execute("SELECT * FROM incoming_transfers WHERE transfer_id=?", (body.transferId,)).fetchone()
        if old:
            if old["payload_hash"] != hashed:
                raise HTTPException(409, "TRANSFER_ID_CONFLICT")
            return receipt(old)
        target = db.execute("SELECT * FROM accounts WHERE account_number=?", (body.targetAccountNumber,)).fetchone()
        reason = None
        if not target or target["status"] != "ACTIVE":
            reason = "RECIPIENT_UNAVAILABLE"
        elif target["balance_vnd"] + body.amountVnd > 9_000_000_000_000:
            reason = "RECIPIENT_BALANCE_LIMIT"
        status = "REJECTED" if reason else "SUCCEEDED"
        db.execute("INSERT INTO incoming_transfers VALUES (?,?,?,?,?,?,?,?)",
                   (body.transferId, hashed, body.targetAccountNumber, body.amountVnd, body.currency,
                    status, reason, datetime.now(timezone.utc).isoformat()))
        if not reason:
            balance = target["balance_vnd"] + body.amountVnd
            db.execute("UPDATE accounts SET balance_vnd=? WHERE account_number=?", (balance, body.targetAccountNumber))
            db.execute("INSERT INTO entries VALUES (?,?,?,?, 'CREDIT')",
                       (body.transferId, body.targetAccountNumber, body.amountVnd, balance))
        result = receipt(db.execute("SELECT * FROM incoming_transfers WHERE transfer_id=?", (body.transferId,)).fetchone())
        db.commit()
        return result
    finally:
        db.close()


def create_app(path=None, secret=None):
    @asynccontextmanager
    async def lifespan(app):
        app.state.path = path or os.environ.get("DEMOBANK_DB_PATH")
        app.state.secret = secret or os.environ.get("DEMOBANK_HMAC_SECRET", "")
        if not app.state.path or len(app.state.secret) < 32:
            raise RuntimeError("Explicit SQLite path and server HMAC secret required")
        initialize(app.state.path)
        yield

    app = FastAPI(title="DemoBank simulation", lifespan=lifespan)

    @app.middleware("http")
    async def authenticate(request, call_next):
        if request.url.path == "/health":
            return JSONResponse({"status": "ok", "simulation": True})
        body = bytearray()
        async for chunk in request.stream():
            body.extend(chunk)
            if len(body) > 4096:
                return JSONResponse({"code": "BODY_TOO_LARGE"}, status_code=413)
        request._body = bytes(body)
        path_and_query = request.url.path + ("?" + request.url.query if request.url.query else "")
        if not authenticated(app.state.secret, request.headers.get("X-DemoBank-Timestamp"),
                             request.headers.get("X-DemoBank-Signature"), request.method, path_and_query, bytes(body)):
            return JSONResponse({"code": "PROVIDER_AUTH_REQUIRED"}, status_code=401)
        response = await call_next(request)
        content = b"".join([chunk async for chunk in response.body_iterator])
        stamp = str(int(time.time()))
        headers = dict(response.headers)
        headers.update({"X-DemoBank-Timestamp": stamp, "X-DemoBank-Signature":
                        signature(app.state.secret, stamp, str(response.status_code), path_and_query, content),
                        "Cache-Control": "no-store"})
        return Response(content, status_code=response.status_code, headers=headers)

    @app.get("/accounts/{number}")
    def lookup(number: str):
        with connection(app.state.path) as db:
            row = db.execute("SELECT * FROM accounts WHERE account_number=?", (number,)).fetchone()
        if not row or row["status"] != "ACTIVE":
            raise HTTPException(404, "RECIPIENT_NOT_FOUND")
        return dict(accountNumber=number, displayName=row["display_name"], bank="DEMOBANK", simulation=True)

    @app.get("/accounts/{number}/history")
    def history(number: str):
        with connection(app.state.path) as db:
            row = db.execute("SELECT * FROM accounts WHERE account_number=?", (number,)).fetchone()
            if not row:
                raise HTTPException(404, "ACCOUNT_NOT_FOUND")
            entries = [dict(r) for r in db.execute("SELECT * FROM entries WHERE account_number=? ORDER BY rowid DESC", (number,))]
        return dict(accountNumber=number, balanceVnd=row["balance_vnd"], entries=entries, simulation=True)

    @app.post("/transfers")
    def transfer(body: IncomingTransfer):
        return accept(app.state.path, body)

    @app.get("/transfers/{transfer_id}")
    def query(transfer_id: str):
        with connection(app.state.path) as db:
            row = db.execute("SELECT * FROM incoming_transfers WHERE transfer_id=?", (transfer_id,)).fetchone()
        if not row:
            raise HTTPException(404, "TRANSFER_NOT_FOUND")
        return receipt(row)

    return app


app = create_app()

if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["seed"])
    parser.add_argument("--env-file")
    args = parser.parse_args()
    if args.env_file:
        from dotenv import load_dotenv
        load_dotenv(args.env_file, override=True)
    path = os.environ.get("DEMOBANK_DB_PATH")
    if not path:
        raise SystemExit("Set explicit DEMOBANK_DB_PATH for the simulated receiver")
    seed_accounts(path)
    print("DemoBank create-only simulation fixtures ready.")
