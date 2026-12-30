#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

port_file="${root}/.bb-nrepl-port"
pid_file="${root}/.bb-nrepl.pid"

cleanup() {
  rm -f "$port_file" "$pid_file"
}
trap cleanup EXIT INT TERM

port="$(bb -e '(let [s (java.net.ServerSocket. 0)] (try (.getLocalPort s) (finally (.close s))))')"
printf '%s\n' "$port" >"$port_file"
printf '%s\n' "$$" >"$pid_file"
printf 'Babashka nREPL server starting on 127.0.0.1:%s (wrote .bb-nrepl-port)\n' "$port"

bb nrepl-server "127.0.0.1:${port}" "$@"
