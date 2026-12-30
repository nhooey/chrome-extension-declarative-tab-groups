// `review-queue` edge: reads the queue (JSON or EDN), fetches GitHub PR/issue
// states and open stacks via `gh`, reconciles the named tab group through
// protocol `2` `declarative-tab-groups query` and `apply`, and sends macOS
// notifications/sounds.

import type { Browser } from "../host/guard.ts";
import { PROTOCOL_VERSION } from "../protocol/index.ts";
import {
  applescriptString,
  type CommandOutput,
  type ExecResult,
  type RunProcess,
  type SpawnProcess,
  type WhichProgram,
} from "./applescript.ts";
import { formatEdn, parseEdn } from "./edn.ts";
import { EXIT } from "./output.ts";
import {
  announcement,
  type ChunkMode,
  delivered,
  extractNamedGroup,
  githubRef,
  groupItems,
  groupUrls,
  interpretTabGroupResponse,
  needsSet,
  normalize,
  type Notification,
  notification,
  type OpenPr,
  plan,
  problems,
  prRepos,
  type QueueFormat,
  type QueueItem,
  type ReconcileResult,
  report,
  withStacks,
} from "./review-queue-core.ts";

export const DEFAULT_CHUNK_SIZE = 5;
export const DEFAULT_CHUNK_MODE: ChunkMode = "current-only";
export const DEFAULT_GROUP = "Review";
export const DEFAULT_SOUND =
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Handoff-EncoreInfinitum.caf";
export const DEFAULT_ANNOUNCE_SOUND =
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Slide-EncoreInfinitum.caf";

export type ReviewQueueOptions = {
  readonly file?: string;
  readonly chunkSize: number;
  readonly format?: QueueFormat;
  readonly noFetch: boolean;
  readonly chunkMode: ChunkMode;
  readonly group: string;
  readonly sound: string;
  readonly announceSound: string;
  readonly announce: boolean;
  readonly notify: boolean;
  readonly browser?: Browser;
  readonly pid?: number;
  readonly socket?: string;
};

export type ReviewQueueEnv = {
  readonly runProcess: RunProcess;
  readonly spawnProcess: SpawnProcess;
  readonly which: WhichProgram;
  readonly sleepMs: (ms: number) => Promise<void>;
  readonly runTabGroup: (
    args: readonly string[],
    stdinText?: string,
  ) => Promise<ExecResult>;
};

export type ReviewQueueIo = ReviewQueueEnv & {
  readonly readQueueText: (file: string | undefined) => Promise<string>;
};

const targetArgs = (
  options: Pick<ReviewQueueOptions, "browser" | "pid" | "socket">,
): readonly string[] => [
  ...(options.browser === undefined ? [] : ["--browser", options.browser]),
  ...(options.pid === undefined ? [] : ["--pid", String(options.pid)]),
  ...(options.socket === undefined ? [] : ["--socket", options.socket]),
];

export const sendNotification = async (
  note: Notification,
  sound: string,
  env: Pick<ReviewQueueEnv, "runProcess" | "spawnProcess" | "which">,
): Promise<{ readonly delivered?: boolean }> => {
  env.spawnProcess(["afplay", sound]);
  if (await env.which("terminal-notifier")) {
    const argv = [
      "terminal-notifier",
      "-title",
      note.title,
      "-message",
      note.message,
      "-group",
      note.group,
      ...(note.url === undefined ? [] : ["-open", note.url]),
    ];
    await env.runProcess(argv);
    const listed = await env.runProcess([
      "terminal-notifier",
      "-list",
      note.group,
    ]);
    return {
      delivered: delivered(note.group, listed?.stdout ?? ""),
    };
  }
  await env.runProcess([
    "osascript",
    "-e",
    `display notification ${applescriptString(note.message)} with title ${applescriptString(note.title)}`,
  ]);
  return {};
};

export const sendAnnouncement = async (
  note: Notification,
  sound: string,
  env: Pick<
    ReviewQueueEnv,
    "runProcess" | "spawnProcess" | "which" | "sleepMs"
  >,
): Promise<{ readonly delivered?: boolean }> => {
  const outcome = await sendNotification(note, sound, env);
  await env.sleepMs(1000);
  return outcome;
};

