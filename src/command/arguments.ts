// The command's arguments, parsed into what to do: print help or the
// version, run a subcommand, or report a usage error. Pure.

import { type Browser, BROWSERS } from "../host/guard.ts";
import { type Color, COLORS } from "../protocol/index.ts";
import {
  FOCUS_HELP,
  GET_HELP,
  INSTALL_HELP,
  MAIN_HELP,
  PROGRAM,
  REVIEW_QUEUE_HELP,
  SET_HELP,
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
import type { FocusOptions } from "./focus.ts";

/** Where `set` takes its URLs from. */
export type UrlSource =
  | { readonly kind: "arguments"; readonly urls: readonly string[] }
  /** A file, one URL per line; `-` is standard input. */
  | { readonly kind: "file"; readonly path: string };

export type SetCommand = {
  readonly command: "set";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly group: string;
  readonly color?: Color;
  readonly createWindow: boolean;
  readonly statusPage?: boolean;
  readonly urls: UrlSource;
  readonly json: boolean;
};

export type GetCommand = {
  readonly command: "get";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly group: string;
  readonly json: boolean;
};

export type StatusCommand = {
  readonly command: "status";
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
  readonly json: boolean;
};

/** A command that sends one request to the host. */
export type RequestCommand = SetCommand | GetCommand | StatusCommand;

/** `install` or `uninstall`, which change only the user's links, and with `dryRun` nothing at all. */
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
  /** `message` names the fault; `subcommand` is the one whose `--help` explains, if any. */
  | {
      readonly kind: "usage-error";
      readonly message: string;
      readonly subcommand: Subcommand | null;
    };

/** The options a subcommand takes: whether each takes a single value, a repeatable value, or is a flag. */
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

/**
 * Splits the arguments into options and positionals. An option's value is
 * the next argument or follows `=`; `--` ends the options. An unknown
 * option, a repeated one, a missing value, or a value given to a flag is
 * a fault.
 */
const scan = (args: readonly string[], spec: OptionSpec): Scan => {
  const step = (
    index: number,
    options: ReadonlyMap<string, string | true>,
    repeated: ReadonlyMap<string, readonly string[]>,
    positionals: readonly string[],
  ): Scan => {
    const argument = args[index];
    if (argument === undefined) {
      return { ok: true, value: { options, repeated, positionals } };
    }
    if (argument === "--") {
      return {
        ok: true,
        value: {
          options,
          repeated,
          positionals: [...positionals, ...args.slice(index + 1)],
        },
      };
    }
    if (!isOption(argument)) {
      return step(index + 1, options, repeated, [...positionals, argument]);
    }
    const equals = argument.indexOf("=");
    const name = equals === -1 ? argument : argument.slice(0, equals);
    const kind = Object.hasOwn(spec, name) ? spec[name] : undefined;
    if (kind === undefined) {
      return { ok: false, message: `unknown option ${name}` };
    }
    if (kind !== "repeatable" && options.has(name)) {
      return { ok: false, message: `${name} is given more than once` };
    }
    if (kind === "flag") {
      return equals === -1
        ? step(
            index + 1,
            new Map([...options, [name, true]]),
            repeated,
            positionals,
          )
        : { ok: false, message: `${name} takes no value` };
    }
    const value = equals === -1 ? args[index + 1] : argument.slice(equals + 1);
    if (value === undefined) {
      return { ok: false, message: `${name} needs a value` };
    }
    if (kind === "repeatable") {
      const prior = repeated.get(name) ?? [];
      return step(
        index + (equals === -1 ? 2 : 1),
        options,
        new Map([...repeated, [name, [...prior, value]]]),
        positionals,
      );
    }
    return step(
      index + (equals === -1 ? 2 : 1),
      new Map([...options, [name, value]]),
      repeated,
      positionals,
    );
  };
  return step(0, new Map(), new Map(), []);
};

const SUBCOMMANDS = {
  set: {
    help: SET_HELP,
    spec: {
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
      "--group": "value",
      "--color": "value",
      "--create-window": "flag",
      "--status-page": "flag",
      "--no-status-page": "flag",
      "--urls-from": "value",
      "--json": "flag",
    },
  },
  get: {
    help: GET_HELP,
    spec: {
      "--browser": "value",
      "--pid": "value",
      "--socket": "value",
      "--group": "value",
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
  let pid: number | undefined;
  if (rawPid !== undefined) {
    const parsedPid = parsePositiveInt(rawPid);
    if (parsedPid === null) {
      return {
        ok: false,
        error: usage(
          `--pid must be a positive integer, not ${JSON.stringify(rawPid)}`,
          subcommand,
        ),
      };
    }
    pid = parsedPid;
  }
  const socket = stringOption(scanned, "--socket");
  if (socket !== undefined && (rawBrowser !== undefined || pid !== undefined)) {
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
      ...(pid === undefined ? {} : { pid }),
      ...(socket === undefined ? {} : { socket }),
    },
  };
};

const usage = (message: string, subcommand: Subcommand | null): Invocation => ({
  kind: "usage-error",
  message,
  subcommand,
});

/** Whether `--help` or `-h` comes before any `--`. */
const asksForHelp = (args: readonly string[]): boolean => {
  const end = args.indexOf("--");
  return (end === -1 ? args : args.slice(0, end)).some(
    (argument) => argument === "--help" || argument === "-h",
  );
};

const stringOption = (scanned: Scanned, name: string): string | undefined => {
  const value = scanned.options.get(name);
  return typeof value === "string" ? value : undefined;
};

const flag = (scanned: Scanned, name: string): boolean =>
  scanned.options.get(name) === true;

const parseSet = (scanned: Scanned, target: TargetOptions): Invocation => {
  const group = stringOption(scanned, "--group");
  if (group === undefined) {
    return usage("set needs --group <title>", "set");
  }
  const color = stringOption(scanned, "--color");
  if (color !== undefined && !isOneOf(COLORS, color)) {
    return usage(
      `--color must be one of ${COLORS.join(", ")}, not ${JSON.stringify(color)}`,
      "set",
    );
  }
  if (flag(scanned, "--status-page") && flag(scanned, "--no-status-page")) {
    return usage(
      "--status-page and --no-status-page cannot both be given",
      "set",
    );
  }
  const from = stringOption(scanned, "--urls-from");
  if (from !== undefined && scanned.positionals.length > 0) {
    return usage("give URLs as arguments or with --urls-from, not both", "set");
  }
  const statusPage = flag(scanned, "--status-page")
    ? { statusPage: true }
    : flag(scanned, "--no-status-page")
      ? { statusPage: false }
      : {};
  return {
    kind: "run",
    command: {
      command: "set",
      ...target,
      group,
      ...(color === undefined ? {} : { color }),
      createWindow: flag(scanned, "--create-window"),
      ...statusPage,
      urls:
        from === undefined
          ? { kind: "arguments", urls: scanned.positionals }
          : { kind: "file", path: from },
      json: flag(scanned, "--json"),
    },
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
  let settle = SETTLE_SECONDS;
  if (rawSettle !== undefined) {
    const parsed = Number(rawSettle);
    if (rawSettle.trim() === "" || !Number.isFinite(parsed) || parsed < 0) {
      return usage(
        `--settle must be a non-negative number, not ${JSON.stringify(rawSettle)}`,
        "wake",
      );
    }
    settle = parsed;
  }
  return {
    kind: "run",
    command: {
      command: "wake",
      options: {
        app,
        mode: rawMode,
        settle,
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
  let chunkSize = DEFAULT_CHUNK_SIZE;
  if (rawChunkSize !== undefined) {
    const parsedChunkSize = parsePositiveInt(rawChunkSize);
    if (parsedChunkSize === null) {
      return usage(
        `--chunk-size must be a positive integer, not ${JSON.stringify(rawChunkSize)}`,
        "review-queue",
      );
    }
    chunkSize = parsedChunkSize;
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
        chunkSize,
        ...(rawFormat === undefined ? {} : { format: rawFormat }),
        noFetch: flag(scanned, "--no-fetch"),
        chunkMode: rawChunkMode,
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

const parseGet = (scanned: Scanned, target: TargetOptions): Invocation => {
  if (scanned.positionals.length > 0) {
    return usage(
      `get takes no arguments, but was given ${JSON.stringify(scanned.positionals[0])}`,
      "get",
    );
  }
  const group = stringOption(scanned, "--group");
  return group === undefined
    ? usage("get needs --group <title>", "get")
    : {
        kind: "run",
        command: {
          command: "get",
          ...target,
          group,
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

const SUBCOMMAND_PARSERS: Readonly<Record<Subcommand, SubcommandParser>> = {
  set: withTarget("set", parseSet),
  get: withTarget("get", parseGet),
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

/** What the command's arguments, without the program's path, ask for. */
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

/** The lines a usage error prints on standard error. */
export const usageText = (
  message: string,
  subcommand: Subcommand | null,
): string =>
  `${PROGRAM}: ${message}\nRun "${subcommand === null ? PROGRAM : `${PROGRAM} ${subcommand}`} --help" for usage.\n`;
