-- nexxo-fp: 160221d8
CREATE TABLE users (
    id uuid PRIMARY KEY,
    handle text NOT NULL UNIQUE CHECK (handle ~ '^[a-z0-9_]{3,20}$'),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE accounts (
    id uuid PRIMARY KEY,
    user_id uuid UNIQUE REFERENCES users (id),
    balance bigint NOT NULL,
    CONSTRAINT accounts_balance_not_negative CHECK (balance >= 0 OR user_id IS NULL)
);

-- The system account funds welcome grants; only it may go negative.
INSERT INTO accounts (id, user_id, balance) VALUES ('00000000-0000-0000-0000-000000000001', NULL, 0);

CREATE TABLE transfers (
    id uuid PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('welcome', 'transfer')),
    initiator_id uuid NOT NULL REFERENCES users (id),
    idempotency_key text NOT NULL,
    request_hash text NOT NULL,
    from_account uuid NOT NULL REFERENCES accounts (id),
    to_account uuid NOT NULL REFERENCES accounts (id),
    amount bigint NOT NULL CHECK (amount > 0),
    note text NOT NULL DEFAULT '' CHECK (char_length(note) <= 140),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT transfers_idempotency UNIQUE (initiator_id, idempotency_key),
    CONSTRAINT transfers_distinct_accounts CHECK (from_account <> to_account)
);

CREATE TABLE entries (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id uuid NOT NULL REFERENCES transfers (id),
    account_id uuid NOT NULL REFERENCES accounts (id),
    amount bigint NOT NULL,
    balance_after bigint NOT NULL
);
CREATE INDEX entries_account ON entries (account_id, id DESC);
CREATE INDEX entries_transfer ON entries (transfer_id);

CREATE TABLE audit_events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id uuid REFERENCES users (id),
    action text NOT NULL,
    detail jsonb NOT NULL DEFAULT '{}',
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE passkeys (
    credential_id bytea PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    public_key bytea NOT NULL,
    signature_count bigint NOT NULL
);

CREATE TABLE recovery_codes (
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash text NOT NULL,
    used_at timestamptz,
    PRIMARY KEY (user_id, code_hash)
);

CREATE TABLE sessions (
    token_hash text PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL
);

CREATE TABLE challenges (
    id uuid PRIMARY KEY,
    purpose text NOT NULL CHECK (purpose IN ('register', 'login', 'recover')),
    handle text NOT NULL,
    request_json text NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at timestamptz
);

CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME;
END
$$;

CREATE TRIGGER transfers_append_only BEFORE UPDATE OR DELETE ON transfers
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER entries_append_only BEFORE UPDATE OR DELETE ON entries
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER audit_events_append_only BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER transfers_no_truncate BEFORE TRUNCATE ON transfers
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER entries_no_truncate BEFORE TRUNCATE ON entries
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER audit_events_no_truncate BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

-- The system account is the only one without a user, and it never changes into or out of that.
CREATE UNIQUE INDEX accounts_single_system ON accounts ((user_id IS NULL)) WHERE user_id IS NULL;
ALTER TABLE accounts ADD CONSTRAINT accounts_system_id
    CHECK (user_id IS NOT NULL OR id = '00000000-0000-0000-0000-000000000001');

CREATE FUNCTION keep_account_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.user_id IS DISTINCT FROM OLD.user_id THEN
        RAISE EXCEPTION 'the id and the owner of an account cannot change';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER accounts_keep_owner BEFORE UPDATE ON accounts
    FOR EACH ROW EXECUTE FUNCTION keep_account_owner();
CREATE TRIGGER accounts_no_delete BEFORE DELETE ON accounts
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER accounts_no_truncate BEFORE TRUNCATE ON accounts
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

-- A user gets the welcome grant once.
CREATE UNIQUE INDEX transfers_one_welcome ON transfers (initiator_id) WHERE kind = 'welcome';

-- Checked at commit, after all the statements of the transaction. A transfer is two entries: minus its amount
-- on the from account, plus its amount on the to account; each entry's balance_after continues the account's
-- previous entry, and the newest entry of an account equals the cached balance.
CREATE FUNCTION check_entry() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    t transfers%ROWTYPE;
    previous bigint;
    cached bigint;
BEGIN
    SELECT * INTO t FROM transfers WHERE id = NEW.transfer_id;
    IF (SELECT count(*) FROM entries WHERE transfer_id = t.id) <> 2
        OR (SELECT count(*) FROM entries WHERE transfer_id = t.id AND account_id = t.from_account AND amount = -t.amount) <> 1
        OR (SELECT count(*) FROM entries WHERE transfer_id = t.id AND account_id = t.to_account AND amount = t.amount) <> 1
    THEN
        RAISE EXCEPTION 'entries of transfer % do not sum to zero as -amount from and +amount to its accounts', t.id;
    END IF;

    SELECT balance_after INTO previous FROM entries
        WHERE account_id = NEW.account_id AND id < NEW.id ORDER BY id DESC LIMIT 1;
    IF NEW.balance_after <> COALESCE(previous, 0) + NEW.amount THEN
        RAISE EXCEPTION 'entry % does not continue the balance of its account', NEW.id;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM entries WHERE account_id = NEW.account_id AND id > NEW.id) THEN
        SELECT balance INTO cached FROM accounts WHERE id = NEW.account_id;
        IF cached <> NEW.balance_after THEN
            RAISE EXCEPTION 'the balance of account % differs from its newest entry', NEW.account_id;
        END IF;
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER entries_consistent AFTER INSERT ON entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_entry();

-- A transfer needs its entries (check_entry only runs when there is one), and its initiator is a party to it:
-- the owner of the from account, or for the welcome grant the owner of the to account.
CREATE FUNCTION check_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM entries WHERE transfer_id = NEW.id) THEN
        RAISE EXCEPTION 'transfer % has no entries', NEW.id;
    END IF;
    IF NEW.kind = 'transfer' AND NOT EXISTS (
            SELECT 1 FROM accounts WHERE id = NEW.from_account AND user_id = NEW.initiator_id) THEN
        RAISE EXCEPTION 'transfer % was not started by the owner of its from account', NEW.id;
    END IF;
    IF NEW.kind = 'welcome' AND (NEW.from_account <> '00000000-0000-0000-0000-000000000001' OR NOT EXISTS (
            SELECT 1 FROM accounts WHERE id = NEW.to_account AND user_id = NEW.initiator_id)) THEN
        RAISE EXCEPTION 'welcome transfer % must go from the system account to the initiator', NEW.id;
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER transfers_consistent AFTER INSERT ON transfers
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_transfer();