/** Reads the existing group ID and URLs for `title` via protocol `2` `query`. */
export const readGroup = async (
  title: string,
  targetFlags: readonly string[],
  env: Pick<ReviewQueueEnv, "runTabGroup">,
): Promise<
  | {
      readonly groupId: number | null;
      readonly pages: readonly string[] | null;
    }
  | { readonly failure: string; readonly code?: string }
> => {
  const where = JSON.stringify({
    group: { "===": [{ var: "group.title" }, title] },
  });
  const raw = await env.runTabGroup([
    "query",
    ...targetFlags,
    "--where",
    where,
    "--caller",
    "review-queue",
    "--reason",
    `Read group ${title}`,
    "--json",
  ]);
  const interpreted = interpretTabGroupResponse(raw);
  if ("failure" in interpreted) {
    return interpreted;
  }
  return extractNamedGroup(interpreted["tab-group"], title);
};

/** Reconciles the tab group `title` to `targetUrls` via protocol `2` `apply`. */
export const setGroup = async (
  title: string,
  groupId: number | null,
  targetUrls: readonly string[],
  targetFlags: readonly string[],
  env: Pick<ReviewQueueEnv, "runTabGroup">,
): Promise<ReconcileResult> => {
  const change =
    groupId !== null
      ? targetUrls.length === 0
        ? { kind: "group", id: groupId, to: null }
        : {
            kind: "group",
            id: groupId,
            mode: "replace",
            to: {
              title,
              tabs: targetUrls.map((url) => ({ url })),
            },
          }
      : {
          kind: "group",
          to: {
            createWindow: true,
            title,
            tabs: targetUrls.map((url) => ({ url })),
          },
        };
  const payload = JSON.stringify({
    protocol: PROTOCOL_VERSION,
    command: "apply",
    meta: {
      caller: "review-queue",
      reason: `Reconcile ${title} (${targetUrls.length} tab${targetUrls.length === 1 ? "" : "s"})`,
    },
    waitForLoad: true,
    changes: [change],
  });
  const raw = await env.runTabGroup(
    ["apply", ...targetFlags, "--from", "-", "--json"],
    payload,
  );
  const interpreted = interpretTabGroupResponse(raw);
  if ("failure" in interpreted) {
    return { failure: interpreted.failure };
  }
  return { "tab-group": interpreted["tab-group"] };
};

export const reconcile = async (
  options: Pick<
    ReviewQueueOptions,
    | "group"
    | "announce"
    | "announceSound"
    | "notify"
    | "sound"
    | "browser"
    | "pid"
    | "socket"
  >,
  items: readonly QueueItem[],
  env: ReviewQueueEnv,
): Promise<ReconcileResult> => {
  const title = options.group;
  const targetFlags = targetArgs(options);
  const targetUrls = groupUrls(items);
  const current = await readGroup(title, targetFlags, env);
  if ("failure" in current) {
    return { failure: current.failure };
  }
  if (!needsSet(current.pages, targetUrls)) {
    return { unchanged: true };
  }
  const announceNote = options.announce
    ? announcement(title, targetUrls)
    : null;
  const announced: Notification | undefined =
    announceNote === null
      ? undefined
      : {
          ...announceNote,
          ...(await sendAnnouncement(announceNote, options.announceSound, env)),
        };
  const setOutcome = await setGroup(
    title,
    current.groupId,
    targetUrls,
    targetFlags,
    env,
  );
  const readyNote =
    options.notify && setOutcome["tab-group"] !== undefined
      ? notification(items)
      : null;
  const told: Notification | undefined =
    readyNote === null
      ? undefined
      : {
          ...readyNote,
          ...(await sendNotification(readyNote, options.sound, env)),
        };
  return {
    ...setOutcome,
    ...(announced === undefined ? {} : { announcement: announced }),
    ...(told === undefined ? {} : { notification: told }),
  };
};

