CREATE TABLE wallets (
    buyer_id VARCHAR(64)   PRIMARY KEY,
    balance  NUMERIC(14,2) NOT NULL CONSTRAINT ck_wallet_balance CHECK (balance >= 0)
);
CREATE TABLE debits (
    merchant_txn_id VARCHAR(64)   PRIMARY KEY,           -- the UNIQUE that keeps one of two racing calls
    buyer_id        VARCHAR(64)   NOT NULL,
    amount          NUMERIC(14,2) NOT NULL CONSTRAINT ck_debit_amount CHECK (amount > 0),
    status          VARCHAR(32)   NOT NULL,              -- SUCCEEDED | INSUFFICIENT_FUNDS
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);
