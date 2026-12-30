#!/usr/bin/env bash
# Offline Babashka conformance check runner executed by checks.conformance-*.
set -eu

cp -R "$src" source
chmod -R u+w source
cd source
ln -s "$nodeModules" node_modules
export HOME="$TMPDIR/home"
mkdir -p "$HOME"

test_check_jar="$cljCache/.m2/repository/org/clojure/test.check/1.1.3/test.check-1.1.3.jar"
if [ ! -f "$test_check_jar" ]; then
  echo "Missing test.check jar in cljCache: $test_check_jar" >&2
  exit 1
fi

bb --config /dev/null \
  -cp "$PWD/spec:$PWD/conformance/src:$test_check_jar" \
  -m dtg.conformance.runner \
  --package-dir "$package" \
  --repo-root "$PWD" \
  --host-test-cmd "$hostTestCmd" \
  --eval-track "$evalTrack" \
  --suite all \
  --trials 200

touch "$out"
