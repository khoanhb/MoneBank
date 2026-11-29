PRAGMA journal_mode=WAL;
CREATE TABLE IF NOT EXISTS accounts (
    account_number TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('ACTIVE','LOCKED')),
    balance_vnd INTEGER NOT NULL CHECK(balance_vnd BETWEEN 0 AND 9000000000000)
);
CREATE TABLE IF NOT EXISTS incoming_transfers (
    transfer_id TEXT PRIMARY KEY,
    payload_hash TEXT NOT NULL,
    target_account_number TEXT NOT NULL,
    amount_vnd INTEGER NOT NULL,
    currency TEXT NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('SUCCEEDED','REJECTED')),
    reason TEXT,
    created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS entries (
    transfer_id TEXT PRIMARY KEY REFERENCES incoming_transfers(transfer_id),
    account_number TEXT NOT NULL REFERENCES accounts(account_number),
    amount_vnd INTEGER NOT NULL CHECK(amount_vnd > 0),
    balance_after_vnd INTEGER NOT NULL,
    side TEXT NOT NULL CHECK(side = 'CREDIT')
);
