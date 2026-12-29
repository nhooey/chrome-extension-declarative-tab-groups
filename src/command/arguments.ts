// The command's arguments, parsed via Node's built-in `parseArgs` into
// help, version, a subcommand value, or a usage error. Pure.

import { parseArgs } from "node:util";

import { type Browser, BROWSERS } from "../host/guard.ts";
import {
  APPLY_MODES,
  type ApplyMode,
  type Depth,
  DEPTHS,
  GROUP_FIELDS,
  type GroupField,
  MISMATCH_POLICIES,
  type MismatchPolicy,
  type QueryFields,
  type RequestMeta,
  TAB_FIELDS,
  type TabField,
  WINDOW_FIELDS,
  type WindowField,
} from "../protocol/index.ts";
import type { FocusOptions } from "./focus.ts";
import {
  APPLY_HELP,
  FOCUS_HELP,
  INSTALL_HELP,
  MAIN_HELP,
  PROGRAM,
  QUERY_HELP,
  REVIEW_QUEUE_HELP,
  STATUS_HELP,
  UNINSTALL_HELP,
  WAKE_HELP,
  WHICH_HELP,
} from "./help.ts";
import {
  DEFAULT_ANNOUNCE_SOUND,
  DEFAULT_CHUNK_MODE,
  DEFAULT_CHUNK_SIZE,
  DEFAULT_GROUP,
  DEFAULT_SOUND,
  type ReviewQueueOptions,
} from "./review-queue.ts";
import {
  CHUNK_MODES,
  type ChunkMode,
  QUEUE_FORMATS,
  type QueueFormat,
} from "./review-queue-core.ts";
import {
  DEFAULT_WAKE_MODE,
  SETTLE_SECONDS,
  WAKE_MODES,
  type WakeMode,
  type WakeOptions,
  type WhichAction,
} from "./which.ts";

export type WhereSource =
  | { readonly kind: "inline"; readonly text: string }
  | { readonly kind: "file"; readonly path: string };

export type QueryCommand = {
  readonly command: "query";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly depth?: Depth;
  readonly fields?: QueryFields;
  readonly where?: WhereSource;
  readonly pruneEmpty?: boolean;
  readonly meta?: RequestMeta;
  readonly json: boolean;
};

export type ApplyCommand = {
  readonly command: "apply";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly from: string;
  readonly mode?: ApplyMode;
  readonly onMismatch?: MismatchPolicy;
  readonly dryRun: boolean;
  readonly waitForLoad: boolean;
  readonly meta?: RequestMeta;
  readonly json: boolean;
};

export type StatusCommand = {
  readonly command: "status";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly json: boolean;
};

/** A command that sends one protocol `2` request to the host. */
export type RequestCommand = QueryCommand | ApplyCommand | StatusCommand;

export type SetupCommand =
  | { readonly command: "install"; readonly dryRun: boolean }
  | { readonly command: "uninstall"; readonly dryRun: boolean };

export type WhichCommand = {
  readonly command: "which";
  readonly action: WhichAction;
};

export type WakeCommand = {
  readonly command: "wake";
  readonly options: WakeOptions;
};

export type FocusCommand = {
  readonly command: "focus";
  readonly options: FocusOptions;
};

export type ReviewQueueCommand = {
  readonly command: "review-queue";
  readonly options: ReviewQueueOptions;
};

export type CommandValue =
  | RequestCommand
  | SetupCommand
  | WhichCommand
  | WakeCommand
  | FocusCommand
  | ReviewQueueCommand;

export type Invocation =
  | { readonly kind: "help"; readonly text: string }
  | { readonly kind: "version" }
  | { readonly kind: "run"; readonly command: CommandValue }
  | {
      readonly kind: "usage-error";
      readonly message: string;
      readonly subcommand: Subcommand | null;
    };

type OptionSpec = { readonly [name: string]: "value" | "repeatable" | "flag" };

type Scanned = {
  readonly options: ReadonlyMap<string, string | true>;
  readonly repeated: ReadonlyMap<string, readonly string[]>;
  readonly positionals: readonly string[];
};

type Scan =
  | { readonly ok: true; readonly value: Scanned }
  | { readonly ok: false; readonly message: string };

const isOption = (argument: string): boolean =>
  argument.startsWith("-") && argument !== "-";

