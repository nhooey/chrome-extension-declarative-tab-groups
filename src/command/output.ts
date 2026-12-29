// The command's request builder for a parsed command, and what it prints
// and exits with for the protocol `2` answer it gets. Pure.

import {
  type ApplySuccess,
  encode,
  failure,
  type Failure,
  parseResponse,
  type ProjectedTab,
  PROTOCOL_VERSION,
  type QuerySuccess,
  type Response,
  type Result,
  type Success,
} from "../protocol/index.ts";
import type { RequestCommand } from "./arguments.ts";
import { PROGRAM } from "./help.ts";

/** The exit statuses, as `--help` lists them. */
export const EXIT = {
  success: 0,
  failure: 1,
  usage: 2,
  kept: 3,
  notConnected: 4,
} as const;

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/**
 * Builds the raw unvalidated protocol `2` request object for `command`
 * and optional external JSON text (`--where` / `--where-from` / `--from`).
 */
export const buildRawRequest = (
  command: RequestCommand,
  payloadText?: string,
): Result<unknown, string> => {
  if (command.command === "status") {
    return {
      ok: true,
      value: {
        protocol: PROTOCOL_VERSION,
        command: "query",
        depth: "meta",
      },
    };
  }
  if (command.command === "query") {
    let whereObj: unknown = undefined;
    if (payloadText !== undefined) {
      try {
        whereObj = JSON.parse(payloadText);
      } catch {
        return { ok: false, error: "the --where JSON is not valid JSON" };
      }
    }
    return {
      ok: true,
      value: {
        protocol: PROTOCOL_VERSION,
        command: "query",
        ...(command.meta === undefined ? {} : { meta: command.meta }),
        ...(command.depth === undefined ? {} : { depth: command.depth }),
        ...(command.fields === undefined ? {} : { fields: command.fields }),
        ...(whereObj === undefined ? {} : { where: whereObj }),
        ...(command.pruneEmpty === undefined
          ? {}
          : { pruneEmpty: command.pruneEmpty }),
      },
    };
  }
  let raw: unknown;
  try {
    raw = JSON.parse(payloadText ?? "");
  } catch {
    return { ok: false, error: "the --from payload is not valid JSON" };
  }
  if (!isRecord(raw)) {
    return { ok: false, error: "the --from payload must be one JSON object" };
  }
  const existingMeta = isRecord(raw["meta"]) ? raw["meta"] : undefined;
  const mergedMeta =
    existingMeta === undefined && command.meta === undefined
      ? undefined
      : { ...(existingMeta ?? {}), ...(command.meta ?? {}) };
  return {
    ok: true,
    value: {
      ...raw,
      protocol: raw["protocol"] ?? PROTOCOL_VERSION,
      command: raw["command"] ?? "apply",
      ...(command.mode === undefined ? {} : { mode: command.mode }),
      ...(command.onMismatch === undefined
        ? {}
        : { onMismatch: command.onMismatch }),
      ...(command.dryRun ? { dryRun: true } : {}),
      ...(command.waitForLoad ? { waitForLoad: true } : {}),
      ...(mergedMeta === undefined ? {} : { meta: mergedMeta }),
    },
  };
};

/** The exit status for a response. */
export const exitStatus = (response: Response): number =>
  !response.ok
    ? response.error.code === "not-connected"
      ? EXIT.notConnected
      : EXIT.failure
    : response.command === "apply" &&
        response.skipped.some((s) => s.reason === "unsubmitted-form")
      ? EXIT.kept
      : response.command === "apply" && response.failed.length > 0
        ? EXIT.failure
        : EXIT.success;

/** The C0 controls, DEL and the C1 controls, which a terminal may act on. */
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/g;

/** Replaces control characters with U+FFFD so page titles cannot inject ANSI escapes. */
export const printable = (text: string): string =>
  text.replace(CONTROL, "\uFFFD");

const formatTabBadges = (tab: ProjectedTab): string => {
  const badges = [
    ...(tab.active === true ? ["active"] : []),
    ...(tab.discarded === true ? ["discarded"] : []),
    ...(tab.frozen === true ? ["frozen"] : []),
    ...(tab.pinned === true ? ["pinned"] : []),
    ...(tab.audible === true ? ["audible"] : []),
    ...(tab.muted === true ? ["muted"] : []),
    ...(tab.form !== undefined ? [`form:${tab.form}`] : []),
  ];
  return badges.length === 0 ? "" : ` [${badges.join(", ")}]`;
};

const renderTabLine = (tab: ProjectedTab, indent: string): string => {
  const idPart = tab.id === undefined ? "" : `#${tab.id} `;
  const urlPart = tab.url ?? "";
  const titlePart =
    tab.title !== undefined && tab.title !== "" && tab.title !== urlPart
      ? ` ${JSON.stringify(tab.title)}`
      : "";
  return `${indent}tab ${idPart}${urlPart}${titlePart}${formatTabBadges(tab)}`.trimEnd();
};

