#!/usr/bin/env bash
# Offline Nix builder producing the unpacked MV3 extension (`manifest.json`,
# `service-worker.js`, `console.html`, `console.css`, `console.js`) via Squint,
# `shadow-cljs release` (`:target :esm`, `:optimizations :advanced`), and esbuild.
set -euo pipefail

cp -R "$src" source
chmod -R u+w source
cd source
ln -s "$nodeModules" node_modules

export HOME="$TMPDIR/home"
mkdir -p "$HOME/.m2" "$HOME/.gitlibs"
ln -s "$cljCache/.m2/repository" "$HOME/.m2/repository"
ln -s "$cljCache/.gitlibs/libs" "$HOME/.gitlibs/libs"
ln -s "$cljCache/.gitlibs/_repos" "$HOME/.gitlibs/_repos"
ln -s "$cljCache/.clojure" "$HOME/.clojure"

export JAVA_TOOL_OPTIONS="-Duser.home=$HOME"
export CLJ_CONFIG="$HOME/.clojure"
export CLJ_CACHE="$TMPDIR/cp_cache"
export GITLIBS="$HOME/.gitlibs"

node impl/clj/scripts/stage_assets.mjs --prepare

export SHADOW_CLJS
SHADOW_CLJS="$(cat impl/clj/shadow-cljs.edn)"
clojure -M:cljs -m shadow.cljs.devtools.cli release service-worker console

node impl/clj/scripts/stage_assets.mjs --finalize-release "$out"