const scan = (args: readonly string[], spec: OptionSpec): Scan => {
  const parseOptions = Object.fromEntries(
    Object.entries(spec).map(([flagName, kind]) => [
      flagName.slice(2),
      kind === "flag"
        ? ({ type: "boolean" } as const)
        : kind === "repeatable"
          ? ({ type: "string", multiple: true } as const)
          : ({ type: "string", multiple: true } as const),
    ]),
  );
  let parsed: ReturnType<typeof parseArgs>;
  try {
    parsed = parseArgs({
      args: [...args],
      options: parseOptions,
      strict: true,
      allowPositionals: true,
      tokens: true,
    });
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return { ok: false, message };
  }

  const seen = new Set<string>();
  const options = new Map<string, string | true>();
  const repeated = new Map<string, readonly string[]>();

  for (const token of parsed.tokens ?? []) {
    if (token.kind !== "option") {
      continue;
    }
    const name = `--${token.name}`;
    const kind = Object.hasOwn(spec, name) ? spec[name] : undefined;
    if (kind === undefined) {
      return { ok: false, message: `unknown option ${name}` };
    }
    if (kind !== "repeatable" && seen.has(name)) {
      return { ok: false, message: `${name} is given more than once` };
    }
    seen.add(name);
    if (kind === "flag") {
      options.set(name, true);
    } else if (kind === "repeatable") {
      repeated.set(name, [...(repeated.get(name) ?? []), token.value ?? ""]);
    } else {
      options.set(name, token.value ?? "");
    }
  }

  return {
    ok: true,
    value: { options, repeated, positionals: parsed.positionals },
  };
};

const SUBCOMMANDS = {
  query: {
    help: QUERY_HELP,
    spec: {
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
      "--depth": "value",
      "--include-window-fields": "value",
      "--exclude-window-fields": "value",
      "--include-group-fields": "value",
      "--exclude-group-fields": "value",
      "--include-tab-fields": "value",
      "--exclude-tab-fields": "value",
      "--where": "value",
      "--where-from": "value",
      "--no-prune-empty": "flag",
      "--caller": "value",
      "--reason": "value",
      "--json": "flag",
    },
  },
  apply: {
    help: APPLY_HELP,
    spec: {
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
      "--from": "value",
      "--mode": "value",
      "--on-mismatch": "value",
      "--dry-run": "flag",
      "--wait-for-load": "flag",
      "--caller": "value",
      "--reason": "value",
      "--json": "flag",
    },
  },
  status: {
    help: STATUS_HELP,
    spec: {
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
      "--json": "flag",
    },
  },
  install: { help: INSTALL_HELP, spec: { "--dry-run": "flag" } },
  uninstall: { help: UNINSTALL_HELP, spec: { "--dry-run": "flag" } },
  which: {
    help: WHICH_HELP,
    spec: {
      "--list": "flag",
      "--urls": "flag",
      "--app": "value",
    },
  },
  wake: {
    help: WAKE_HELP,
    spec: {
      "--app": "value",
      "--mode": "value",
      "--settle": "value",
      "--never-use": "repeatable",
    },
  },
  focus: {
    help: FOCUS_HELP,
    spec: {
      "--app": "repeatable",
    },
  },
  "review-queue": {
    help: REVIEW_QUEUE_HELP,
    spec: {
      "--chunk-size": "value",
      "--format": "value",
      "--no-fetch": "flag",
      "--chunk-mode": "value",
      "--group": "value",
      "--sound": "value",
      "--announce-sound": "value",
      "--announce": "flag",
      "--notify": "flag",
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
    },
  },
} as const satisfies {
  readonly [name: string]: { readonly help: string; readonly spec: OptionSpec };
};

export type Subcommand = keyof typeof SUBCOMMANDS;

const isSubcommand = (name: string): name is Subcommand =>
  Object.hasOwn(SUBCOMMANDS, name);

const isOneOf = <T extends string>(
  allowed: readonly T[],
  value: string,
): value is T => (allowed as readonly string[]).includes(value);

const parsePositiveInt = (raw: string): number | null => {
  if (!/^[1-9]\d*$/.test(raw)) {
    return null;
  }
  const value = Number(raw);
  return Number.isSafeInteger(value) ? value : null;
};

const repeatedOption = (scanned: Scanned, name: string): readonly string[] =>
  scanned.repeated.get(name) ?? [];

const stringOption = (scanned: Scanned, name: string): string | undefined => {
  const value = scanned.options.get(name);
  return typeof value === "string" ? value : undefined;
};