const renderQuery = (
  response: QuerySuccess,
  command: RequestCommand,
  version: string,
): readonly string[] => {
  if (command.command === "status" || response.windows === undefined) {
    return [
      `${PROGRAM} ${version}`,
      `extension ${response.extension}`,
      `${response.browser.name} ${response.browser.version}`,
    ];
  }
  if (response.windows.length === 0) {
    return ["(no matching windows)"];
  }
  return response.windows.flatMap((win) => {
    const winHeader = [
      `window ${win.id === undefined ? "" : `#${win.id}`}`.trim(),
      ...(win.focused === true ? ["[focused]"] : []),
      ...(win.tabCount !== undefined ? [`(${win.tabCount} tabs)`] : []),
    ].join(" ");
    const itemLines = (win.items ?? []).flatMap((item) => {
      if (item.kind === "group" || "tabs" in item || "collapsed" in item) {
        const group = item as import("../protocol/index.ts").ProjectedGroup;
        const grpHeader = [
          `  group ${group.id === undefined ? "" : `#${group.id}`}`.trimEnd(),
          group.title !== undefined ? JSON.stringify(group.title) : "",
          group.color !== undefined
            ? `[${group.color}${group.collapsed ? ", collapsed" : ""}]`
            : "",
          group.tabCount !== undefined ? `(${group.tabCount} tabs)` : "",
        ]
          .filter((part) => part !== "")
          .join(" ");
        const tabLines = (group.tabs ?? []).map((t) =>
          renderTabLine(t, "    "),
        );
        return [grpHeader, ...tabLines];
      }
      return [renderTabLine(item as ProjectedTab, "  ")];
    });
    return [winHeader, ...itemLines];
  });
};

const renderApply = (response: ApplySuccess): readonly string[] => {
  const summary = `${response.dryRun ? "dry-run" : "apply"}: applied ${response.applied.length}, unchanged ${response.unchanged.length}, skipped ${response.skipped.length}, failed ${response.failed.length}${response.loading > 0 ? `, loading ${response.loading}` : ""}`;
  return [
    summary,
    ...response.applied.map(
      (item) =>
        `  applied [${item.index}] ${item.kind}${item.id === undefined ? "" : ` #${item.id}`}${item.newId === undefined ? "" : ` → #${item.newId}`}${item.detail === undefined ? "" : `: ${item.detail}`}`,
    ),
    ...response.skipped.map(
      (item) =>
        `  skipped [${item.index}] ${item.kind}${item.id === undefined ? "" : ` #${item.id}`} (${item.reason}): ${item.message}`,
    ),
    ...response.failed.map(
      (item) =>
        `  failed [${item.index}] ${item.kind}${item.id === undefined ? "" : ` #${item.id}`} (${item.code}): ${item.message}`,
    ),
  ];
};

export const renderSuccess = (
  response: Success,
  command: RequestCommand,
  version: string,
): readonly string[] =>
  response.command === "query"
    ? renderQuery(response, command, version)
    : renderApply(response);

export const renderFailure = (response: Failure): string => {
  const header = `${PROGRAM}: ${response.error.code}: ${printable(response.error.message)}\n`;
  const mismatches = response.error.mismatches ?? [];
  if (mismatches.length === 0) {
    return header;
  }
  const lines = mismatches
    .map(
      (m) =>
        `  ${m.scope}[${m.index}]${m.kind === undefined ? "" : ` ${m.kind}`}${m.id === undefined ? "" : ` #${m.id}`} (${m.reason}): ${printable(m.message)}\n`,
    )
    .join("");
  return `${header}${lines}`;
};

export type Outcome =
  | { readonly kind: "line"; readonly line: string }
  | { readonly kind: "not-connected"; readonly message: string }
  | { readonly kind: "ambiguous-browser"; readonly message: string };

export type Output = {
  readonly stdout: string;
  readonly stderr: string;
  readonly status: number;
};

const lines = (text: readonly string[]): string =>
  text.map((line) => `${printable(line)}\n`).join("");

export const output = (
  command: RequestCommand,
  outcome: Outcome,
  version: string,
): Output => {
  const parsed =
    outcome.kind === "line"
      ? parseResponse(outcome.line)
      : outcome.kind === "ambiguous-browser"
        ? {
            ok: true as const,
            value: failure("ambiguous-browser", outcome.message),
          }
        : {
            ok: true as const,
            value: failure("not-connected", outcome.message),
          };
  const response: Response = parsed.ok ? parsed.value : parsed.error;
  const json = outcome.kind === "line" ? `${outcome.line}\n` : encode(response);
  return {
    stdout: command.json
      ? json
      : response.ok
        ? lines(renderSuccess(response, command, version))
        : "",
    stderr: response.ok ? "" : renderFailure(response),
    status: exitStatus(response),
  };
};
