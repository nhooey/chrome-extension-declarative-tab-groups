#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
track="${1:-ts}"

case "$track" in
ts)
  npm --prefix "$root" run build
  ;;
clj | clj-native | cherry)
  if [[ ! -d "$root/impl/$track" && "$track" != "clj-native" ]]; then
    printf 'Track %s is not yet implemented under impl/%s.\n' "$track" "$track" >&2
    exit 1
  fi
  nix build "$root#$track"
  ;;
*)
  printf 'usage: build-track.sh <ts|clj|clj-native|cherry>\n' >&2
  exit 2
  ;;
esac