const flag = (scanned: Scanned, name: string): boolean =>
  scanned.options.get(name) === true;

const usage = (message: string, subcommand: Subcommand | null): Invocation => ({
  kind: "usage-error",
  message,
  subcommand,
});

const asksForHelp = (args: readonly string[]): boolean => {
  const end = args.indexOf("--");
  return (end === -1 ? args : args.slice(0, end)).some(
    (argument) => argument === "--help" || argument === "-h",
  );
};

type TargetOptions = {
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
};

const parseTarget = (
  scanned: Scanned,
  subcommand: Subcommand,
):
  | { readonly ok: true; readonly value: TargetOptions }
  | { readonly ok: false; readonly error: Invocation } => {
  const rawBrowser = stringOption(scanned, "--browser");
  if (rawBrowser !== undefined && !isOneOf(BROWSERS, rawBrowser)) {
    return {
      ok: false,
      error: usage(
        `--browser must be one of ${BROWSERS.join(", ")}, not ${JSON.stringify(rawBrowser)}`,
        subcommand,
      ),
    };
  }
  const rawPid = stringOption(scanned, "--pid");
  const parsedPid = rawPid === undefined ? undefined : parsePositiveInt(rawPid);
  if (rawPid !== undefined && parsedPid === null) {
    return {
      ok: false,
      error: usage(
        `--pid must be a positive integer, not ${JSON.stringify(rawPid)}`,
        subcommand,
      ),
    };
  }
  const socket = stringOption(scanned, "--socket");
  if (
    socket !== undefined &&
    (rawBrowser !== undefined || parsedPid !== undefined)
  ) {
    return {
      ok: false,
      error: usage(
        "--socket cannot be combined with --browser or --pid",
        subcommand,
      ),
    };
  }
  return {
    ok: true,
    value: {
      ...(rawBrowser === undefined ? {} : { browser: rawBrowser }),
      ...(parsedPid === undefined || parsedPid === null
        ? {}
        : { pid: parsedPid }),
      ...(socket === undefined ? {} : { socket }),
    },
  };
};

const parseMeta = (scanned: Scanned): RequestMeta | undefined => {
  const caller = stringOption(scanned, "--caller");
  const reason = stringOption(scanned, "--reason");
  if (caller === undefined && reason === undefined) {
    return undefined;
  }
  return {
    ...(caller === undefined ? {} : { caller }),
    ...(reason === undefined ? {} : { reason }),
  };
};

const parseCsvFields = <const F extends string>(
  raw: string,
  allowed: readonly F[],
  optionName: string,
):
  | { readonly ok: true; readonly value: readonly F[] }
  | { readonly ok: false; readonly error: Invocation } => {
  const items = raw
    .split(",")
    .map((part) => part.trim())
    .filter((part) => part !== "");
  if (items.length === 0) {
    return {
      ok: false,
      error: usage(`${optionName} must list at least one field`, "query"),
    };
  }
  const validated: F[] = [];
  for (const item of items) {
    if (!isOneOf(allowed, item)) {
      return {
        ok: false,
        error: usage(
          `${optionName} contains unknown field ${JSON.stringify(item)}; allowed: ${allowed.join(", ")}`,
          "query",
        ),
      };
    }
    validated.push(item);
  }
  return { ok: true, value: validated };
};

const parseProjection = <const F extends string>(
  scanned: Scanned,
  includeFlag: string,
  excludeFlag: string,
  allowed: readonly F[],
):
  | {
      readonly ok: true;
      readonly value:
        | { readonly include: readonly F[] }
        | { readonly exclude: readonly F[] }
        | undefined;
    }
  | { readonly ok: false; readonly error: Invocation } => {
  const rawInc = stringOption(scanned, includeFlag);
  const rawExc = stringOption(scanned, excludeFlag);
  if (rawInc !== undefined && rawExc !== undefined) {
    return {
      ok: false,
      error: usage(
        `${includeFlag} and ${excludeFlag} cannot both be given`,
        "query",
      ),
    };
  }
  if (rawInc !== undefined) {
    const parsed = parseCsvFields(rawInc, allowed, includeFlag);
    return parsed.ok ? { ok: true, value: { include: parsed.value } } : parsed;
  }
  if (rawExc !== undefined) {
    const parsed = parseCsvFields(rawExc, allowed, excludeFlag);
    return parsed.ok ? { ok: true, value: { exclude: parsed.value } } : parsed;
  }
  return { ok: true, value: undefined };
};