const fetchItemState = async (
  item: QueueItem,
  runProcess: RunProcess,
): Promise<QueueItem> => {
  if (item.done === true) {
    return item;
  }
  const ref = githubRef(item.url);
  if (ref === null) {
    return item;
  }
  const result = await runProcess([
    "gh",
    ref.type === "pr" ? "pr" : "issue",
    "view",
    ref.url,
    "--json",
    "state",
    "--jq",
    ".state",
  ]);
  if (result !== null && result.exit === 0) {
    return { ...item, state: result.stdout.trim() };
  }
  return {
    ...item,
    "state-error": (result?.stderr ?? "gh failed").trim(),
  };
};

const fetchOpenPrs = async (
  repo: string,
  runProcess: RunProcess,
): Promise<readonly OpenPr[]> => {
  const result = await runProcess([
    "gh",
    "pr",
    "list",
    "--repo",
    repo,
    "--state",
    "open",
    "--limit",
    "500",
    "--json",
    "url,baseRefName,headRefName",
  ]);
  if (result === null || result.exit !== 0) {
    return [];
  }
  try {
    const parsed: unknown = JSON.parse(result.stdout);
    if (!Array.isArray(parsed)) {
      return [];
    }
    const prs: OpenPr[] = [];
    for (const entry of parsed) {
      if (
        typeof entry === "object" &&
        entry !== null &&
        typeof (entry as Record<string, unknown>).url === "string" &&
        typeof (entry as Record<string, unknown>).baseRefName === "string" &&
        typeof (entry as Record<string, unknown>).headRefName === "string"
      ) {
        const rec = entry as Record<string, string>;
        prs.push({
          url: rec.url ?? "",
          base: rec.baseRefName ?? "",
          head: rec.headRefName ?? "",
        });
      }
    }
    return prs;
  } catch {
    return [];
  }
};

type QueueCodec = {
  readonly parse: (text: string) => unknown;
  readonly render: (data: unknown) => string;
};

const QUEUE_CODECS: Readonly<Record<QueueFormat, QueueCodec>> = {
  json: {
    parse: (text) => JSON.parse(text),
    render: (data) => `${JSON.stringify(data, null, 2)}\n`,
  },
  edn: {
    parse: parseEdn,
    render: (data) => `${formatEdn(data)}\n`,
  },
};

export const runReviewQueue = async (
  options: ReviewQueueOptions,
  io: ReviewQueueIo,
): Promise<CommandOutput> => {
  const format: QueueFormat =
    options.format ??
    (options.file !== undefined && options.file.endsWith(".json")
      ? "json"
      : "edn");

  let rawText: string;
  try {
    rawText = await io.readQueueText(options.file);
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return {
      stdout: "",
      stderr: `review-queue: cannot read queue: ${message}\n`,
      status: EXIT.usage,
    };
  }

  let parsed: unknown;
  try {
    parsed = QUEUE_CODECS[format].parse(rawText);
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return {
      stdout: "",
      stderr: `review-queue: invalid ${format.toUpperCase()}: ${message}\n`,
      status: EXIT.usage,
    };
  }

  if (!Array.isArray(parsed)) {
    return {
      stdout: "",
      stderr: "review-queue: queue must be a list of items\n",
      status: EXIT.usage,
    };
  }

  const normalized = normalize(parsed);
  const itemProblems = problems(normalized);
  if (itemProblems.length > 0) {
    return {
      stdout: "",
      stderr: `${itemProblems.join("\n")}\n`,
      status: EXIT.usage,
    };
  }

  const validItems = normalized as readonly QueueItem[];
  const enriched = options.noFetch
    ? validItems
    : withStacks(
        await Promise.all(
          validItems.map((item) => fetchItemState(item, io.runProcess)),
        ),
        (
          await Promise.all(
            prRepos(validItems).map((repo) =>
              fetchOpenPrs(repo, io.runProcess),
            ),
          )
        ).flat(),
      );

  const queuePlan = plan(options.chunkSize, enriched);
  const result = await reconcile(
    options,
    groupItems(queuePlan, options.chunkMode),
    io,
  );
  const { warnings, exit } = report(result);
  const stderr = warnings.map((line) => `review-queue: ${line}\n`).join("");
  const stdout = QUEUE_CODECS[format].render({ ...queuePlan, ...result });
  return { stdout, stderr, status: exit };
};
