#!/usr/bin/env bash
set -euo pipefail

root="$(git rev-parse --show-toplevel)"
cd "$root"

if [[ ! -f "$root/impl/clj/shadow-cljs.edn" ]]; then
  printf 'impl/clj/shadow-cljs.edn is missing in %s.\n' "$root" >&2
  exit 1
fi

http_port="${DTG_CLJS_HTTP_PORT:-}"
if [[ -z "$http_port" ]]; then
  http_port="$(bb --config /dev/null -e '(with-open [s (java.net.ServerSocket. 0)] (println (.getLocalPort s)))')"
fi

node "$root/impl/clj/scripts/stage_assets.mjs" --dev-www "$root/dist/clj/dev-www"

mkdir -p "$root/.shadow-cljs"
if [[ ! -e "$root/.nrepl-port" ]]; then
  ln -s .shadow-cljs/nrepl.port "$root/.nrepl-port"
fi

export SHADOW_CLJS
SHADOW_CLJS="$(<"$root/impl/clj/shadow-cljs.edn")"

printf 'Replicant console workbench harness: http://localhost:%s/console.html\n' "$http_port"

exec npx shadow-cljs \
  --config-merge "{:dev-http {${http_port} \"dist/clj/dev-www\"}}" \
  watch service-worker console "$@"
