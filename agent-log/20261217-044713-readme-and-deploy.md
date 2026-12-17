<!-- nexxo-fp: af5d7692 -->
# README and first deploy

- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: write README.md; deploy to Cloud Run with Neon (user approved the deploy).
- Files changed: README.md, this log.
- Checked: live /actuator/health is UP; the migration ran on Neon; /actuator and /error answer 401; 14 sign-in calls with changing forged X-Forwarded-For got 200 x10 then 429 x4.
- Not checked: a real passkey or phone by hand.
