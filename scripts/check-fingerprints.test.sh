#!/usr/bin/env bash
# nexxo-fp: 5eae7389
set -u
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
cd "$tmp" && git init -q .
printf 'Candidate code: 1234567812345670\n' > AGENTS.md
fail(){ echo "FAIL: $1"; exit 1; }
printf 'class A {}\n' > A.java
printf '#!/bin/sh\necho hi\n' > run.sh
printf '{}\n' > x.json
"$here/check-fingerprints.sh" >/dev/null 2>&1 && fail "missing fingerprint accepted"
"$here/check-fingerprints.sh" --fix >/dev/null || fail "fix failed"
"$here/check-fingerprints.sh" >/dev/null || fail "fixed files rejected"
[ "$(head -1 A.java)" = "// nexxo-fp: $(printf '%s' 1234567812345670:A.java | shasum -a 256 | cut -c1-8)" ] || fail "wrong header"
[ "$(head -1 run.sh)" = '#!/bin/sh' ] || fail "shebang moved"
[ "$(cat x.json)" = '{}' ] || fail "json touched"
mv A.java B.java
"$here/check-fingerprints.sh" >/dev/null 2>&1 && fail "stale hash accepted"
# --fix must survive rewriting the checker itself
mkdir scripts && sed '2{/^# nexxo-fp: /d;}' "$here/check-fingerprints.sh" > scripts/self.sh && chmod +x scripts/self.sh
printf 'x: 1\n' > z.yaml
out=$(scripts/self.sh --fix 2>&1) || fail "self fix failed: $out"
[ -z "$out" ] || fail "self fix printed: $out"
scripts/self.sh >/dev/null || fail "self fix incomplete"
echo PASS
