#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

mode="${1:---fast}"

case "$mode" in
--fast)
  exec bb run conformance \
    --repo-root "$root" \
    --eval-track "ts=node impl/ts/scripts/eval-core.ts" \
    --eval-track "clj=bb -m dtg.eval-core" \
    --eval-track "cherry=node impl/cherry/scripts/eval-core.mjs" \
    --suite differential \
    --trials "${DTG_TEST_TRIALS:-50}"
  ;;
--all)
  pkg_dir="${2:-}"
  if [[ -z "$pkg_dir" ]]; then
    pkg_dir="$(nix build "$root#ts" --no-link --print-out-paths)"
  fi
  exec bb run conformance \
    --package-dir "$pkg_dir" \
    --repo-root "$root" \
    --host-test-cmd "node impl/ts/tests/helpers/launch-host.ts" \
    --eval-track "ts=node impl/ts/scripts/eval-core.ts" \
    --eval-track "clj=bb -m dtg.eval-core" \
    --eval-track "cherry=node impl/cherry/scripts/eval-core.mjs" \
    --suite all \
    --trials "${DTG_TEST_TRIALS:-200}"
  ;;
*)
  exec bb run conformance "$@"
  ;;
esac
