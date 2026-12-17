<!-- nexxo-fp: effffa0b -->
# Fix: a send retried after a page reload could be paid twice

- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: the user asked to fix the double payment risk named in the web agent's report, using the idempotency key.
- Cause: the key of an unconfirmed send lived only in memory, so a reload lost it and the next Confirm created a new key.
- Change: the submitted send (with its key) is saved in localStorage before the request leaves, cleared when the server confirms. After a reload the send screen shows a notice and fills the form; Review and Confirm unchanged reuses the key. Editing the transfer gives a new key.
- Files changed: web/src/pending.ts (new), web/src/App.tsx, web/src/screens/Send.tsx, web/src/App.test.tsx
- Checks: two new reload tests failed first, then passed; 34 web tests, build and lint pass; 89 API tests pass; browser test and reconcile pass on the rebuilt app (run on port 18080, because the user's own stack held 8080).
- Left open: the saved send is cleared on sign out; a different browser or a cleared storage still loses the key. Sending again while the history shows the first one worked is the user's call.
