<!-- nexxo-fp: e8391c21 -->
- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: fix the findings of the money review (agent-log/20261217-025316-attack-g1-money.md). Approval: the lead session relayed the user's answer "Yes, fix all" to "Fix all 12 findings before the first deploy?", and lifted the rule against changing product code for these findings.
- Files changed: api/src/main/resources/db/migration/V1__init.sql (edited in place, nothing deployed), api/src/main/resources/application.properties (one Jackson line), ledger/Handles.java, ledger/TransferRequest.java, ledger/TransferService.java, api/src/test/java/app/wallet/MigrationTest.java (fixture only), attack/money/AttackBase.java and DatabaseAttackTest.java (helper and exception type only; no assertion changed).
- Checks: `cd api && ./gradlew test` passes (285 tests, including the 13 that failed before); scripts/check-fingerprints.sh passes.
