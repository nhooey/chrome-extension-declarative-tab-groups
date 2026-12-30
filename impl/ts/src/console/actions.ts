// Pure command transformations for the console UI: dry-run derivation,
// POSIX shell CLI rendering via `shell-quote`, JSONL export, starter
// templates, closed-tab recovery requests, and Live Tree snippet generation.

import { quote } from "shell-quote";

import type { HistoryEntry } from "../extension/history.ts";
import {
  type ApplyRequest,
  type ProjectedGroup,
  type ProjectedTab,
  type ProjectedWindow,
  PROTOCOL_VERSION,
  type QueryRequest,
  type Request,
  toGroupId,
  toTabId,
  toWindowId,
} from "../protocol/index.ts";

/** C0 controls, DEL, and C1 controls scrubbed before quoting for a terminal. */
const CONTROL_CHARS = /[\u0000-\u001f\u007f-\u009f]/g;

const scrubControlChars = (text: string): string =>
  text.replace(CONTROL_CHARS, " ");

/** Safely quotes an argument vector for POSIX shells via `shell-quote`. */
export const shellQuoteArgs = (args: readonly string[]): string =>
  quote(args.map(scrubControlChars));

/** Converts an `apply` request into a non-mutating `dryRun: true` copy, or `null` for `query`. */
export const toDryRun = (request: Request): ApplyRequest | null =>
  request.command === "apply" ? { ...request, dryRun: true } : null;

const fieldFlagArgs = (
  flagPrefix: string,
  spec:
    | {
        readonly include?: readonly string[];
        readonly exclude?: readonly string[];
      }
    | undefined,
): readonly string[] =>
  spec === undefined
    ? []
    : [
        ...(spec.include !== undefined
          ? [`--include-${flagPrefix}-fields`, spec.include.join(",")]
          : []),
        ...(spec.exclude !== undefined
          ? [`--exclude-${flagPrefix}-fields`, spec.exclude.join(",")]
          : []),
      ];

const queryCliCommand = (request: QueryRequest): string =>
  shellQuoteArgs([
    "declarative-tab-groups",
    "query",
    ...(request.depth === undefined ? [] : ["--depth", request.depth]),
    ...fieldFlagArgs("window", request.fields?.window),
    ...fieldFlagArgs("group", request.fields?.group),
    ...fieldFlagArgs("tab", request.fields?.tab),
    ...(request.where === undefined
      ? []
      : ["--where", JSON.stringify(request.where)]),
    ...(request.pruneEmpty === false ? ["--no-prune-empty"] : []),
    ...(request.meta?.caller === undefined
      ? []
      : ["--caller", request.meta.caller]),
    ...(request.meta?.reason === undefined
      ? []
      : ["--reason", request.meta.reason]),
    "--json",
  ]);

const applyCliCommand = (request: ApplyRequest): string => {
  const json = JSON.stringify(request).replace(CONTROL_CHARS, (ch) => {
    const hex = ch.charCodeAt(0).toString(16).padStart(4, "0");
    return `\\u${hex}`;
  });
  return `${shellQuoteArgs(["printf", "%s\\n", json])} | declarative-tab-groups apply --from - --json`;
};

/** Renders any protocol `2` request as an equivalent copy-pasteable shell command. */
export const toCliCommand = (request: Request): string =>
  request.command === "query"
    ? queryCliCommand(request)
    : applyCliCommand(request);

/** Serializes history entries as newline-delimited JSON (JSONL). */
export const toJsonl = (entries: readonly HistoryEntry[]): string =>
  entries.length === 0
    ? ""
    : `${entries.map((entry) => JSON.stringify(entry)).join("\n")}\n`;

/** Builds an `apply` request that reopens a closed tab URL. */
export const reopenTabRequest = (
  url: string,
  title?: string,
): ApplyRequest => ({
  protocol: PROTOCOL_VERSION,
  command: "apply",
  meta: {
    caller: "console",
    reason:
      title !== undefined && title !== "" && title !== url
        ? `Reopen ${title}`
        : `Reopen ${url}`,
  },
  changes: [{ kind: "tab", to: { url } }],
});

export type StarterTemplate = {
  readonly id: string;
  readonly label: string;
  readonly request: Request;
};

const placeholderTabId = (): NonNullable<
  Extract<ApplyRequest["changes"][number], { readonly kind: "tab" }>["id"]
> => {
  const branded = toTabId(1);
  if (!branded.ok) {
    throw new Error(branded.error);
  }
  return branded.value;
};

