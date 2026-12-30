// Executes every canonical vector in `spec/vectors/*.json` against the
// TypeScript pure core modules to lock down cross-track parity.

import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { describe, it } from "node:test";

import {
  type HostInstance,
  type HostSelector,
  resolveTarget,
} from "../../../src/command/discover.ts";
import {
  extractNamedGroup,
  needsSet,
  normalize,
  plan,
  problems,
  type QueueItem,
  type TabGroupData,
} from "../../../src/command/review-queue-core.ts";
import { compileApply } from "../../../src/extension/compile-apply.ts";
import {
  type ConnectionEvent,
  type ConnectionState,
  transition as connectionTransition,
} from "../../../src/extension/connection.ts";
import {
  appendHistory,
  type AffectedTabDiff,
  type HistoryEntry,
  summarizeApply,
  summarizeQuery,
} from "../../../src/extension/history.ts";
import {
  evaluateQuery,
  queryNeedsForms,
} from "../../../src/extension/query.ts";
import { type BrowserState, indexById } from "../../../src/extension/state.ts";
import {
  route,
  type RouterEvent,
  type RouterState,
} from "../../../src/host/router.ts";
import {
  type ApplyRequest,
  evalRule,
  parseRule,
  type QueryRequest,
  type QuerySuccess,
  type Response,
  validateExtensionMessage,
  validateHostMessage,
  validateRequest,
  validateResponse,
  type WindowNode,
} from "../../../src/protocol/index.ts";

type VectorCase = {
  readonly name: string;
  readonly op: string;
  readonly input: unknown;
  readonly expected: unknown;
};

type VectorFile = {
  readonly cases: readonly VectorCase[];
};

type RawBrowserState = Omit<BrowserState, "byId"> & {
  readonly windows: readonly WindowNode[];
};

const hydrateBrowserState = (raw: RawBrowserState): BrowserState => ({
  ...raw,
  byId: indexById(raw.windows),
});

type RawRouterState = {
  readonly nextId: number;
  readonly clients: Readonly<
    Record<
      string,
      {
        readonly lines: {
          readonly chunks: readonly string[];
          readonly length: number;
          readonly overflowed: boolean;
        };
        readonly queue: readonly (
          | { readonly kind: "waiting"; readonly id: string }
          | { readonly kind: "ready"; readonly line: string }
        )[];
        readonly closing: boolean;
      }
    >
  >;
  readonly pending: Readonly<Record<string, number>>;
  readonly stopped: boolean;
};

const encoder = new TextEncoder();
const decoder = new TextDecoder();

const hydrateRouterState = (raw: RawRouterState): RouterState => ({
  nextId: raw.nextId,
  clients: new Map(
    Object.entries(raw.clients).map(([id, client]) => [
      Number(id),
      {
        lines: {
          chunks: client.lines.chunks.map((part) => encoder.encode(part)),
          length: client.lines.length,
          overflowed: client.lines.overflowed,
        },
        queue: client.queue,
        closing: client.closing,
      },
    ]),
  ),
  pending: new Map(Object.entries(raw.pending)),
  stopped: raw.stopped,
});

const serializeRouterState = (state: RouterState): RawRouterState => ({
  nextId: state.nextId,
  clients: Object.fromEntries(
    [...state.clients.entries()].map(([id, client]) => [
      String(id),
      {
        lines: {
          chunks: client.lines.chunks.map((part) => decoder.decode(part)),
          length: client.lines.length,
          overflowed: client.lines.overflowed,
        },
        queue: client.queue,
        closing: client.closing,
      },
    ]),
  ),
  pending: Object.fromEntries(state.pending.entries()),
  stopped: state.stopped,
});