const parseQuery = (scanned: Scanned, target: TargetOptions): Invocation => {
  if (scanned.positionals.length > 0) {
    return usage(
      `query takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
      "query",
    );
  }
  const rawDepth = stringOption(scanned, "--depth");
  if (rawDepth !== undefined && !isOneOf(DEPTHS, rawDepth)) {
    return usage(
      `--depth must be one of ${DEPTHS.join(", ")}, not ${JSON.stringify(rawDepth)}`,
      "query",
    );
  }
  const winProj = parseProjection<WindowField>(
    scanned,
    "--include-window-fields",
    "--exclude-window-fields",
    WINDOW_FIELDS,
  );
  if (!winProj.ok) return winProj.error;
  const grpProj = parseProjection<GroupField>(
    scanned,
    "--include-group-fields",
    "--exclude-group-fields",
    GROUP_FIELDS,
  );
  if (!grpProj.ok) return grpProj.error;
  const tabProj = parseProjection<TabField>(
    scanned,
    "--include-tab-fields",
    "--exclude-tab-fields",
    TAB_FIELDS,
  );
  if (!tabProj.ok) return tabProj.error;

  const whereInline = stringOption(scanned, "--where");
  const whereFrom = stringOption(scanned, "--where-from");
  if (whereInline !== undefined && whereFrom !== undefined) {
    return usage("--where and --where-from cannot both be given", "query");
  }
  const fields: QueryFields | undefined =
    winProj.value !== undefined ||
    grpProj.value !== undefined ||
    tabProj.value !== undefined
      ? {
          ...(winProj.value === undefined ? {} : { window: winProj.value }),
          ...(grpProj.value === undefined ? {} : { group: grpProj.value }),
          ...(tabProj.value === undefined ? {} : { tab: tabProj.value }),
        }
      : undefined;
  const where: WhereSource | undefined =
    whereInline !== undefined
      ? { kind: "inline", text: whereInline }
      : whereFrom !== undefined
        ? { kind: "file", path: whereFrom }
        : undefined;
  const meta = parseMeta(scanned);
  return {
    kind: "run",
    command: {
      command: "query",
      ...target,
      ...(rawDepth === undefined ? {} : { depth: rawDepth }),
      ...(fields === undefined ? {} : { fields }),
      ...(where === undefined ? {} : { where }),
      ...(flag(scanned, "--no-prune-empty") ? { pruneEmpty: false } : {}),
      ...(meta === undefined ? {} : { meta }),
      json: flag(scanned, "--json"),
    },
  };
};

const parseApply = (scanned: Scanned, target: TargetOptions): Invocation => {
  if (scanned.positionals.length > 0) {
    return usage(
      `apply takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
      "apply",
    );
  }
  const from = stringOption(scanned, "--from");
  if (from === undefined || from === "") {
    return usage("apply needs --from <file>", "apply");
  }
  const rawMode = stringOption(scanned, "--mode");
  if (rawMode !== undefined && !isOneOf(APPLY_MODES, rawMode)) {
    return usage(
      `--mode must be one of ${APPLY_MODES.join(", ")}, not ${JSON.stringify(rawMode)}`,
      "apply",
    );
  }
  const rawMismatch = stringOption(scanned, "--on-mismatch");
  if (rawMismatch !== undefined && !isOneOf(MISMATCH_POLICIES, rawMismatch)) {
    return usage(
      `--on-mismatch must be one of ${MISMATCH_POLICIES.join(", ")}, not ${JSON.stringify(rawMismatch)}`,
      "apply",
    );
  }
  const meta = parseMeta(scanned);
  return {
    kind: "run",
    command: {
      command: "apply",
      ...target,
      from,
      ...(rawMode === undefined ? {} : { mode: rawMode }),
      ...(rawMismatch === undefined ? {} : { onMismatch: rawMismatch }),
      dryRun: flag(scanned, "--dry-run"),
      waitForLoad: flag(scanned, "--wait-for-load"),
      ...(meta === undefined ? {} : { meta }),
      json: flag(scanned, "--json"),
    },
  };
};

