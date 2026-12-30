#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
mode="${1:---fast}"

if [[ -d "$root/conformance" ]]; then
  cd "$root"
  exec bb run conformance "$mode" "${@:2}"
fi

case "$mode" in
--fast | --all | ts)
  npm --prefix "$root" test
  ;;
*)
  printf 'Conformance suite not yet present under conformance/; only --fast, --all, and ts are currently runnable.\n' >&2
  exit 1
  ;;
esac
