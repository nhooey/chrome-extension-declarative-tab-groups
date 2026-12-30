// Dev-only NDJSON harness exposing TypeScript pure core modules over
// `stdin`/`stdout` for cross-track conformance and differential fuzzing.

import { createInterface } from "node:readline/promises";

import {
  type HostInstance,
  type HostSelector,
  resolveTarget,
} from "../src/command/discover.ts";
import {
  extractNamedGroup,
  needsSet,
  normalize,
  plan,
  problems,
  type QueueItem,
  type TabGroupData,
} from "../src/command/review-queue-core.ts";
import { compileApply } from "../src/extension/compile-apply.ts";
import {
  type ConnectionEvent,
  type ConnectionState,
  transition as connectionTransition,
} from "../src/extension/connection.ts";
import {
  appendHistory,
  type AffectedTabDiff,
  type HistoryEntry,
  summarizeApply,
  summarizeQuery,
} from "../src/extension/history.ts";
import { evaluateQuery, queryNeedsForms } from "../src/extension/query.ts";
import { type BrowserState, indexById } from "../src/extension/state.ts";
import {
  route,
  type RouterEvent,
  type RouterState,
} from "../src/host/router.ts";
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
} from "../src/protocol/index.ts";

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

const requireValidRequest = (request: unknown): QueryRequest | ApplyRequest => {
  const checked = validateRequest(request);
  if (!checked.ok) {
    throw new Error(`invalid request: ${checked.error.error.message}`);
  }
  return checked.value;
};

/** Pure dispatcher for every `spec/vectors/*.json` and differential op. */
export const dispatchEvalOp = (op: string, input: unknown): unknown => {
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
      if (!parsed.ok) {
        throw new Error(`invalid rule: ${parsed.error}`);
      }
      return evalRule(parsed.value, data);
    }
    case "query-needs-forms":
      return queryNeedsForms(requireValidRequest(input) as QueryRequest);
    case "evaluate-query": {
      const { state, request } = input as {
        readonly state: RawBrowserState;
        readonly request: unknown;
      };
      return evaluateQuery(
        hydrateBrowserState(state),
        requireValidRequest(request) as QueryRequest,
      );
    }
    case "compile-apply": {
      const { state, request, fileAccessAllowed } = input as {
        readonly state: RawBrowserState;
        readonly request: unknown;
        readonly fileAccessAllowed: boolean;
      };
      return compileApply(
        hydrateBrowserState(state),
        requireValidRequest(request) as ApplyRequest,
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
      throw new Error(`unknown eval-core op: ${op}`);
  }
};

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const runStdio = async (): Promise<void> => {
  const rl = createInterface({
    input: process.stdin,
    crlfDelay: Infinity,
  });
  for await (const rawLine of rl) {
    const line = rawLine.trim();
    if (line === "") {
      continue;
    }
    try {
      const parsed: unknown = JSON.parse(line);
      if (!isRecord(parsed) || typeof parsed["op"] !== "string") {
        process.stdout.write(
          `${JSON.stringify({ ok: false, error: 'input line must be an object with string "op"' })}\n`,
        );
        continue;
      }
      const result = dispatchEvalOp(parsed["op"], parsed["input"]);
      process.stdout.write(`${JSON.stringify({ ok: true, result })}\n`);
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      process.stdout.write(
        `${JSON.stringify({ ok: false, error: message })}\n`,
      );
    }
  }
};

if (import.meta.main) {
  await runStdio();
}