const parseStatus = (scanned: Scanned, target: TargetOptions): Invocation => {
  if (scanned.positionals.length > 0) {
    return usage(
      `status takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
      "status",
    );
  }
  return {
    kind: "run",
    command: { command: "status", ...target, json: flag(scanned, "--json") },
  };
};

const parseWhich = (scanned: Scanned): Invocation => {
  const list = flag(scanned, "--list");
  const urls = flag(scanned, "--urls");
  const app = stringOption(scanned, "--app");
  if (scanned.positionals[0] === "resolve") {
    if (scanned.positionals.length > 1) {
      return usage(
        `which resolve takes no extra arguments, but was given ${JSON.stringify(scanned.positionals[1])}`,
        "which",
      );
    }
    if (list || urls) {
      return usage(
        "which resolve cannot be combined with --list or --urls",
        "which",
      );
    }
    if (app === undefined || app === "") {
      return usage("which resolve needs --app <app>", "which");
    }
    return {
      kind: "run",
      command: { command: "which", action: { mode: "resolve", app } },
    };
  }
  if (app !== undefined) {
    return usage("--app is only valid with `which resolve`", "which");
  }
  if (list) {
    if (scanned.positionals.length > 0) {
      return usage(
        `which --list takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
        "which",
      );
    }
    return {
      kind: "run",
      command: { command: "which", action: { mode: "list", urls } },
    };
  }
  if (urls) {
    return usage("--urls requires --list", "which");
  }
  if (scanned.positionals.length !== 1 || scanned.positionals[0] === "") {
    return usage(
      "which needs <marker>, --list, or `resolve --app <app>`",
      "which",
    );
  }
  return {
    kind: "run",
    command: {
      command: "which",
      action: { mode: "marker", marker: scanned.positionals[0] ?? "" },
    },
  };
};

const parseWake = (scanned: Scanned): Invocation => {
  if (scanned.positionals.length > 0) {
    return usage(
      `wake takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
      "wake",
    );
  }
  const app = stringOption(scanned, "--app");
  if (app === undefined || app === "") {
    return usage("wake needs --app <app>", "wake");
  }
  const rawMode = stringOption(scanned, "--mode") ?? DEFAULT_WAKE_MODE;
  if (!isOneOf(WAKE_MODES, rawMode)) {
    return usage(
      `--mode must be one of ${WAKE_MODES.join(", ")}, not ${JSON.stringify(rawMode)}`,
      "wake",
    );
  }
  const rawSettle = stringOption(scanned, "--settle");
  const parsedSettle =
    rawSettle === undefined ? SETTLE_SECONDS : Number(rawSettle);
  if (
    rawSettle !== undefined &&
    (rawSettle.trim() === "" ||
      !Number.isFinite(parsedSettle) ||
      parsedSettle < 0)
  ) {
    return usage(
      `--settle must be a non-negative number, not ${JSON.stringify(rawSettle)}`,
      "wake",
    );
  }
  return {
    kind: "run",
    command: {
      command: "wake",
      options: {
        app,
        mode: rawMode as WakeMode,
        settle: parsedSettle,
        neverUse: repeatedOption(scanned, "--never-use"),
      },
    },
  };
};

const parseFocus = (scanned: Scanned): Invocation => {
  if (scanned.positionals.length === 0 || scanned.positionals[0] === "") {
    return usage("focus needs <url-prefix>", "focus");
  }
  if (scanned.positionals.length > 1) {
    return usage(
      `focus takes one <url-prefix>, but was given ${JSON.stringify(scanned.positionals[1])}`,
      "focus",
    );
  }
  return {
    kind: "run",
    command: {
      command: "focus",
      options: {
        prefix: scanned.positionals[0] ?? "",
        apps: repeatedOption(scanned, "--app"),
      },
    },
  };
};

const parseReviewQueue = (
  scanned: Scanned,
  target: TargetOptions,
): Invocation => {
  if (scanned.positionals.length > 1) {
    return usage(
      `review-queue takes at most one queue file, but was given ${JSON.stringify(scanned.positionals[1])}`,
      "review-queue",
    );
  }
  const rawChunkSize = stringOption(scanned, "--chunk-size");
  const parsedChunk =
    rawChunkSize === undefined
      ? DEFAULT_CHUNK_SIZE
      : parsePositiveInt(rawChunkSize);
  if (parsedChunk === null) {
    return usage(
      `--chunk-size must be a positive integer, not ${JSON.stringify(rawChunkSize)}`,
      "review-queue",
    );
  }
  const rawFormat = stringOption(scanned, "--format");
  if (rawFormat !== undefined && !isOneOf(QUEUE_FORMATS, rawFormat)) {
    return usage(
      `--format must be one of ${QUEUE_FORMATS.join(", ")}, not ${JSON.stringify(rawFormat)}`,
      "review-queue",
    );
  }
  const rawChunkMode =
    stringOption(scanned, "--chunk-mode") ?? DEFAULT_CHUNK_MODE;
  if (!isOneOf(CHUNK_MODES, rawChunkMode)) {
    return usage(
      `--chunk-mode must be one of ${CHUNK_MODES.join(", ")}, not ${JSON.stringify(rawChunkMode)}`,
      "review-queue",
    );
  }
  const file = scanned.positionals[0];
  return {
    kind: "run",
    command: {
      command: "review-queue",
      options: {
        ...target,
        ...(file === undefined ? {} : { file }),
        chunkSize: parsedChunk,
        ...(rawFormat === undefined
          ? {}
          : { format: rawFormat as QueueFormat }),
        noFetch: flag(scanned, "--no-fetch"),
        chunkMode: rawChunkMode as ChunkMode,
        group: stringOption(scanned, "--group") ?? DEFAULT_GROUP,
        sound: stringOption(scanned, "--sound") ?? DEFAULT_SOUND,
        announceSound:
          stringOption(scanned, "--announce-sound") ?? DEFAULT_ANNOUNCE_SOUND,
        announce: flag(scanned, "--announce"),
        notify: flag(scanned, "--notify"),
      },
    },
  };
};

type SubcommandParser = (scanned: Scanned) => Invocation;

const parseSetup =
  (command: "install" | "uninstall"): SubcommandParser =>
  (scanned) => {
    if (scanned.positionals.length > 0) {
      return usage(
        `${command} takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
        command,
      );
    }
    return {
      kind: "run",
      command: { command, dryRun: flag(scanned, "--dry-run") },
    };
  };

