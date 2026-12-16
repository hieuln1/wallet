<!-- nexxo-fp: 7185d5ce -->
# Task D: acceptance checks

- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: Task D of docs/2026-12-16-wallet-plan.md, plus the auth and rate limit checks of design sections 5 and 7. Written from the spec, contract and migration; ledger/, auth/ and other branches were not read.
- Files changed: api/src/test/java/app/wallet/acceptance/, e2e/
- Checks:
  - The tests compile. Against the Task 0 stubs, 36 of 39 fail because the stub security answers 403; the fixture check and the two ArchUnit tests pass.
  - SoftwarePasskey is accepted by the Yubico library (SoftwarePasskeyTest), and an impostor key or missing user verification is rejected.
  - The SQL helpers ran against real Postgres with hand-inserted rows in a temporary test, including detecting a drifted balance; the test was then removed.
  - The browser spec type-checks, fails with no app running, and passes against a throwaway fake app (not committed).
  - scripts/check-fingerprints.sh passes.
- Not checked: the HTTP assertions have never run against a real implementation.
