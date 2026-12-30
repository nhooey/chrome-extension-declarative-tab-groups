---
state: implemented
needs:
  - portable-cljc-core-and-kondo-guards
touches:
  - impl/clj/src/dtg/host/
  - impl/clj/src/dtg/command/
  - impl/clj/src/dtg/main.clj
  - impl/clj/scripts/
  - impl/clj/resources/META-INF/native-image/
  - impl/clj/test/dtg/
  - deps.edn
  - deps-lock.json
  - bb.edn
observed-commit: 90c1f2b
---

# Babashka and GraalVM host and CLI

## Observed state

The native-messaging host and `declarative-tab-groups` CLI exist only in TypeScript on Node 26; no Java NIO `AF_UNIX` Babashka or GraalVM `native-image` implementation exists.

## Desired state

- `impl/clj/src/dtg/host/` implements 4-byte native-endian stdio framing, macOS parent-executable verification (`/bin/ps` + `ProcessHandle`), `0700` socket-folder + `S_IFSOCK` (`0140000`) `"unix:mode"` `NOFOLLOW_LINKS` checks, fail-safe atomic claim-socket probing (defaulting ambiguous errors to `:answered`), a dedicated `System/in` reader thread feeding a serialized queue into pure `dtg.router/route`, and `SIGTERM` shutdown cleanup.
- `impl/clj/src/dtg/command/` implements all 9 CLI subcommands (`query`, `apply`, `status`, `install`, `uninstall`, `which`, `wake`, `focus`, `review-queue`) using `babashka.cli`, `UnixDomainSocketAddress` client sockets, native `clojure.edn`, `babashka.process` (`osascript`/`gh`/`afplay`), and `spec/{layout.json,identity.json,applescript/}`.
- Both a Babashka uberscript launcher (pinned store `bb` shebang preserving `realpath` for `install`) and a reflection-free multicall JVM entry point (`*warn-on-reflection*` enabled, dispatching host vs. CLI on `argv[0]` or `--host-mode` for GraalVM `native-image` `--install-exit-handlers`) build cleanly from the same `.clj`/`.cljc` namespaces.

### Check

- `conformance`'s CLI and native-host black-box suites pass 100% against both the Babashka build (`<30ms` CLI median latency on Apple Silicon) and the GraalVM `native-image` build (`<15ms` CLI median latency, zero reflection warnings).

## Transition

1. Implement Java NIO `AF_UNIX` socket helpers (`S_IFSOCK` bitmask check, cached boot-time `id -u` uid lookup, `ConnectException` `"Connection refused"` classification) and the threaded stdio/socket event bridge in `impl/clj/src/dtg/host/`.
2. Implement `impl/clj/src/dtg/command/` using `babashka.cli` and `clojure.edn`, ensuring symlink `realpath` resolution in `install` matches `spec/layout.json`.
3. Add a single multicall `-main` entry point with `(set! *warn-on-reflection* true)` and GraalVM reachability metadata under `impl/clj/resources/META-INF/native-image/` for `mkGraalBin`.