const withTarget =
  (
    subcommand: Subcommand,
    parse: (scanned: Scanned, target: TargetOptions) => Invocation,
  ): SubcommandParser =>
  (scanned) => {
    const target = parseTarget(scanned, subcommand);
    return target.ok ? parse(scanned, target.value) : target.error;
  };

const SUBCOMMAND_PARSERS: Readonly<Record<Subcommand, SubcommandParser>> = {
  query: withTarget("query", parseQuery),
  apply: withTarget("apply", parseApply),
  status: withTarget("status", parseStatus),
  install: parseSetup("install"),
  uninstall: parseSetup("uninstall"),
  which: parseWhich,
  wake: parseWake,
  focus: parseFocus,
  "review-queue": withTarget("review-queue", parseReviewQueue),
};

const parseSubcommand = (
  name: Subcommand,
  args: readonly string[],
): Invocation => {
  const { help, spec } = SUBCOMMANDS[name];
  if (asksForHelp(args)) {
    return { kind: "help", text: help };
  }
  const scanned = scan(args, spec);
  if (!scanned.ok) {
    return usage(scanned.message, name);
  }
  return SUBCOMMAND_PARSERS[name](scanned.value);
};

const formatList = (items: readonly string[]): string =>
  items.length <= 1
    ? (items[0] ?? "")
    : `${items.slice(0, -1).join(", ")} or ${items.at(-1)}`;

const COMMAND_NAMES = formatList(Object.keys(SUBCOMMANDS));

export const parseArguments = (args: readonly string[]): Invocation => {
  const [first, ...rest] = args;
  if (first === undefined) {
    return usage(`a command is needed: ${COMMAND_NAMES}`, null);
  }
  if (first === "--help" || first === "-h") {
    return { kind: "help", text: MAIN_HELP };
  }
  if (first === "--version") {
    return rest.length === 0
      ? { kind: "version" }
      : usage("--version takes no arguments", null);
  }
  if (isSubcommand(first)) {
    return parseSubcommand(first, rest);
  }
  return usage(
    isOption(first)
      ? `unknown option ${first}`
      : `unknown command ${JSON.stringify(first)}; the commands are ${COMMAND_NAMES}`,
    null,
  );
};

export const usageText = (
  message: string,
  subcommand: Subcommand | null,
): string =>
  `${PROGRAM}: ${message}\nRun "${subcommand === null ? PROGRAM : `${PROGRAM} ${subcommand}`} --help" for usage.\n`;
