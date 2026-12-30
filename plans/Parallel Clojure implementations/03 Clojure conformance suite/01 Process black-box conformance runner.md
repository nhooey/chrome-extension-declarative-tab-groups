---
state: implemented
needs:
  - modularize-typescript-track-and-eval-shim
  - worktree-warm-repls-and-devshell-commands
touches:
  - conformance/
  - bb.edn
  - scripts/dev/conformance.sh
observed-commit: 90c1f2b
---

# Process black-box conformance runner

## Observed state

End-to-end CLI, native-host, bundle, host-manifest, `docs/protocol.md`, and `README.md` checks exist only as TypeScript `node --test` files coupled to `impl/ts/` internals.

## Desired state

- `conformance/src/dtg/conformance/` implements pure-black-box `clojure.test` suites parameterized solely by a package root (`--package-dir <path>`):
  - **`cli_test.clj`:** binds a temporary `AF_UNIX` `ServerSocketChannel`, runs `bin/declarative-tab-groups` for `query`, `apply` (`--from -`, `--from <file>`, `--dry-run`, `--mode`, `--on-mismatch`, exit `3` on `unsubmitted-form`), `status`, `review-queue` (EDN and JSON), `install`/`uninstall --dry-run`, `--help`/`--version`, usage errors (exit `2`), and `not-connected` (exit `4`).
  - **`host_test.clj`:** spawns `libexec/declarative-tab-groups-host` with 4-byte native-endian framed stdio, testing `unsupported-browser` refusal outside Chrome/Brave, socket permissions (`0700` dir, symlink refusal), out-of-order extension responses delivered in FIFO client order, 1 MB line bound, 3-way concurrent claim-socket startup, stale-socket takeover, and `SIGTERM` socket cleanup.
  - **`bundle_and_docs_test.clj`:** validates the 5-file unpacked extension layout, host manifest (`allowed_origins`, `path`), zero inline `<script>`, zero `eval`/`new Function`, zero external URLs in `console.css`, zero UI imports in `service-worker.js`, `hasUnsubmittedForm` in `node:vm`, every fenced `json` example in `docs/protocol.md`, and every `sh` command in `README.md`.

### Check

- `conformance --package-dir "$(nix build .#ts --print-out-paths)"` passes all CLI, host, bundle, and documentation assertions in under 5 seconds.
- Evaluating `(clojure.test/run-tests 'dtg.conformance.cli-test)` inside `repl-bb` completes in sub-second time against a local build.

## Transition

1. Create `conformance/src/dtg/conformance/{unix_socket,framing,cli_test,host_test,bundle_and_docs_test,runner}.clj` using Babashka's built-in Java NIO `UnixDomainSocketAddress`, `babashka.process`, `babashka.fs`, `cheshire.core`, and `clojure.edn`.
2. Keep short `/tmp` socket directories (`mkdtemp`) so macOS's 103-byte `sun_path` limit is never exceeded inside Nix build sandboxes.
3. Wire `bb.edn` and `scripts/dev/conformance.sh` so contributors and CI invoke the runner uniformly by track name or package directory.
