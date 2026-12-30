#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

if [[ -d "$root/node_modules" ]]; then
  npm run typecheck
else
  printf 'Skipping npm run typecheck: node_modules is not installed in %s.\n' "$root" >&2
fi

kondo_targets=(deps.edn bb.edn)
for dir in conformance impl/clj impl/cherry; do
  if [[ -d "$root/$dir" ]]; then
    kondo_targets+=("$dir")
  fi
done

clj-kondo --repro --lint "${kondo_targets[@]}"
bb --config /dev/null -cp "$root/impl/clj/test" -m dtg.never-focus-test "$root"
