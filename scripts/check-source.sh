#!/usr/bin/env bash
# nexxo-fp: ffe994cb
# Fails on parseFloat in the web sources (money is never a float) and on ${ in
# MyBatis mappers (text substitution, which allows SQL injection).
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
bad=0
ban() { # pattern, directory, message
  [ -d "$2" ] || return 0
  local status=0
  grep -rnF -- "$1" "$2" || status=$?
  case $status in
    0) echo "$3"; bad=1 ;;
    1) ;;
    *) exit "$status" ;;
  esac
}
ban 'parseFloat' web/src 'parseFloat is banned in web/src'
ban '${' api/src/main/resources/mapper '${} is banned in mappers; use #{}'
exit $bad
