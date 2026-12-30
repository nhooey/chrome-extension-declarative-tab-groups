# Plans

Active multi-step engineering plans live under `plans/` as domain-first Markdown graphs.
Run `plans status` for rollups, `plans ready` for unblocked work waves, and `plans check --strict` to validate the graph.

## Active plans

| Plan                                                                                    | Kind                            | Essence                                                                                                                                                                                                                                                                                                            |
| --------------------------------------------------------------------------------------- | ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| [Query and apply rewrite](Query%20and%20apply%20rewrite/_0-overview.md)                 | API / protocol change           | Replace the single-group `get`/`set`/`status` protocol with a purely functional `query`/`apply` browser-tree engine (protocol `2`) supporting JsonLogic predicates, projection, `patch`/`replace`, tab discarding, and a toolbar-opened command history and replay console.                                        |
| [Parallel Clojure implementations](Parallel%20Clojure%20implementations/_0-overview.md) | Refactor / multi-runtime parity | Extract shared language-agnostic specs (`spec/`) and a single Babashka black-box conformance and differential test suite (`conformance/`), maintain three behaviorally equivalent tracks (`impl/ts/`, `impl/clj/`, and `impl/cherry/`), and harmonize warm-REPL development under unified Nix `devshell` commands. |

## Boundaries & cross-plan order

- **Query and apply rewrite → Parallel Clojure implementations:** [Query and apply rewrite](Query%20and%20apply%20rewrite/_0-overview.md) defines the protocol `2` wire contract (`docs/protocol.md`), the baseline TypeScript implementation, and live Chrome and Brave verification criteria (`docs/checks-by-hand.md`), which [Parallel Clojure implementations](Parallel%20Clojure%20implementations/_0-overview.md) holds fixed across all runtime tracks.
- **External resource monitors and sweep policies:** process-level memory/CPU collection and scheduled tab-discard policies belong to external consumers speaking protocol `2`, outside both plans.
