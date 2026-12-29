// Pure command-history ring buffer and human-readable execution summaries
// stored in `chrome.storage.local` for the toolbar command console.

import type {
  ApplyRequest,
  Failure,
  QueryRequest,
  QuerySuccess,
  Request,
  Response,
} from "../protocol/index.ts";

export const HISTORY_STORAGE_KEY = "history";
export const MAX_HISTORY_ENTRIES = 200;
export const MAX_RESPONSE_PREVIEW_BYTES = 16_384;

export type HistorySource = "native-host" | "console";

export type AffectedTabAction =
  | "opened"
  | "closed"
  | "discarded"
  | "updated"
  | "moved"
  | "grouped"
  | "ungrouped"
  | "skipped"
  | "unchanged"
  | "failed";

export type AffectedTabDiff = {
  readonly id?: number;
  readonly newId?: number;
  readonly title: string;
  readonly url: string;
  readonly groupTitle?: string;
  readonly action: AffectedTabAction;
  readonly transitions?: readonly string[];
  readonly reason?: string;
};

export type SummaryCounts = {
  readonly windows?: number;
  readonly groups?: number;
  readonly tabs?: number;
  readonly applied?: number;
  readonly unchanged?: number;
  readonly skipped?: number;
  readonly failed?: number;
};

export type ExecutionSummary = {
  readonly headline: string;
  readonly status: "ok" | "dry-run" | "aborted" | "error";
  readonly counts: SummaryCounts;
  readonly affectedTabs: readonly AffectedTabDiff[];
};

export type HistoryEntry = {
  readonly id: string;
  readonly at: number;
  readonly durationMs: number;
  readonly source: HistorySource;
  readonly request: Request;
  readonly responsePreview: unknown;
  readonly responseTruncated: boolean;
  readonly summary: ExecutionSummary;
};

const plural = (count: number, one: string, many: string): string =>
  `${count} ${count === 1 ? one : many}`;

const countQueryTree = (
  response: QuerySuccess,
): {
  readonly windows: number;
  readonly groups: number;
  readonly tabs: number;
} => {
  const windows = response.windows ?? [];
  const groups = windows.reduce(
    (sum, win) =>
      sum +
      (win.items !== undefined
        ? win.items.filter((item) => item.kind === "group").length
        : (win.groupCount ?? 0)),
    0,
  );
  const tabs = windows.reduce(
    (sum, win) =>
      sum +
      (win.items !== undefined
        ? win.items.reduce(
            (itemSum, item) =>
              itemSum +
              (item.kind === "group"
                ? (item.tabs?.length ?? item.tabCount ?? 0)
                : 1),
            0,
          )
        : (win.tabCount ?? 0)),
    0,
  );
  return { windows: windows.length, groups, tabs };
};

/** Summarizes a `query` response for the human console activity feed. */
export const summarizeQuery = (
  request: QueryRequest,
  response: QuerySuccess | Failure,
): ExecutionSummary => {
  if (!response.ok) {
    return {
      headline: `query failed (${response.error.code}): ${response.error.message}`,
      status: "error",
      counts: {},
      affectedTabs: [],
    };
  }
  const depth = request.depth ?? "tabs";
  if (depth === "meta") {
    return {
      headline: `query (meta) · ${response.browser.name} ${response.browser.version}`,
      status: "ok",
      counts: {},
      affectedTabs: [],
    };
  }
  const counts = countQueryTree(response);
  return {
    headline: `query (${depth}) · ${plural(counts.windows, "window", "windows")}, ${plural(counts.groups, "group", "groups")}, ${plural(counts.tabs, "tab", "tabs")}`,
    status: "ok",
    counts,
    affectedTabs: [],
  };
};

/** Summarizes an `apply` response along with human-resolved tab diffs. */
export const summarizeApply = (
  request: ApplyRequest,
  response: Response,
  affectedTabs: readonly AffectedTabDiff[],
): ExecutionSummary => {
  if (!response.ok) {
    const status =
      response.error.code === "precondition-failed" ? "aborted" : "error";
    return {
      headline:
        status === "aborted"
          ? `apply aborted · ${response.error.message}`
          : `apply failed (${response.error.code}): ${response.error.message}`,
      status,
      counts: {},
      affectedTabs,
    };
  }
  if (response.command !== "apply") {
    return {
      headline: "unexpected response command",
      status: "error",
      counts: {},
      affectedTabs,
    };
  }
  const counts: SummaryCounts = {
    applied: response.applied.length,
    unchanged: response.unchanged.length,
    skipped: response.skipped.length,
    failed: response.failed.length,
  };
  const parts = [
    ...(response.applied.length > 0
      ? [
          `${response.dryRun ? "would apply" : "applied"} ${response.applied.length}`,
        ]
      : []),
    ...(response.unchanged.length > 0
      ? [`${response.unchanged.length} unchanged`]
      : []),
    ...(response.skipped.length > 0
      ? [`${response.skipped.length} skipped`]
      : []),
    ...(response.failed.length > 0 ? [`${response.failed.length} failed`] : []),
  ];
  const prefix = request.dryRun === true ? "apply (dry-run)" : "apply";
  const detail = parts.length === 0 ? "no changes" : parts.join(", ");
  return {
    headline: `${prefix} · ${detail}`,
    status:
      response.failed.length > 0 ? "error" : response.dryRun ? "dry-run" : "ok",
    counts,
    affectedTabs,
  };
};

/** Bounds a stored response preview so `chrome.storage.local` never bloats. */
export const truncateResponse = (
  response: Response,
): { readonly preview: unknown; readonly truncated: boolean } => {
  const serialized = JSON.stringify(response);
  if (serialized.length <= MAX_RESPONSE_PREVIEW_BYTES) {
    return { preview: response, truncated: false };
  }
  if (response.ok && response.command === "query") {
    const counts = countQueryTree(response);
    return {
      preview: {
        protocol: response.protocol,
        ok: true,
        command: "query",
        capturedAt: response.capturedAt,
        extension: response.extension,
        browser: response.browser,
        truncated: true,
        ...counts,
      },
      truncated: true,
    };
  }
  return {
    preview: {
      truncated: true,
      bytes: serialized.length,
      ok: response.ok,
    },
    truncated: true,
  };
};

/** Creates a `HistoryEntry` purely from execution inputs. */
export const createHistoryEntry = (input: {
  readonly id: string;
  readonly at: number;
  readonly durationMs: number;
  readonly source: HistorySource;
  readonly request: Request;
  readonly response: Response;
  readonly summary: ExecutionSummary;
}): HistoryEntry => {
  const { preview, truncated } = truncateResponse(input.response);
  return {
    id: input.id,
    at: input.at,
    durationMs: Math.max(0, input.durationMs),
    source: input.source,
    request: input.request,
    responsePreview: preview,
    responseTruncated: truncated,
    summary: input.summary,
  };
};

/** Prepends `entry` and caps the history ring buffer at `maxEntries`. */
export const appendHistory = (
  existing: readonly HistoryEntry[],
  entry: HistoryEntry,
  maxEntries: number = MAX_HISTORY_ENTRIES,
): readonly HistoryEntry[] =>
  [entry, ...existing].slice(0, Math.max(0, maxEntries));

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** Safely extracts valid stored history entries from `chrome.storage.local`. */
export const parseStoredHistory = (raw: unknown): readonly HistoryEntry[] => {
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw.filter(
    (item): item is HistoryEntry =>
      isRecord(item) &&
      typeof item["id"] === "string" &&
      typeof item["at"] === "number" &&
      isRecord(item["request"]) &&
      isRecord(item["summary"]),
  );
};
