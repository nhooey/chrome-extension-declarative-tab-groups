---
state: implemented
needs:
  - process-black-box-conformance-runner
  - generative-differential-core-harness
---

# Clojure conformance suite

Owns the single language-agnostic Babashka black-box conformance runner and `org.clojure/test.check` generative differential fuzzer (`conformance/`) that hold every implementation track (`ts`, `clj`, `clj-native`, `cherry`) to 100% behavioral equivalence.

## Desired state

- `conformance/` runs black-box process tests against any built package directory (`bin/declarative-tab-groups`, `libexec/declarative-tab-groups-host`, `share/declarative-tab-groups/...`), covering CLI flags/exit codes, Unix-socket discovery, `review-queue` EDN/JSON, `install`/`uninstall --dry-run`, native-host 4-byte framing, request ordering, 1 MB line limits, `0700` socket permissions, atomic claim-socket races, `unsupported-browser` refusal, MV3 bundle hygiene, isolated `node:vm` `hasUnsubmittedForm` execution, `docs/protocol.md` JSON blocks, and `README.md` shell examples.
- `conformance/` runs `spec/vectors/*.json` and `org.clojure/test.check` generative property suites across all active tracks' `eval-core` NDJSON harnesses simultaneously, failing on any structural mismatch between tracks.
- Every conformance suite can be invoked either interactively from a warm `repl-bb` / `repl-nrepl` session in milliseconds or offline inside `nix flake check`.

### Check

- `checks.conformance-ts` passes 100% offline in `nix flake check` against `packages.ts` before any Clojure track lands.
- Introducing a deliberate 1-character status or skip-reason divergence in an `eval-core` harness causes the differential `test.check` runner to shrink and report the minimal failing input.

## Scope boundaries

### Non-Goals

- Static `never-focus` AST/type checks or async fake-Chrome retry-timer unit tests, which remain small track-local white-box checks.

## Leaf split

- `01 Process black-box conformance runner.md`: Babashka `clojure.test` suites exercising built CLI binaries, native-messaging host processes over `AF_UNIX` + framed stdio, unpacked extension bundles, and Markdown documentation examples.
- `02 Generative differential core harness.md`: `spec/vectors/*.json` runner and `org.clojure/test.check` generators/shrinking driving multi-track `eval-core` NDJSON workers in lockstep, wired into `nix flake check`.
