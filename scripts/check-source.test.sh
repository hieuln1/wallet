#!/usr/bin/env bash
# nexxo-fp: c6c18b88
set -u
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
cd "$tmp" && git init -q .
fail(){ echo "FAIL: $1"; exit 1; }
run(){ "$here/check-source.sh" >/dev/null 2>&1; }
run || fail "empty repo rejected"
mkdir -p web/src api/src/main/resources/mapper/ledger
echo 'const a = BigInt("1")' > web/src/a.ts
echo '<select>#{id}</select>' > api/src/main/resources/mapper/ledger/a.xml
run || fail "clean sources rejected"
echo 'const b = parseFloat("1")' > web/src/b.ts
run && fail "parseFloat accepted"
rm web/src/b.ts
echo '<select>order by ${col}</select>' > api/src/main/resources/mapper/ledger/b.xml
run && fail '${} accepted'
echo PASS
