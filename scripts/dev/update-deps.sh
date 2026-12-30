#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

store_dir="${NIX_STORE_DIR:-/nix/store}"

deps-lock --bb

if [[ -L "$root/node_modules" ]]; then
  target="$(readlink -f "$root/node_modules")"
  if [[ "$target" == "${store_dir}"/* ]]; then
    rm "$root/node_modules"
  fi
fi

npm install --package-lock-only
