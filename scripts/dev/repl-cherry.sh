#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

if [[ ! -d "$root/impl/cherry" ]]; then
  printf 'impl/cherry is not yet present; repl-cherry activates in Domain 05.\n' >&2
  exit 1
fi

port_file="${root}/.cherry-nrepl-port"
pid_file="${root}/.cherry-nrepl.pid"

cleanup() {
  rm -f "$port_file" "$pid_file"
}
trap cleanup EXIT INT TERM

port="$(node -e 'const net = require("node:net"); const s = net.createServer(); s.listen(0, "127.0.0.1", () => { console.log(s.address().port); s.close(); });')"
printf '%s\n' "$port" >"$port_file"
printf '%s\n' "$$" >"$pid_file"
printf 'Cherry nREPL server starting on 127.0.0.1:%s (wrote .cherry-nrepl-port)\n' "$port"

npx cherry nrepl-server --port "$port" "$@"
