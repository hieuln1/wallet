<!-- nexxo-fp: a4e8be72 -->
# Wallet: design and agent task split

Approved 2026-12-16. Plan: `2026-12-16-wallet-plan.md`. Lines marked **(my call)** are defaults you haven't agreed to.

## 1. Intent

Nexxo technical test. A user signs up, gets demo money, sends it to another user and sees the history. Reviewers judge scoping, parallel agent work, checking, money correctness, auth, simplicity and whether it works end to end.

**Goals:** provably correct transfers; passwordless sign-in; live deploy; one command to run locally; visible evidence of how agents were checked.

**Non-goals:** real payments, multiple currencies, KYC, admin UI, email or SMS, mobile app, transfer reversal.

**Failure even if it runs:** money can be created or lost; a retry pays twice; agent logs rebuilt after the fact; code you can't explain to the CTO.

**Constraints:** 3 to 4 hours of intensive work, one week to submit, public repo with an open source licence, `AGENTS.md` rules in every session.

## 2. Approaches

| Approach | Trade-off |
|---|---|
| **A. Java API + React, one service (chosen by you)** | Familiar in banking, mature transaction support. Slower builds, more boilerplate, API types kept in step through OpenAPI |
| B. TypeScript everywhere | One language and shared types, fastest to build |
| C. Go API + React | Small, explicit backend. Two toolchains, hand-kept API types |

A was picked because it is the stack you want to review.

## 3. Stack (my call, apart from Java and React)

- `api/`: Java 25, Spring Boot 4, Gradle, virtual threads
- Data access with MyBatis (Spring Boot starter; confirm in Phase 0 that its version supports Spring Boot 4). Flyway SQL migrations own the schema
- MyBatis rules: `localCacheScope=STATEMENT`; bind values with `#{}` only, never `${}`; SQL logging on in tests
- PostgreSQL
- `web/`: React, TypeScript, Vite
- `contracts/openapi.yaml` is the API contract; the web types are generated from it
- The Spring jar serves the built web app: same origin, simple cookies, no CORS
- `docker compose up` runs everything; MIT licence
- Deploy: one container host plus managed Postgres (for example Fly.io or Render, with Neon). Check the JVM fits the memory limit on the first deploy

## 4. Money rules

- One currency, USD. Amounts are integer cents: `bigint` in the database, `long` in Java with `Math.addExact`, a digit string in JSON.
- The UI converts "12.50" to cents by parsing the string. No `parseFloat`, no `Number` on money; `BigInt` if the browser needs to compare amounts.
- Transfer limits: 1 cent to $10,000. No sending to yourself. Note up to 140 characters.
- New users get $100 as a normal ledger transfer from the system account. Only that account may go negative.

### Tables

| Table | Key columns |
|---|---|
| `users` | id, handle (unique) |
| `accounts` | id, user_id (null for system), balance, `CHECK (balance >= 0 OR user_id IS NULL)` |
| `transfers` | id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account, amount, note; unique (initiator_id, idempotency_key) |
| `entries` | id, transfer_id, account_id, amount (signed), balance_after |
| `audit_events` | id, user_id, action, detail, created_at |
| `passkeys`, `recovery_codes`, `sessions`, `challenges` | see section 5 |

- `transfers`, `entries` and `audit_events` are append only; a trigger rejects update and delete.
- A deferred constraint trigger requires each transfer's entries to sum to zero.
- `accounts.balance` is a cache of the entries. `./gradlew reconcile` checks they match.

### Transfer, in one database transaction

1. Insert the transfer with `ON CONFLICT DO NOTHING` on (initiator_id, idempotency_key).
2. On conflict: same request hash returns the original result; different hash returns 422.
3. Lock both accounts with `SELECT ... FOR NO KEY UPDATE`, one at a time in id order (prevents deadlocks). The first design said `FOR UPDATE`, which deadlocked in testing.
4. Check funds, write two entries, update both balances, write the audit event, commit.

The whole transfer is one `@Transactional` service method.

A failed transfer (for example not enough funds) rolls back completely, so the key is not used up. The client creates one key per send attempt and reuses it on retry.

## 5. Authentication (my call)

