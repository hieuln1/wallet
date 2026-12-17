<!-- nexxo-fp: 198cf7b2 -->
# Wallet Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:test-driven-development for your task, superpowers:using-git-worktrees in Phase 1. Read the spec and your task here. Steps use `- [ ]` for tracking.

**Goal:** A deployed wallet where users sign up with a passkey, get demo money, send it and see history.

**Architecture:** One Spring Boot service serves a JSON API and the built React app. PostgreSQL holds a double-entry ledger whose rules are also enforced by constraints and triggers. Work runs as one foundation task, five parallel tasks, then integration and attack.

**Tech Stack:** Java 25, Spring Boot 4, Gradle (Kotlin DSL), MyBatis, Flyway, PostgreSQL, Yubico `java-webauthn-server`, Bucket4j, JUnit 5, Testcontainers, React, TypeScript, Vite, Vitest, Playwright. Cloud Run + Neon **(my call)**.

**Spec:** `2026-12-16-wallet-design.md` (copy both into the repo's `docs/` in Task 0, after `AGENTS.md`).

## Before you start (you)

- [ ] Install Node LTS (not found on this Mac). Java 25 and Docker are installed.
- [ ] Create the public GitHub repository, a Neon project and a Google Cloud project with billing. Install `gcloud`.
- [ ] Generate the candidate code (design section 9).

## Global Constraints

- Every session follows `AGENTS.md`: fingerprint line on each file, one `agent-log/` file per task, commit message ending `Agent: <tool> / <model>`.
- Money is integer cents: `bigint`, Java `long` with `Math.addExact`, digit string in JSON. No `float`, `double`, `parseFloat` or `Number` on money.
- Transfer 1 to 1000000 cents. Note up to 140 characters. Welcome grant 10000 cents. No sending to yourself.
- `localCacheScope=STATEMENT`; mappers use `#{}` only.
- Handle: trimmed, lowercased, then `^[a-z0-9_]{3,20}$`.
- Edit only the paths your task owns. After Task 0 the contract, migration, `common/`, `build.gradle.kts` and `package.json` files are frozen; ask the human.
- Java root package `app.wallet`, under `api/src/main/java/app/wallet/`.

## Review Focus

1. Amounts typed as `1,000`, `12.505`, `1e3`, `-5`, ` 5 ` must be rejected or read exactly, never rounded (Task C).
2. Retrying after a lost response or a double click must not pay twice: the same key is reused (Task C).
3. A cancelled passkey prompt shows a message and allows another try (Task C).
4. A session that expires on the send screen returns the user to sign in (Task C).
5. ` Alice ` and `alice` are the same person (Tasks A and B).

## Shared contract (Task 0 writes it; everyone reads it)

### Java, in `common/`

```java
record CurrentUser(UUID id, String handle) {}          // Spring Security principal
interface WelcomeGrant { void grantWelcome(UUID userId); } // Ledger implements; propagation MANDATORY; creates the account too
interface AuditLog { void record(UUID userId, String action, Map<String,String> detail); } // implemented in common
class ApiException extends RuntimeException { ApiException(ErrorCode code, String message); }
```

`ErrorCode` and status: `invalid_input` 400, `unauthenticated` 401, `invalid_credentials` 401, `forbidden_origin` 403, `recipient_not_found` 404, `handle_taken` 409, `insufficient_funds` 422, `idempotency_mismatch` 422, `rate_limited` 429. Body `{"error":{"code","message"}}`.

### Schema, `V1__init.sql`

| Table | Columns |
|---|---|
| `users` | id uuid pk, handle text unique, created_at |
| `accounts` | id uuid pk, user_id uuid unique null, balance bigint; `CHECK (balance >= 0 OR user_id IS NULL)` |
| `transfers` | id uuid pk, kind (`welcome`,`transfer`), initiator_id, idempotency_key text, request_hash text, from_account, to_account, amount bigint > 0, note text, created_at; unique (initiator_id, idempotency_key) |
| `entries` | id bigint identity pk, transfer_id, account_id, amount bigint, balance_after bigint |
| `audit_events` | id bigint identity pk, user_id, action, detail jsonb, created_at |
| `passkeys` | credential_id bytea pk, user_id, public_key bytea, signature_count bigint |
| `recovery_codes` | user_id, code_hash text, used_at; pk (user_id, code_hash) |
| `sessions` | token_hash text pk, user_id, expires_at |
| `challenges` | id uuid pk, purpose, handle, request_json text, expires_at, used_at |

System account id `00000000-0000-0000-0000-000000000001`, user_id null. Triggers: reject UPDATE and DELETE on `transfers`, `entries`, `audit_events`; deferred check that each transfer's entries sum to 0.

### HTTP

- Session cookie `__Host-session`: base64url of 32 random bytes, `HttpOnly; Secure; SameSite=Lax; Path=/`, 7 days. `token_hash` = hex SHA-256 of the cookie string.
- Every POST needs `Origin` equal to `WALLET_ORIGIN`; missing or different gives `forbidden_origin`.
- Config: `WALLET_RP_ID`, `WALLET_ORIGIN`, `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD`, `wallet.rate-limit.enabled`.
- `*/options` returns `{flowId, publicKey}`; `*/verify` takes `{flowId, credential}` (the browser's `credential.toJSON()`).
- `register/options {handle}`; `register/verify` returns `{handle, recoveryCodes[10]}`.
- `login/options {handle}`; `login/verify` returns `{handle}`.
- `recover/options {handle, code}`; `recover/verify` returns `{handle}`.
- `GET /api/me` returns `{handle, balance}`. `GET /api/recipients/{handle}` returns `{handle}`.
- `POST /api/transfers` with `Idempotency-Key: <uuid>`, body `{to, amount, note?}`, returns 200 `{transfer, balance}`.
- `GET /api/transfers?cursor=` returns `{items, nextCursor}`, newest first, 20 per page, cursor = entry id.
- `transfer` / item: `{id, direction: "in"|"out", counterparty, amount, note, balanceAfter, createdAt}`. The system counterparty is `Nexxo`.

### UI names (Web builds them, browser test uses them)

Field labels `Handle`, `To`, `Amount`, `Note`, `Recovery code`. Buttons `Create account`, `Sign in`, `Use a recovery code`, `I saved my codes`, `Send`, `Review`, `Confirm`, `Sign out`. The balance has `data-testid="balance"` and reads like `$100.00`.

## Task 0: Foundation (one agent, you watching, 40 min)

**Creates:** `AGENTS.md`, `CLAUDE.md` (`@AGENTS.md`), `LICENSE` (MIT), `.gitignore`, `contracts/openapi.yaml`, `api/` (Gradle), `common/`, `api/src/main/resources/db/migration/V1__init.sql`, `web/` (Vite), `api/src/test/java/app/wallet/support/`, `scripts/check-fingerprints.sh`, `.github/workflows/ci.yml`, minimal `Dockerfile`.

**Produces:** the shared contract above, and:
- `TestUsers.create(String handle)` returns `record TestUser(UUID id, String handle, String cookie)` by inserting user and session rows with SQL and calling `WelcomeGrant`.
- A stub `WelcomeGrant` in `ledger/` and a stub security config in `auth/` (permits health and static files); Tasks A and B replace them.
- Gradle task `reconcile` running `app.wallet.ledger.Reconcile`.
- All dependencies from Tech Stack declared now, in `build.gradle.kts` and `web/package.json`.

- [ ] `git init`, save `AGENTS.md` exactly as on the test page with your code, commit it first.
- [ ] Generate the Spring project; confirm the MyBatis starter version supports Boot 4. If it does not, stop and tell the human.
- [ ] Write contract, migration, `common/`, test support, web scaffold.
- [ ] Test `MigrationTest`: updating an `entries` row throws; a transaction whose entries do not sum to 0 fails at commit.
- [ ] Write the fingerprint checker (fails on a missing or wrong hash; skips JSON, lockfiles, images, Gradle wrapper).
- [ ] Verify: `./gradlew test` and `npm run build` pass.
- [ ] Deploy the health check to Cloud Run; `/actuator/health` on the public URL returns `UP`.
- [ ] Log, commit, push.

## Phase 1 (five agents, one worktree each, 90 min)

Each task: write its tests, see them fail, implement, see them pass, run the fingerprint checker, write the agent log, commit.

### Task A: Ledger

**Owns:** `ledger/`, `api/src/main/resources/mapper/ledger/`, `api/src/test/java/app/wallet/ledger/`.
**Produces:** `WelcomeGrant`; `/api/me`, `/api/recipients/{handle}`, `/api/transfers`; `Reconcile` (exit 1 and print the account when balance differs from its entries).

Algorithm: design section 4. `request_hash` = hex SHA-256 of `to|amount|note` (normalised handle, empty note if absent). Welcome key `welcome:<userId>`. A replay returns the first result's `balanceAfter`.

Tests:
- `sendMovesMoneyAndWritesTwoEntries`: 10000 sends 2500; balances 7500 and 12500; entries -2500 and +2500.
- `insufficientFundsLeavesNoTrace`: sending 10001 throws; no transfer row; same key later works with a valid amount.
- `replayReturnsOriginal`: same key and body twice; one transfer; same response.
- `replayWithDifferentBody`: `idempotency_mismatch`.
- `rejectsSelfZeroAndOverLimit`: `invalid_input` for self, `"0"`, `"1000001"`, `"1.5"`, a 141 character note.
- `recipientIsNormalised`: ` Alice ` reaches `alice`.
- `reconcileDetectsDrift`: after changing one balance by SQL, reconcile reports it.

### Task B: Auth

**Owns:** `auth/`, `api/src/main/resources/mapper/auth/`, `api/src/test/java/app/wallet/auth/`.
**Consumes:** `WelcomeGrant`, `AuditLog`.
**Produces:** register, login, recover, logout; session filter setting `CurrentUser`; Origin filter; rate limits (auth 10 per minute per IP, transfers 30 per minute per user **(my call)**).

Rules: challenges last 5 minutes and are single use. User verification required. User, passkey, codes, session and `grantWelcome` commit together. A recovery code is consumed with `UPDATE ... WHERE used_at IS NULL`; recovery deletes the old passkeys and sessions. Audit `register`, `login`, `logout`, `recover`, never with secrets.

Tests:
- `reusedChallengeIsRejected`, `expiredChallengeIsRejected`: `invalid_credentials`.
- `recoveryCodeWorksOnce`: second use gives `invalid_credentials`; only the hash is stored.
- `expiredSessionIsUnauthenticated`; `logoutEndsSession`.
- `wrongOrMissingOriginIsForbidden`.
- `handleIsNormalisedAndUnique`: ` Alice ` after `alice` gives `handle_taken`.
- `failedGrantRollsBackSignup`: grant throws; no user row.
- `eleventhAuthCallIsRateLimited`.

### Task C: Web

**Owns:** `web/src/`.
**Produces:** screens sign up, recovery codes, sign in / recover, home, send with confirm; hash routing; types generated from `contracts/openapi.yaml`; `parseAmountToCents(input: string): string | null`; `formatCents(cents: string): string`.

Rules: trim the input, accept only `^\d{1,5}(\.\d{1,2})?$`, then range check. Create the idempotency key (`crypto.randomUUID()`) when the confirm screen opens and keep it until success or the user edits the transfer. Disable `Confirm` while sending.

Tests (Vitest):
- `parseAmountToCents`: `"12.5"` gives `"1250"`, `" 5 "` gives `"500"`, `"0.01"` gives `"1"`; `"1,000"`, `"12.505"`, `"1e3"`, `"-5"`, `"0"`, `"10000.01"` give `null`.
- `formatCents("123456")` is `$1,234.56`.
- `retryReusesIdempotencyKey`: after a network error, the second request has the same key.
- `cancelledPasskeyShowsRetry`: `NotAllowedError` shows a message; the button stays usable.
- `unauthenticatedReturnsToSignIn`.

### Task D: Acceptance checks

**Owns:** `api/src/test/java/app/wallet/acceptance/`, `e2e/`. **Do not read `ledger/` or `auth/`.** Test through HTTP, the schema and `TestUsers`. Tests may fail until Phase 2.

- `parallelSendsNeverOverdraw`: 50 sends of 1000 from 10000; exactly 10 succeed; balance 0.
- `opposingSendsDoNotDeadlock`: 100 A to B and 100 B to A in parallel; all succeed; total unchanged.
- `sameKeyTwentyTimesMovesOnce`: one transfer row; 20 equal responses.
- `randomSequencesStayBalanced`: 500 random transfers, fixed printed seed; entries sum to 0; each balance equals its entries.
- `ledgerIsAppendOnly`: UPDATE and DELETE fail on all three tables.
- `noFloatingPointInLedger` (ArchUnit).
- `e2e/wallet.spec.ts`: Chromium virtual authenticator; `alice` and `bob` sign up; alice sends 12.50; alice reads `$87.50`, bob `$112.50`; history shows it.

### Task E: Delivery

**Owns:** `Dockerfile`, `compose.yaml`, `.github/`, `scripts/` except the fingerprint checker.

- Multi-stage image: build `web`, copy `dist` into the jar's `static/`, run on a Java 25 runtime as a non-root user, listen on `$PORT`.
- `docker compose up` on a clean clone serves `http://localhost:8080` with Postgres (test in Chrome; Safari rejects `Secure` cookies on http).
- CI: build, tests, browser test, fingerprint check, fail on `parseFloat` in `web/src` or `${` in `api/src/main/resources/mapper`.
- `scripts/deploy.sh`: `gcloud run deploy` in `asia-southeast1`, 1 GiB, startup CPU boost, max 1 instance, secrets from Secret Manager, one proxy hop trusted for the rate limit (`WALLET_PROXY_HOPS=1`). A script run by you, not automatic deploy **(my call, differs from the design: less setup)**.
- Use Neon's direct (not pooled) connection string.

## Task F: Integrate (one agent, 25 min)

- [ ] Merge A, B, C, D, E in that order. Fix failures without weakening any test; report every test change to the human.
- [ ] `./gradlew test`, `npm test`, the browser test and `./gradlew reconcile` pass.
- [ ] Deploy. Log, commit, push.

## Task G: Attack (two fresh agents in parallel, 35 min)

- [ ] G1 money: replay, concurrency, overflow, amount parsing, direct database paths. G2 auth: challenge reuse across flows, recovery abuse, Origin bypass, session fixation, rate limit bypass by forwarded headers, account enumeration.
- [ ] Each finding comes with a failing test. You decide which to fix.
- [ ] You: sign up and send on the live URL from a laptop and a phone.

## Task H: Write-up (30 min)

- [ ] README: what and why, `docker compose up`, decisions, cryptography, trade-offs and what you would add, evals and how to run them, where you stepped in, and that the design and plan were written before the repo began.
- [ ] Check `agent-log/` and history for secrets and private details before the final push.
