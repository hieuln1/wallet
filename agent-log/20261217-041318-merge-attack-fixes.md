<!-- nexxo-fp: 7230d51c -->
# Task G: merge the attack review fixes

- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: merge the money and sign-in attack branches (user approved) and recheck everything.
- Files changed: merge commits only; the changes are in the two branches and their agent logs.
- Checked on the merged code: 345 API tests, 0 failures; 34 web tests and build; fingerprint and source checks; the full app on a spare port passed the browser test; reconcile reported all balances match; /actuator, /actuator/health/liveness and /error answer 401 without a session.
- Not checked: Cloud Run behaviour of the forwarded address header (deploy.sh now sets WALLET_PROXY_HOPS=1); whether the production database role could disable the new triggers.
