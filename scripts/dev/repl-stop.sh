#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"

stop_pid() {
  local pid="$1"
  if [[ "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      if ! kill -0 "$pid" 2>/dev/null; then
        return 0
      fi
      sleep 0.1
    done
    kill -KILL "$pid" 2>/dev/null || true
  fi
}

stop_port_file() {
  local file="$1"
  if [[ -f "$file" ]]; then
    local port
    port="$(tr -d '[:space:]' <"$file")"
    if [[ "$port" =~ ^[0-9]+$ ]]; then
      while IFS= read -r pid; do
        stop_pid "$pid"
      done < <(lsof -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null || true)
    fi
    rm -f "$file"
  fi
}

for pid_file in "$root/.bb-nrepl.pid" "$root/.cherry-nrepl.pid"; do
  if [[ -f "$pid_file" ]]; then
    pid="$(tr -d '[:space:]' <"$pid_file")"
    stop_pid "$pid"
    rm -f "$pid_file"
  fi
done

for port_file in "$root/.nrepl-port" "$root/.bb-nrepl-port" "$root/.cherry-nrepl-port"; do
  stop_port_file "$port_file"
done

printf 'Stopped worktree-local REPL servers in %s.\n' "$root"
