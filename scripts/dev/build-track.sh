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
clj | clj-native)
  if [[ ! -d "$root/impl/clj" ]]; then
    printf 'Track %s is not yet implemented under impl/clj.\n' "$track" >&2
    exit 1
  fi
  nix build "$root#$track" "$@"
  ;;
cherry)
  if [[ ! -d "$root/impl/cherry" ]]; then
    printf 'Track %s is not yet implemented under impl/cherry.\n' "$track" >&2
    exit 1
  fi
  nix build "$root#$track" "$@"
  ;;
*)
  printf 'usage: build-track.sh <ts|clj|clj-native|cherry>\n' >&2
  exit 2
  ;;
esac
