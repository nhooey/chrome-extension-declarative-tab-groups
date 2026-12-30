#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
track="${1:-ts}"
if [[ $# -gt 0 ]]; then
  shift
fi

case "$track" in
ts)
  npm --prefix "$root" run build "$@"
  ;;
clj | clj-native | cherry)
  nix build "$root#$track" "$@"
  ;;
*)
  printf 'usage: build-track.sh <ts|clj|clj-native|cherry>\n' >&2
  exit 2
  ;;
esac
