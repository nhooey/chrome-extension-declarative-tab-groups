#!/usr/bin/env bash
# Offline Babashka conformance check runner executed by checks.conformance-*.
set -eu

cp -R "$src" source
chmod -R u+w source
cd source
ln -s "$nodeModules" node_modules
export HOME="$TMPDIR/home"
mkdir -p "$HOME"

m2="$cljCache/.m2/repository"
required_jars=(
  "$m2/org/clojure/test.check/1.1.3/test.check-1.1.3.jar"
  "$m2/metosin/malli/0.20.4/malli-0.20.4.jar"
  "$m2/fipp/fipp/0.6.29/fipp-0.6.29.jar"
  "$m2/org/clojure/core.rrb-vector/0.1.2/core.rrb-vector-0.1.2.jar"
  "$m2/mvxcvi/arrangement/2.1.0/arrangement-2.1.0.jar"
  "$m2/borkdude/dynaload/0.3.5/dynaload-0.3.5.jar"
  "$m2/borkdude/edamame/1.6.44/edamame-1.6.44.jar"
)

jar_cp=""
for jar in "${required_jars[@]}"; do
  if [ ! -f "$jar" ]; then
    echo "Missing required jar in cljCache: $jar" >&2
    exit 1
  fi
  jar_cp="${jar_cp:+$jar_cp:}$jar"
done

clj_eval_cp="$PWD/spec:$PWD/impl/clj/src:$jar_cp"
runner_cp="$PWD/spec:$PWD/impl/clj/src:$PWD/conformance/src:$jar_cp"

track_args=()
while IFS= read -r raw_track; do
  if [ -n "$raw_track" ]; then
    resolved="${raw_track//@CLJ_EVAL_CP@/$clj_eval_cp}"
    track_args+=("--eval-track" "$resolved")
  fi
done <<<"$evalTracks"

bb --config /dev/null \
  -cp "$runner_cp" \
  -m dtg.conformance.runner \
  --package-dir "$package" \
  --repo-root "$PWD" \
  --host-test-cmd "$hostTestCmd" \
  "${track_args[@]}" \
  --suite all \
  --trials 200

touch "$out"