- **Passkeys** (WebAuthn, via Yubico's `java-webauthn-server`; its explicit API suits passkey-only signup). No password to steal or reuse, resistant to phishing, no email service needed.
- **Recovery:** 10 one-time codes shown once at signup, 128 random bits each, stored as SHA-256 (enough for high-entropy secrets; say so in the README). A valid code lets the user register a new passkey, and is used up atomically.
- **Sessions:** 256 random bits in a `__Host-` cookie (`HttpOnly`, `Secure`, `SameSite=Lax`); only the hash is stored. 7 day expiry, deleted on logout.
- **Challenges:** single use, 5 minute expiry, stored server side.
- **Also:** Spring Security with a small filter that reads the session cookie, `Origin` check on every write, rate limits (Bucket4j) on auth and transfer routes.
- **Accepted trade-offs:** handles can be discovered (senders need to find recipients); losing passkey and codes loses the account.
- **With more time:** re-check the passkey before large transfers, manage several passkeys, session list.

## 6. API contract

| Method and path | Body | Returns |
|---|---|---|
| POST `/api/auth/register/options`, `/verify` | handle; attestation | user, recovery codes |
| POST `/api/auth/login/options`, `/verify` | handle; assertion | user |
| POST `/api/auth/recover/options`, `/verify` | handle, code; attestation | user |
| POST `/api/auth/logout` | none | 204 |
| GET `/api/me` | | handle, balance |
| GET `/api/recipients/:handle` | | handle or 404 |
| POST `/api/transfers` + `Idempotency-Key` header | to, amount, note? | transfer, new balance |
| GET `/api/transfers?cursor=` | | items, nextCursor |

Errors: `{ "error": { "code", "message" } }`. Codes: `insufficient_funds`, `recipient_not_found`, `idempotency_mismatch`, `invalid_input`, `unauthenticated`, `rate_limited`.

**Screens:** sign up (then recovery codes), sign in / recover, home (balance, history), send (with a confirm step).

## 7. Checks

JUnit 5 with Testcontainers, so all database tests use real Postgres.

- 50 parallel sends from one account never overdraw it.
- A and B sending to each other in parallel never deadlock.
- The same key sent 20 times at once moves money once.
- Random transfer sequences: all entries sum to zero and balances reconcile.
- Direct update or delete on the ledger is rejected.
- Auth: reused challenge, reused recovery code, expired session and wrong origin all fail.
- One browser test with a virtual passkey: sign up two users, send, see history.
- CI: Java and web builds, tests, fingerprint check, an ArchUnit rule banning `float` and `double` in the ledger, a scan for `parseFloat` in the web, and a check that no mapper uses `${}`.

## 8. Task split

### Phase 0: foundation (40 min, one agent, you watching)

`AGENTS.md`, `CLAUDE.md` pointing to it, licence, Gradle and Vite projects, OpenAPI contract, first migration, module interfaces (authenticated user principal, `grantWelcome` stub), test database setup with a helper that creates a signed-in user, CI, fingerprint checker, health check deployed. Commit. The contract, migration, `build.gradle.kts` and `package.json` are then **frozen**; changes go through you.

### Phase 1: parallel (90 min, one git worktree each)

| Agent | Owns only | Done when |
|---|---|---|
| A. Ledger | `api/src/main/java/.../ledger/` | transfer, history, welcome grant and reconcile work |
| B. Auth | `api/src/main/java/.../auth/` | register, login, recover, sessions work |
| C. Web | `web/src/` | all screens work against a mocked API |
| D. Checks | `api/src/test/java/.../acceptance/`, `e2e/` | section 7 tests written **from this design, not from A or B's code** |
| E. Delivery | `Dockerfile`, `compose.yaml`, `.github/` | one-command run and automatic deploy work |

Spring finds each package's controllers by itself, so A and B never edit shared wiring. A implements the `grantWelcome(userId)` interface defined in Phase 0; B calls it inside the signup transaction. Each agent may add unit tests inside its own package under `api/src/test/java/`.

### Phase 2: integrate and attack (60 min)

1. One agent merges A, B, C, then D and E, and gets the tests passing.
2. Two fresh agents in parallel: one tries to break money handling, one auth. Each reports findings with a failing test.
3. You decide what to fix. Test sign-up yourself on the live URL, on a phone too.

### Phase 3: write-up (30 min)

README: scope, one-command run, decisions, cryptography, trade-offs, evals, where you stepped in, and that planning was done before the repo began.

### If you fall behind, cut in this order

History pagination, transfer notes, rate limits (document it). Never cut the money tests.

## 9. Before you start

- Candidate code. Starting with 99 keeps it out of the major card network ranges:

```bash
python3 -c "import random;d='99'+''.join(random.choice('0123456789') for _ in range(13));s=sum(sum(divmod(int(c)*(2 if i%2==0 else 1),10)) for i,c in enumerate(d[::-1]));print(d+str(-s%10))"
```

- A new public GitHub repository, and accounts on the deploy and database hosts.
- Put the repo in its own folder (for example `nexxo/wallet/`), apart from `planning/`.
- Keep a note of each time you correct an agent.

## 10. Left to the builder

Visual styling, internal file layout inside owned folders, test library, rate limit values.
