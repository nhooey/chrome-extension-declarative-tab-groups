# Plans

Active multi-step engineering plans live under `plans/` as domain-first Markdown graphs.
Run `plans status` for rollups, `plans ready` for unblocked work waves, and `plans check --strict` to validate the graph.

## Active plans

| Plan                                                                    | Kind                  | Essence                                                                                                                                                                                                                                                                     |
| ----------------------------------------------------------------------- | --------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| [Query and apply rewrite](Query%20and%20apply%20rewrite/_0-overview.md) | API / protocol change | Replace the single-group `get`/`set`/`status` protocol with a purely functional `query`/`apply` browser-tree engine (protocol `2`) supporting JsonLogic predicates, projection, `patch`/`replace`, tab discarding, and a toolbar-opened command history and replay console. |

## Boundaries & cross-plan order

- **Query and apply rewrite:** owns protocol `2`, the pure Chrome/Brave extension engine, host alignment, CLI `query`/`apply` subcommands, `review-queue` migration, and the bundled extension command console; external resource-monitor integrations and host-side discard policies belong to downstream consumers speaking protocol `2`.
