<!-- nexxo-fp: 473057ca -->
# Wallet

A small peer-to-peer wallet. People sign up with a passkey, get $100.00 of play money, and send money to each other by handle. Every transfer is a double-entry ledger record.

**Live:** https://wallet-773172141272.asia-southeast1.run.app (Cloud Run, Singapore, with a Neon Postgres database). Passkeys are tied to this exact address.

## Run it

```bash
docker compose up --build
```

Then open http://localhost:8080. If you changed the database schema since a previous run, reset it with `docker compose down -v`.

Tests:

```bash
cd api && ./gradlew test      # API and attack tests (needs Docker for Testcontainers)
cd web && npm ci && npm test  # web tests
scripts/check-fingerprints.sh && scripts/check-source.sh
```

The browser test (`e2e/`, Playwright) runs two sign-ups and one send against the Compose build. CI runs everything.

## Try it by hand

Use the live address above, or http://localhost:8080 after `docker compose up --build`. You need a browser with passkey support (Touch ID, Windows Hello, a phone or a security key). Use the exact address, because a passkey is tied to it.

1. **Sign up.** Choose a handle (3 to 20 letters, digits or underscores) and create a passkey. You get $100.00 and 10 recovery codes. Copy the codes, because they are shown once.
2. **Second user.** In a private window, sign up with another handle.
3. **Send money.** From the first user, send $12.50 to the second with a note. Both balances and both histories should change at once: $87.50 and $112.50.
4. **Refusals.** Try more than your balance, $0, a note over 140 characters, and your own handle. Each should be refused with a clear message and no balance change.
5. **Paying twice.** Send, then reload the page before the answer arrives and send again. The page keeps the same idempotency key, so only one transfer exists.
6. **Sign out and in** with the passkey. Then try **recovery**: on the sign-in screen enter your handle and one recovery code, and create a new passkey. The old passkeys and sessions stop working, and that code cannot be used again.
7. **Rate limit.** Ten sign-in calls in a minute from one address are allowed, and the eleventh gets 429.

Check the ledger yourself (local Compose only). Every balance should equal the sum of its entries, so this query returns no rows:

```bash
docker compose exec db psql -U wallet -d wallet -c "select a.id, a.balance, coalesce(sum(e.amount),0) as entries from accounts a left join entries e on e.account_id = a.id group by a.id having a.balance <> coalesce(sum(e.amount),0)"
```

Concurrency and money rules are covered by `ConcurrencyTest` and `MoneyAcceptanceTest`:

```bash
cd api && ./gradlew test --tests 'app.wallet.ledger.ConcurrencyTest' --tests 'app.wallet.acceptance.MoneyAcceptanceTest'
```

## Scope

- Sign up and sign in with a passkey (WebAuthn). Ten one-time recovery codes are shown once.
- Balance, send by handle with an optional note (140 characters), history.
- USD only, whole cents. A transfer is 1 to 1,000,000 cents.
- Out of scope: real money, cards, bank links, multiple currencies, email, admin screens.

## Design decisions

- **Stack:** Java 25 and Spring Boot 4.1, MyBatis (no JPA) with Flyway migrations, PostgreSQL. React, TypeScript and Vite on the front. The API contract is `contracts/openapi.yaml`, and the web client types are generated from it.
- **Money is integer cents** everywhere (`bigint`, `long` with `Math.addExact`, a digit string in JSON). No floats.
- **Double-entry ledger.** A transfer has exactly two entries, minus on one account and plus on the other. Only the system account may go negative, and it funds the welcome grant.
- **The database enforces the rules, not just the code.** Triggers make `transfers`, `entries` and `audit_events` append-only, check each entry against its transfer and the running balance, and allow one welcome grant per user.
- **No double spending.** Accounts are locked in id order with `FOR NO KEY UPDATE`. My first design said `FOR UPDATE`, which deadlocked under the concurrency test, so I changed it and the design doc.
- **No paying twice.** Every send carries an `Idempotency-Key` (a UUID). Repeating it returns the first result, and a different body under the same key is refused. The web app keeps the key of an unconfirmed send across reloads.
- **A reconcile task** (`./gradlew reconcile`) checks that every balance equals the sum of its entries.

## Security notes

- Passkeys only, so there is no password to steal. Recovery codes are 128-bit random values stored as SHA-256 hashes, and using one deletes the old passkeys and sessions.
- Session cookie `__Host-session` (HttpOnly, Secure, SameSite=Lax, 7 days). Only the hash of the cookie is stored.
- Every POST needs an `Origin` equal to the configured origin. Challenges are single use and expire.
- Rate limits: 10 sign-in calls a minute per client address, and 30 transfers a minute per user. Behind Cloud Run the client address is the Nth entry from the right of `X-Forwarded-For` (`WALLET_PROXY_HOPS=1`), so a forged header does not help. I checked this on the live app: after 10 calls with changing forged headers, the 11th to 14th got 429.
- Handles are ASCII only, so look-alike characters such as the Kelvin sign cannot reach another user's account.
- SQL uses `#{}` parameters only, and CI rejects `${`. Only `/actuator/health` is public.

## Trade-offs and what I would add

- Expired challenges and sessions are never deleted, and recovery codes cannot be regenerated.
- Logout is not rate limited.
- Login options still show an existing user's credential ids to anyone who asks. Unknown handles get a made-up id, so existence is hidden, but a determined caller can still collect real ids. Discoverable passkeys would avoid this.
- The app uses the Neon owner role. A separate limited role would be safer, and I have not tested whether the production role could switch the new triggers off.
- A pending send is kept in the browser's local storage. A different browser or cleared storage loses its key.
- The deployment is one Cloud Run instance. Scaling out needs the in-memory rate limits to move into shared storage.
- I have not tried a physical security key by hand, only a software authenticator in tests and a browser test.

## Tests and checks

- API: 345 tests, including a concurrency test, money acceptance tests, and two adversarial suites (`attack/money`, `attack/auth`) written to break the app.
- Web: 34 tests. Browser: one Playwright test through the Docker build.
- `scripts/check-fingerprints.sh` and `scripts/check-source.sh` run in CI.

## How this was built, and where I stepped in

The design (`docs/2026-12-16-wallet-design.md`) and the plan (`docs/2026-12-16-wallet-plan.md`) were written before the repository began. Five AI agents then built the ledger, sign-in, web app, checks and delivery in parallel, each in its own worktree. Every agent wrote a log in `agent-log/`, and every file carries a fingerprint, as `AGENTS.md` requires.

Where I decided or fixed things myself:

1. Chose the topic, the stack (Java, MyBatis, React) and the hosting, and approved the design before any code.
2. Approved two changes to frozen files: a fixture in `MigrationTest`, and a Jackson dependency for the sign-in code.
3. The lock design deadlocked in testing, which led to `FOR NO KEY UPDATE`.
4. The first merge failed 14 tests: ledger tests lacked the `Origin` header that sign-in now requires, and an audit test did not expect the welcome grant. I fixed the tests and made none weaker.
5. Found that a reload could pay twice, and had it fixed with a stored idempotency key.
6. CI failed once when Maven Central rate-limited the Docker build, and the build now retries.
7. Two attack agents tried to break the app. Neither could create, lose or double-pay money or take over an account. They found 12 smaller gaps, and I had them all fixed with tests.

## License

MIT.