export const STARTER_TEMPLATES: readonly StarterTemplate[] = [
  {
    id: "full-tree",
    label: "Full tree",
    request: {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "tabs",
    },
  },
  {
    id: "idle-tabs",
    label: "Idle non-discarded tabs",
    request: {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "tabs",
      fields: {
        tab: {
          include: [
            "id",
            "url",
            "title",
            "active",
            "discarded",
            "lastAccessed",
          ],
        },
      },
      where: {
        tab: [
          {
            and: [
              { "!": { var: "tab.active" } },
              { "!": { var: "tab.discarded" } },
            ],
          },
        ],
      },
    },
  },
  {
    id: "dry-run-discard",
    label: "Dry-run discard",
    request: {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      dryRun: true,
      meta: {
        caller: "console",
        reason: "Preview discarding a background tab",
      },
      changes: [
        {
          kind: "tab",
          id: placeholderTabId(),
          when: [
            {
              and: [
                { "!": { var: "tab.active" } },
                { "!": { var: "tab.discarded" } },
              ],
            },
          ],
          to: { discarded: true },
        },
      ],
    },
  },
  {
    id: "meta-status",
    label: "Meta status",
    request: {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "meta",
    },
  },
];

export type TreeNodeSnippetTarget =
  | {
      readonly kind: "window";
      readonly window: ProjectedWindow;
      readonly action: "query" | "open-tab" | "close";
    }
  | {
      readonly kind: "group";
      readonly group: ProjectedGroup;
      readonly action: "query" | "toggle-collapse" | "close";
    }
  | {
      readonly kind: "tab";
      readonly tab: ProjectedTab;
      readonly action: "discard" | "close" | "ungroup" | "query";
    };

/** Builds a ready-to-edit protocol `2` snippet for a clicked node in the Live Tree Inspector. */
export const snippetForNode = (
  target: TreeNodeSnippetTarget,
): Request | null => {
  if (target.kind === "window") {
    const rawId = target.window.id;
    if (rawId === undefined) {
      return null;
    }
    const winId = toWindowId(rawId);
    if (!winId.ok) {
      return null;
    }
    if (target.action === "query") {
      return {
        protocol: PROTOCOL_VERSION,
        command: "query",
        depth: "tabs",
        where: { window: [{ "===": [{ var: "window.id" }, rawId] }] },
      };
    }
    if (target.action === "open-tab") {
      return {
        protocol: PROTOCOL_VERSION,
        command: "apply",
        dryRun: true,
        meta: { caller: "console", reason: `Open tab in window ${rawId}` },
        changes: [
          {
            kind: "tab",
            to: { windowId: winId.value, url: "https://example.com/" },
          },
        ],
      };
    }
    return {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      dryRun: true,
      meta: { caller: "console", reason: `Close window ${rawId}` },
      changes: [{ kind: "window", id: winId.value, to: null }],
    };
  }

  if (target.kind === "group") {
    const rawId = target.group.id;
    if (rawId === undefined) {
      return null;
    }
    const grpId = toGroupId(rawId);
    if (!grpId.ok) {
      return null;
    }
    const label = target.group.title ?? `#${rawId}`;
    if (target.action === "query") {
      return {
        protocol: PROTOCOL_VERSION,
        command: "query",
        depth: "tabs",
        where: { group: [{ "===": [{ var: "group.id" }, rawId] }] },
      };
    }
    if (target.action === "toggle-collapse") {
      const nextCollapsed = !(target.group.collapsed ?? false);
      return {
        protocol: PROTOCOL_VERSION,
        command: "apply",
        dryRun: true,
        meta: {
          caller: "console",
          reason: `${nextCollapsed ? "Collapse" : "Expand"} group ${label}`,
        },
        changes: [
          { kind: "group", id: grpId.value, to: { collapsed: nextCollapsed } },
        ],
      };
    }
    return {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      dryRun: true,
      meta: { caller: "console", reason: `Close group ${label}` },
      changes: [{ kind: "group", id: grpId.value, to: null }],
    };
  }

  const rawId = target.tab.id;
  if (rawId === undefined) {
    return null;
  }
  const tabId = toTabId(rawId);
  if (!tabId.ok) {
    return null;
  }
  if (target.action === "query") {
    return {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "tabs",
      where: { tab: [{ "===": [{ var: "tab.id" }, rawId] }] },
    };
  }
  if (target.action === "discard") {
    return {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      dryRun: true,
      meta: {
        caller: "console",
        reason: `Discard tab ${rawId}`,
      },
      changes: [
        {
          kind: "tab",
          id: tabId.value,
          when: [
            {
              and: [
                { "!": { var: "tab.active" } },
                { "!": { var: "tab.discarded" } },
              ],
            },
          ],
          to: { discarded: true },
        },
      ],
    };
  }
  if (target.action === "ungroup") {
    return {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      dryRun: true,
      meta: { caller: "console", reason: `Ungroup tab ${rawId}` },
      changes: [{ kind: "tab", id: tabId.value, to: { groupId: null } }],
    };
  }
  return {
    protocol: PROTOCOL_VERSION,
    command: "apply",
    dryRun: true,
    meta: { caller: "console", reason: `Close tab ${rawId}` },
    changes: [{ kind: "tab", id: tabId.value, to: null }],
  };
};
