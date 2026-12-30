#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

if [[ ! -f "$root/shadow-cljs.edn" ]]; then
  printf 'shadow-cljs.edn is not yet present; repl-cljs activates in Domain 04.\n' >&2
  exit 1
fi

exec npx shadow-cljs watch service-worker console "$@"
