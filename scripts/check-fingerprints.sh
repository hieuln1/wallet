#!/usr/bin/env bash
# nexxo-fp: 9ecc93a6
# Checks the nexxo-fp line of every file in the repository. With --fix, writes it.
set -euo pipefail
{ # read the whole script before --fix can rewrite it
cd "$(git rev-parse --show-toplevel)"
code=$(sed -n 's/^Candidate code: \([0-9]\{16\}\).*/\1/p' AGENTS.md)
[ -n "$code" ] || { echo "no candidate code in AGENTS.md"; exit 2; }
fix=${1:-}
bad=0
while IFS= read -r f; do
  [ -f "$f" ] || continue
  case "$f" in
    *.json|*.lock|*.jar|*.png|*.jpg|*.ico|LICENSE) continue ;;
    *.md|*.html|*.xml|*.svg) open='<!-- ' close=' -->' ;;
    *.java|*.ts|*.tsx|*.js|*.kts) open='// ' close='' ;;
    *.css) open='/* ' close=' */' ;;
    *.sql) open='-- ' close='' ;;
    *.bat) open='@rem ' close='' ;;
    *) open='# ' close='' ;;
  esac
  hash=$(printf '%s' "$code:$f" | shasum -a 256 | cut -c1-8)
  want="${open}nexxo-fp: ${hash}${close}"
  n=1; if [ "$(head -c 2 "$f")" = '#!' ]; then n=2; fi
  have=$(sed -n "${n}p" "$f" | tr -d '\r')
  [ "$have" = "$want" ] && continue
  if [ "$fix" = "--fix" ]; then
    tmp=$(mktemp)
    { [ "$n" = 2 ] && head -n 1 "$f"
      printf '%s\n' "$want"
      case "$have" in *nexxo-fp:*) tail -n +$((n+1)) "$f" ;; *) tail -n +$n "$f" ;; esac
    } > "$tmp"
    cat "$tmp" > "$f"; rm "$tmp"
  else
    echo "bad fingerprint: $f"; bad=1
  fi
done < <(git ls-files --cached --others --exclude-standard)
exit $bad
}
