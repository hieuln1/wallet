<!-- nexxo-fp: ed61986d -->
# Fix: Kelvin sign accepted as the letter k in auth handles

- Tool and model: Claude Code / Claude Sonnet 5.5
- Approval: the lead session relayed the user's "Yes, fix all" for this extra finding.
- Task: `AuthService.normalise` lower-cased before checking, so U+212A became `k` and a look-alike handle acted as the plain one. Same rule as the ledger fix: trim, refuse non-ASCII, lower-case, then `[a-z0-9_]{3,20}`.
- Files: `api/src/main/java/app/wallet/auth/AuthService.java`; test `LeakAndHandleAttackTest.theKelvinSignIsNotTheLetterK` replaces `theKelvinSignFoldsToPlainKAndNeverMakesASecondAccount`, which asserted the old behaviour that is now intentionally gone.
- Checks: the new test failed before the fix and passes after; full `./gradlew test` and `scripts/check-fingerprints.sh` (see commit).
