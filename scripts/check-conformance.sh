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

jvm_extra_jars=(
  "$m2/org/clojure/clojure/1.12.0/clojure-1.12.0.jar"
  "$m2/org/clojure/spec.alpha/0.5.238/spec.alpha-0.5.238.jar"
  "$m2/org/clojure/core.specs.alpha/0.4.74/core.specs.alpha-0.4.74.jar"
  "$m2/org/clojure/data.json/2.5.2/data.json-2.5.2.jar"
  "$m2/org/babashka/cli/0.12.92/cli-0.12.92.jar"
  "$m2/babashka/fs/0.5.35/fs-0.5.35.jar"
  "$m2/babashka/process/0.6.27/process-0.6.27.jar"
)

jar_cp=""
for jar in "${required_jars[@]}"; do
  if [ ! -f "$jar" ]; then
    echo "Missing required jar in cljCache: $jar" >&2
    exit 1
  fi
  jar_cp="${jar_cp:+$jar_cp:}$jar"
done

jvm_jar_cp="$jar_cp"
for jar in "${jvm_extra_jars[@]}"; do
  if [ ! -f "$jar" ]; then
    echo "Missing required JVM jar in cljCache: $jar" >&2
    exit 1
  fi
  jvm_jar_cp="${jvm_jar_cp:+$jvm_jar_cp:}$jar"
done

clj_eval_cp="$PWD/spec:$PWD/impl/clj/src:$jar_cp"
clj_test_cp="$PWD/spec:$PWD/impl/clj/src:$PWD/impl/clj/resources:$PWD/impl/clj/test:$jar_cp"
clj_jvm_test_cp="$PWD/spec:$PWD/impl/clj/src:$PWD/impl/clj/resources:$PWD/impl/clj/test:$jvm_jar_cp"
runner_cp="$PWD/spec:$PWD/impl/clj/src:$PWD/conformance/src:$jar_cp"

resolved_host_cmd="${hostTestCmd//@CLJ_TEST_CP@/$clj_test_cp}"
resolved_host_cmd="${resolved_host_cmd//@CLJ_JVM_TEST_CP@/$clj_jvm_test_cp}"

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
  --host-test-cmd "$resolved_host_cmd" \
  "${track_args[@]}" \
  --suite all \
  --trials 200

touch "$out"
