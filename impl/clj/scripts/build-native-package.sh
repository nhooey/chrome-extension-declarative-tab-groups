#!/usr/bin/env bash
# Offline Nix builder assembling `packages.clj-native` (GraalVM multicall
# native-image binary paired with the shared `shadow-cljs` extension).
set -euo pipefail

export HOME="$TMPDIR/home"
mkdir -p "$HOME"

m2="$cljCache/.m2/repository"
required_jars=(
  "$m2/metosin/malli/0.20.4/malli-0.20.4.jar"
  "$m2/fipp/fipp/0.6.29/fipp-0.6.29.jar"
  "$m2/org/clojure/core.rrb-vector/0.1.2/core.rrb-vector-0.1.2.jar"
  "$m2/mvxcvi/arrangement/2.1.0/arrangement-2.1.0.jar"
  "$m2/borkdude/dynaload/0.3.5/dynaload-0.3.5.jar"
  "$m2/borkdude/edamame/1.6.44/edamame-1.6.44.jar"
)

jar_cp=""
for jar in "${required_jars[@]}"; do
  if [[ ! -f "$jar" ]]; then
    printf 'Missing required jar in cljCache: %s\n' "$jar" >&2
    exit 1
  fi
  jar_cp="${jar_cp:+$jar_cp:}$jar"
done

script_cp="$src/spec:$src/impl/clj/src:$src/impl/clj/resources:$src/impl/clj/scripts:$jar_cp"

"$bbBin" --config /dev/null \
  -cp "$script_cp" \
  -m package \
  --out "$out" \
  --program "$nativeProgram" \
  --extension-dir "$extensionDir"
