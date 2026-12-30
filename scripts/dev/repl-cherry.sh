#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

port_file="${root}/.cherry-nrepl-port"
pid_file="${root}/.cherry-nrepl.pid"
harness_pid=""
nrepl_pid=""

cleanup() {
  if [[ -n "$harness_pid" ]] && kill -0 "$harness_pid" 2>/dev/null; then
    kill "$harness_pid" 2>/dev/null || true
  fi
  if [[ -n "$nrepl_pid" ]] && kill -0 "$nrepl_pid" 2>/dev/null; then
    kill "$nrepl_pid" 2>/dev/null || true
  fi
  rm -f "$port_file" "$pid_file"
}
trap cleanup EXIT INT TERM

port="$(node -e 'const net = require("node:net"); const s = net.createServer(); s.listen(0, "127.0.0.1", () => { console.log(s.address().port); s.close(); });')"
printf '%s\n' "$port" >"$port_file"
printf '%s\n' "$$" >"$pid_file"

node "$root/impl/cherry/scripts/dev-harness.mjs" &
harness_pid="$!"

printf 'Cherry nREPL server starting on 127.0.0.1:%s (wrote .cherry-nrepl-port)\n' "$port"
node "$root/node_modules/cherry-cljs/node_cli.js" nrepl-server --port "$port" "$@" &
nrepl_pid="$!"

wait "$nrepl_pid"
