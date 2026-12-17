<!-- nexxo-fp: d4f9edcc -->
# Fix the sign-in attack findings

- Tool and model: Claude Code / Claude Sonnet 5.5
- Approval: the lead session relayed the user's answer "Yes, fix all" to "Fix all 12 findings before the first deploy?". That lifted the no-product-code rule for the six findings of the attack review, on branch `attack-g2-auth`.
- Changes:
  - Rate limit keyed on a forged `X-Forwarded-For`: Tomcat's native forwarded-header handling is removed (`server.forward-headers-strategy`), and `RateLimitFilter` now takes the client address as the socket peer, or, with `wallet.rate-limit.proxy-hops=N`, the Nth entry from the right of `X-Forwarded-For`. Default 0 (header ignored): compose and tests. `scripts/deploy.sh` sets `WALLET_PROXY_HOPS=1` for Cloud Run, whose front end appends the caller's address last.
  - Login options handed out credential ids and told known from unknown handles: unknown handles now get one made-up credential id (HMAC of the handle, per-process key). Real users still receive their real ids.
  - Extra actuator pages and `GET /error`: `SecurityConfig` denies `/actuator/**` other than health, and `/error` for ordinary requests (error dispatches still work).
  - Non-standard 415 body: `ApiErrorHandler` answers 415, 406 and 405 with the standard error body.
- Test change: `RateLimitAttackTest.forgedXForwardedForCanUseUpAnotherClientsBucket` could not stay as written, since with the header ignored every test request is the same client. Its intent (one client cannot spend another's bucket) moved to `ProxiedRateLimitAttackTest` (one trusted proxy hop), with two more tests there. No assertion was loosened.
- Files: auth/ (`AuthService`, `RateLimitFilter`, `SecurityConfig`, `Secrets`, `WebAuthn`), `common/ApiErrorHandler.java`, `application.properties`, `scripts/deploy.sh`, `docs/2026-12-16-wallet-plan.md`, attack tests.
- Checks: `cd api && ./gradlew test` and `scripts/check-fingerprints.sh`. The browser test was not run (see report).