const runOp = (op: string, input: unknown): unknown => {
  switch (op) {
    case "validate-request":
      return validateRequest(input);
    case "validate-response":
      return validateResponse(input);
    case "validate-host-message":
      return validateHostMessage(input);
    case "validate-extension-message":
      return validateExtensionMessage(input);
    case "parse-rule":
      return parseRule(input);
    case "eval-rule": {
      const { rule, data } = input as {
        readonly rule: unknown;
        readonly data: unknown;
      };
      const parsed = parseRule(rule);
      assert.equal(parsed.ok, true, parsed.ok ? "" : parsed.error);
      return evalRule(parsed.value, data);
    }
    case "query-needs-forms": {
      const checked = validateRequest(input);
      assert.equal(checked.ok, true);
      return queryNeedsForms(checked.value as QueryRequest);
    }
    case "evaluate-query": {
      const { state, request } = input as {
        readonly state: RawBrowserState;
        readonly request: unknown;
      };
      const checked = validateRequest(request);
      assert.equal(checked.ok, true);
      return evaluateQuery(
        hydrateBrowserState(state),
        checked.value as QueryRequest,
      );
    }
    case "compile-apply": {
      const { state, request, fileAccessAllowed } = input as {
        readonly state: RawBrowserState;
        readonly request: unknown;
        readonly fileAccessAllowed: boolean;
      };
      const checked = validateRequest(request);
      assert.equal(checked.ok, true);
      return compileApply(
        hydrateBrowserState(state),
        checked.value as ApplyRequest,
        fileAccessAllowed,
      );
    }
    case "summarize-query": {
      const { request, response } = input as {
        readonly request: QueryRequest;
        readonly response: QuerySuccess;
      };
      return summarizeQuery(request, response);
    }
    case "summarize-apply": {
      const { request, response, affectedTabs } = input as {
        readonly request: ApplyRequest;
        readonly response: Response;
        readonly affectedTabs: readonly AffectedTabDiff[];
      };
      return summarizeApply(request, response, affectedTabs);
    }
    case "append-history": {
      const { existing, entry, maxEntries } = input as {
        readonly existing: readonly HistoryEntry[];
        readonly entry: HistoryEntry;
        readonly maxEntries: number;
      };
      return appendHistory(existing, entry, maxEntries);
    }
    case "connection-step": {
      const { state, event } = input as {
        readonly state: ConnectionState;
        readonly event: ConnectionEvent;
      };
      return connectionTransition(state, event);
    }
    case "router-step": {
      const { state, event } = input as {
        readonly state: RawRouterState;
        readonly event:
          | Exclude<RouterEvent, { readonly kind: "data" }>
          | {
              readonly kind: "data";
              readonly client: number;
              readonly text: string;
            };
      };
      const hydratedEvent: RouterEvent =
        event.kind === "data"
          ? {
              kind: "data",
              client: event.client,
              chunk: encoder.encode(event.text),
            }
          : event;
      const next = route(hydrateRouterState(state), hydratedEvent);
      return {
        state: serializeRouterState(next.state),
        effects: next.effects,
      };
    }
    case "select-socket": {
      const { hosts, selector } = input as {
        readonly hosts: readonly HostInstance[];
        readonly selector: HostSelector;
      };
      return resolveTarget(hosts, selector);
    }
    case "reconcile-review-queue": {
      const payload = input as Record<string, unknown>;
      switch (payload["action"]) {
        case "plan":
          return plan(
            payload["size"] as number,
            normalize(
              payload["items"] as readonly unknown[],
            ) as readonly QueueItem[],
          );
        case "needs-set":
          return needsSet(
            payload["pages"] as readonly string[] | null,
            payload["targetUrls"] as readonly string[],
          );
        case "problems":
          return problems(normalize(payload["items"] as readonly unknown[]));
        case "extract-named-group":
          return extractNamedGroup(
            payload["data"] as TabGroupData,
            payload["title"] as string,
          );
        default:
          throw new Error(
            `unknown review-queue action: ${String(payload["action"])}`,
          );
      }
    }
    default:
      throw new Error(`unknown vector op: ${op}`);
  }
};

const vectorsDir = new URL("../../../spec/vectors/", import.meta.url);
const vectorFiles = readdirSync(vectorsDir)
  .filter((name) => name.endsWith(".json"))
  .toSorted();

describe("spec/vectors conformance", () => {
  for (const file of vectorFiles) {
    const parsed = JSON.parse(
      readFileSync(new URL(file, vectorsDir), "utf8"),
    ) as VectorFile;
    describe(file, () => {
      for (const vector of parsed.cases) {
        it(vector.name, () => {
          const actual = JSON.parse(
            JSON.stringify(runOp(vector.op, vector.input)),
          ) as unknown;
          assert.deepEqual(actual, vector.expected);
        });
      }
    });
  }
});
