// Pure logic of `review-queue`: item validation, ordering, stack detection,
// topic chunking, tab-group reconciliation decisions, notifications, and
// response/report formatting. No I/O.

import type { ExecResult } from "./applescript.ts";
import { PROGRAM } from "./help.ts";

const DEFAULT_KIND_PRIORITY = 3;

export const QUEUE_KIND_PRIORITY = {
  decision: 0,
  draft: DEFAULT_KIND_PRIORITY,
  merge: 2,
  report: 1,
  review: DEFAULT_KIND_PRIORITY,
} as const;

export type QueueKind = keyof typeof QUEUE_KIND_PRIORITY;
export const QUEUE_KINDS = Object.keys(
  QUEUE_KIND_PRIORITY,
) as readonly QueueKind[];

export const CHUNK_MODES = ["current-only", "all-open"] as const;
export type ChunkMode = (typeof CHUNK_MODES)[number];

export const QUEUE_FORMATS = ["edn", "json"] as const;
export type QueueFormat = (typeof QUEUE_FORMATS)[number];

const KIND_SET: ReadonlySet<string> = new Set(QUEUE_KINDS);
const FINISHED_STATES: ReadonlySet<string> = new Set(["MERGED", "CLOSED"]);
const GITHUB_SECTIONS: Readonly<Record<string, GithubRef["type"]>> = {
  pull: "pr",
  issues: "issue",
};

export type QueueItem = Readonly<Record<string, unknown>> & {
  readonly url: string;
  readonly kind: string;
  readonly topic: string;
  readonly priority?: number;
  readonly stack?: number;
  readonly "stack-id"?: string;
  readonly label?: string;
  readonly done?: boolean;
  readonly deferred?: boolean;
  readonly state?: string;
  readonly "state-error"?: string;
};

export type QueueChunk = {
  readonly chunk: number;
  readonly topic: string;
  readonly items: readonly QueueItem[];
};

export type QueuePlan = {
  readonly chunks: readonly QueueChunk[];
  readonly finished: readonly QueueItem[];
};

export type GithubRef = {
  readonly type: "pr" | "issue";
  readonly url: string;
};

export type OpenPr = {
  readonly url: string;
  readonly base: string;
  readonly head: string;
};

export type StackPosition = {
  readonly "stack-id": string;
  readonly stack: number;
};

export type Notification = {
  readonly title: string;
  readonly message: string;
  readonly url?: string;
  readonly group: string;
  readonly delivered?: boolean;
};

export type TabGroupData = Readonly<Record<string, unknown>> & {
  readonly windows?: readonly unknown[];
  readonly applied?: readonly unknown[];
  readonly skipped?: readonly unknown[];
};

export type TabGroupResponse =
  | { readonly "tab-group": TabGroupData }
  | { readonly failure: string; readonly code?: string };

export type ReconcileResult = {
  readonly unchanged?: boolean;
  readonly "tab-group"?: TabGroupData;
  readonly failure?: string;
  readonly announcement?: Notification;
  readonly notification?: Notification;
};

export const INSTALL_HINT =
  "Install the package from https://github.com/nhooey/chrome-extension-declarative-tab-groups, " +
  "run `declarative-tab-groups install`, then load the unpacked extension in Google Chrome " +
  "from the path it prints.";

const isRecord = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** Normalizes parsed queue items, stripping any leading `:` from `kind`. */
export const normalize = (
  items: readonly unknown[],
): readonly Record<string, unknown>[] =>
  items.map((item) => {
    if (!isRecord(item)) {
      return {};
    }
    const kind = item.kind;
    if (typeof kind === "string" && kind.startsWith(":")) {
      return { ...item, kind: kind.slice(1) };
    }
    return { ...item };
  });

/**
 * Whether `url` is one a tab group can open: `http` or `https`, with a host,
 * and no space, control character, or backslash.
 */
export const isWebUrl = (url: string): boolean => {
  for (let i = 0; i < url.length; i += 1) {
    const code = url.charCodeAt(i);
    if (code <= 0x20 || code === 0x7f || code === 0x5c) {
      return false;
    }
  }
  const parsed = URL.parse(url);
  if (parsed === null) {
    return false;
  }
  return (
    (parsed.protocol === "http:" || parsed.protocol === "https:") &&
    parsed.hostname !== ""
  );
};

/** Validation problems for each item, 1-indexed. */
export const problems = (
  items: readonly Readonly<Record<string, unknown>>[],
): readonly string[] => {
  const result: string[] = [];
  const kindList = QUEUE_KINDS.join(", ");
  items.forEach((item, index) => {
    const n = index + 1;
    const kind = item.kind;
    if (typeof kind !== "string" || !KIND_SET.has(kind)) {
      result.push(`item ${n}: :kind must be one of ${kindList}`);
    }
    const url = item.url;
    if (typeof url !== "string") {
      result.push(`item ${n}: :url is missing`);
    } else if (!isWebUrl(url)) {
      result.push(`item ${n}: :url must be an http or https URL with no space`);
    }
    if (typeof item.topic !== "string") {
      result.push(`item ${n}: :topic is missing`);
    }
  });
  return result;
};

/** Numeric priority of an item (lower first). */
export const priority = (item: QueueItem): number =>
  typeof item.priority === "number"
    ? item.priority
    : Object.hasOwn(QUEUE_KIND_PRIORITY, item.kind)
      ? QUEUE_KIND_PRIORITY[item.kind as QueueKind]
      : DEFAULT_KIND_PRIORITY;

/** Whether an item is finished (`done: true` or GitHub state MERGED/CLOSED). */
export const isFinished = (item: QueueItem): boolean =>
  item.done === true ||
  (typeof item.state === "string" && FINISHED_STATES.has(item.state));

/** Internal stack identity key: explicit `stack-id`, else topic when `stack` is set. */
const stackKey = (item: QueueItem): string | null => {
  if (typeof item["stack-id"] === "string" && item["stack-id"] !== "") {
    return `id:${item["stack-id"]}`;
  }
  if (typeof item.stack === "number") {
    return `topic:${item.topic}`;
  }
  return null;
};

const tierKey = (item: QueueItem): string =>
  `${item.deferred ? "1" : "0"}:${priority(item)}`;

const compareTuples = (a: readonly number[], b: readonly number[]): number => {
  const len = Math.min(a.length, b.length);
  for (let i = 0; i < len; i += 1) {
    const diff = (a[i] ?? 0) - (b[i] ?? 0);
    if (diff !== 0) {
      return diff;
    }
  }
  return a.length - b.length;
};

const topicRanks = (
  items: readonly QueueItem[],
): ReadonlyMap<string, number> => {
  const ranks = new Map<string, number>();
  for (const item of items) {
    if (!ranks.has(item.topic)) {
      ranks.set(item.topic, ranks.size);
    }
  }
  return ranks;
};

type IndexedItem = {
  readonly item: QueueItem;
  readonly index: number;
  readonly anchor: number;
};

/**
 * Deferred items last, then by priority; within a priority, topics in the
 * order they first appear, one-item topics after bigger ones. A stack sits
 * where its first member is, bottom first, with nothing between.
 */
export const ordered = (items: readonly QueueItem[]): readonly QueueItem[] => {
  const firstRank = topicRanks(items);
  const indexed: readonly IndexedItem[] = items.map((item, index) => ({
    item,
    index,
    anchor: index,
  }));

  const stackKeyTuple = (entry: IndexedItem): readonly number[] => [
    entry.item.deferred ? 1 : 0,
    priority(entry.item),
    firstRank.get(entry.item.topic) ?? 0,
    entry.index,
  ];

  const firstMember = new Map<string, IndexedItem>();
  for (const entry of indexed) {
    const key = stackKey(entry.item);
    if (key === null) {
      continue;
    }
    const existing = firstMember.get(key);
    if (
      existing === undefined ||
      compareTuples(stackKeyTuple(entry), stackKeyTuple(existing)) < 0
    ) {
      firstMember.set(key, entry);
    }
  }

  const joined: readonly IndexedItem[] = indexed.map((entry) => {
    const key = stackKey(entry.item);
    const anchor = key === null ? undefined : firstMember.get(key);
    if (anchor === undefined) {
      return entry;
    }
    const base: Record<string, unknown> = {
      ...entry.item,
      topic: anchor.item.topic,
      priority: priority(anchor.item),
    };
    if (anchor.item.deferred) {
      base.deferred = true;
    } else {
      delete base.deferred;
    }
    return {
      item: base as QueueItem,
      index: entry.index,
      anchor: anchor.index,
    };
  });

  const ranks = topicRanks(joined.map((entry) => entry.item));
  const topicSize = new Map<string, number>();
  for (const { item } of joined) {
    const key = `${tierKey(item)}\0${item.topic}`;
    topicSize.set(key, (topicSize.get(key) ?? 0) + 1);
  }

  const sortTuple = (entry: IndexedItem): readonly number[] => {
    const sizeKey = `${tierKey(entry.item)}\0${entry.item.topic}`;
    return [
      entry.item.deferred ? 1 : 0,
      priority(entry.item),
      topicSize.get(sizeKey) === 1 ? 1 : 0,
      ranks.get(entry.item.topic) ?? 0,
      entry.anchor,
      typeof entry.item.stack === "number" ? entry.item.stack : 0,
      entry.index,
    ];
  };

  return joined
    .toSorted((a, b) => compareTuples(sortTuple(a), sortTuple(b)))
    .map((entry) => entry.item);
};

const stackUnits = (
  items: readonly QueueItem[],
): readonly (readonly QueueItem[])[] => {
  const units: QueueItem[][] = [];
  for (const item of items) {
    const key = stackKey(item);
    const last = units.at(-1);
    const lastFirst = last?.[0];
    if (
      key !== null &&
      last !== undefined &&
      lastFirst !== undefined &&
      stackKey(lastFirst) === key
    ) {
      last.push(item);
    } else {
      units.push([item]);
    }
  }
  return units;
};

const splitEvenly = (
  size: number,
  items: readonly QueueItem[],
): readonly (readonly QueueItem[])[] => {
  const acc: (readonly QueueItem[])[] = [];
  let remaining = stackUnits(items);
  let left = items.length;
  let pieces = Math.floor((left + size - 1) / size);
  while (remaining.length > 0) {
    const denom = Math.max(pieces, 1);
    const target = Math.floor((left + denom - 1) / denom);
    const taken: QueueItem[] = [];
    let used = 0;
    for (const unit of remaining) {
      if (taken.length > 0 && taken.length + unit.length > target) {
        break;
      }
      taken.push(...unit);
      used += 1;
    }
    acc.push(taken);
    remaining = remaining.slice(used);
    left -= taken.length;
    pieces -= 1;
  }
  return acc;
};

const partitionByTierAndTopic = (
  items: readonly QueueItem[],
): readonly (readonly QueueItem[])[] => {
  const groups: QueueItem[][] = [];
  let prevKey: string | null = null;
  for (const item of items) {
    const key = `${tierKey(item)}\0${item.topic}`;
    const last = groups.at(-1);
    if (key === prevKey && last !== undefined) {
      last.push(item);
    } else {
      groups.push([item]);
      prevKey = key;
    }
  }
  return groups;
};

const gatherSingles = (
  groups: readonly (readonly QueueItem[])[],
): readonly (readonly QueueItem[])[] => {
  const result: (readonly QueueItem[])[] = [];
  let pendingSingles: QueueItem[] = [];
  for (const group of groups) {
    if (group.length === 1) {
      pendingSingles.push(...group);
    } else {
      if (pendingSingles.length > 0) {
        result.push(pendingSingles);
        pendingSingles = [];
      }
      result.push(group);
    }
  }
  if (pendingSingles.length > 0) {
    result.push(pendingSingles);
  }
  return result;
};

const chunkTopic = (items: readonly QueueItem[]): string => {
  const topics = [...new Set(items.map((item) => item.topic))];
  return topics.length === 1 ? (topics[0] ?? "mixed") : "mixed";
};

/**
 * Chunks unfinished items in order, returning `{ chunks, finished }`.
 * Each chunk is one topic, except adjacent one-item topics share a `mixed` chunk.
 */
export const plan = (size: number, items: readonly QueueItem[]): QueuePlan => {
  const finished = items.filter(isFinished);
  const remaining = items.filter((item) => !isFinished(item));
  const grouped = gatherSingles(partitionByTierAndTopic(ordered(remaining)));
  const pieces = grouped.flatMap((group) => splitEvenly(size, group));
  const chunks: readonly QueueChunk[] = pieces.map((xs, index) => ({
    chunk: index + 1,
    topic: chunkTopic(xs),
    items: xs,
  }));
  return { chunks, finished };
};

/** The GitHub pull request or issue a `github.com` URL points at, or `null`. */
export const githubRef = (url: string): GithubRef | null => {
  const parsed = URL.parse(url);
  if (parsed === null || parsed.hostname !== "github.com") {
    return null;
  }
  const parts = parsed.pathname.split("/");
  const owner = parts[1];
  const repo = parts[2];
  const section = parts[3];
  const number = parts[4];
  const type =
    section !== undefined && Object.hasOwn(GITHUB_SECTIONS, section)
      ? GITHUB_SECTIONS[section]
      : undefined;
  if (
    !owner ||
    !repo ||
    type === undefined ||
    !number ||
    !/^\d+$/.test(number)
  ) {
    return null;
  }
  return {
    type,
    url: `https://github.com/${owner}/${repo}/${section}/${number}`,
  };
};

/**
 * Canonical identity of a URL: the pull request or issue URL, else the URL
 * without its query, fragment, or trailing slash.
 */
export const page = (url: string): string => {
  const ref = githubRef(url);
  if (ref !== null) {
    return ref.url;
  }
  const parsed = URL.parse(url);
  if (parsed === null) {
    return url;
  }
  const path = parsed.pathname.endsWith("/")
    ? parsed.pathname.slice(0, -1)
    : parsed.pathname;
  return `${parsed.protocol}//${parsed.hostname}${path}`;
};

const repoOf = (url: string): string => {
  const refUrl = githubRef(url)?.url ?? "";
  const idx = refUrl.lastIndexOf("/pull/");
  return idx === -1 ? "" : refUrl.slice(0, idx);
};

/** Distinct repositories of the queue's pull requests, as `github.com/owner/name`. */
export const prRepos = (items: readonly QueueItem[]): readonly string[] => {
  const repos = new Set<string>();
  for (const item of items) {
    const ref = githubRef(item.url);
    if (ref?.type === "pr") {
      const repo = repoOf(item.url);
      if (repo.startsWith("https://")) {
        repos.add(repo.slice("https://".length));
      }
    }
  }
  return [...repos];
};

/**
 * Detects stacks of 2+ open PRs where one PR's `base` equals another's `head`
 * in the same repository. Maps each member URL to `{ "stack-id", stack }`.
 */
export const stackInfo = (
  openPrs: readonly OpenPr[],
): ReadonlyMap<string, StackPosition> => {
  const byRepo = new Map<string, OpenPr[]>();
  for (const pr of openPrs) {
    const repo = repoOf(pr.url);
    const list = byRepo.get(repo);
    if (list === undefined) {
      byRepo.set(repo, [pr]);
    } else {
      list.push(pr);
    }
  }

  const result = new Map<string, StackPosition>();
  for (const prs of byRepo.values()) {
    const byHead = new Map<string, OpenPr>(prs.map((pr) => [pr.head, pr]));
    const placed: (readonly [string, StackPosition])[] = [];
    const sizes = new Map<string, number>();

    for (const pr of prs) {
      const chain: OpenPr[] = [];
      let current: OpenPr | undefined = pr;
      while (current !== undefined && chain.length <= prs.length) {
        chain.push(current);
        const parent = byHead.get(current.base);
        current =
          parent !== undefined && parent !== current ? parent : undefined;
      }
      const bottom = chain.at(-1) ?? pr;
      const position: StackPosition = {
        "stack-id": bottom.url,
        stack: chain.length,
      };
      placed.push([pr.url, position]);
      sizes.set(bottom.url, (sizes.get(bottom.url) ?? 0) + 1);
    }

    for (const [url, pos] of placed) {
      if ((sizes.get(pos["stack-id"]) ?? 0) > 1) {
        result.set(url, pos);
      }
    }
  }
  return result;
};

/**
 * Adds stack positions from `openPrs` and pulls in open stack members missing
 * from `items`, inheriting `kind`, `topic`, `priority`, and `deferred` from
 * the stack's first member in `items`. An item's own `stack-id`/`stack` win.
 */
export const withStacks = (
  items: readonly QueueItem[],
  openPrs: readonly OpenPr[],
): readonly QueueItem[] => {
  const info = stackInfo(openPrs);
  const placed: readonly QueueItem[] = items.map((item) => {
    const stackPos = info.get(page(item.url));
    return stackPos === undefined ? item : { ...stackPos, ...item };
  });
  const present = new Set(placed.map((item) => page(item.url)));
  const firstMember = new Map<string, QueueItem>();
  for (const item of placed) {
    const sid = item["stack-id"];
    if (typeof sid === "string" && !firstMember.has(sid)) {
      firstMember.set(sid, item);
    }
  }

  const extras: QueueItem[] = [];
  for (const pr of openPrs) {
    const s = info.get(pr.url);
    if (s === undefined || present.has(pr.url)) {
      continue;
    }
    const anchor = firstMember.get(s["stack-id"]);
    if (anchor === undefined) {
      continue;
    }
    extras.push({
      kind: anchor.kind,
      topic: anchor.topic,
      ...(anchor.priority === undefined ? {} : { priority: anchor.priority }),
      ...(anchor.deferred === undefined ? {} : { deferred: anchor.deferred }),
      url: pr.url,
      "stack-id": s["stack-id"],
      stack: s.stack,
    });
  }

  extras.sort((a, b) => {
    const sidCmp = (a["stack-id"] ?? "").localeCompare(b["stack-id"] ?? "");
    return sidCmp !== 0 ? sidCmp : (a.stack ?? 0) - (b.stack ?? 0);
  });

  return [...placed, ...extras];
};

const plainUrl = (url: string): string => githubRef(url)?.url ?? url;

/** Items the tab group holds: the first chunk's, or every chunk's under `all-open`. */
export const groupItems = (
  queuePlan: QueuePlan,
  mode: ChunkMode,
): readonly QueueItem[] =>
  mode === "all-open"
    ? queuePlan.chunks.flatMap((chunk) => chunk.items)
    : (queuePlan.chunks[0]?.items ?? []);

/** Ordered plain URLs for the tab group (PRs on Overview). */
export const groupUrls = (items: readonly QueueItem[]): readonly string[] =>
  items.map((item) => plainUrl(item.url));

/** Whether a group holding `pages` (or `null` if absent) must be set to `targetUrls`. */
export const needsSet = (
  pages: readonly string[] | null,
  targetUrls: readonly string[],
): boolean => {
  const same =
    pages !== null &&
    pages.length === targetUrls.length &&
    pages.every((url, index) => url === targetUrls[index]);
  return (
    !same && ((pages !== null && pages.length > 0) || targetUrls.length > 0)
  );
};

const labelOf = (item: QueueItem): string => {
  if (typeof item.label === "string" && item.label !== "") {
    return item.label;
  }
  const ref = githubRef(item.url);
  if (ref !== null) {
    const parts = ref.url.slice("https://github.com".length).split("/");
    const owner = parts[1] ?? "";
    const repo = parts[2] ?? "";
    const number = parts[4] ?? "";
    return `${owner}/${repo}#${number}`;
  }
  return item.url;
};

/** The "Review ready" notification once the group holds `items`, or `null` if empty. */
export const notification = (
  items: readonly QueueItem[],
): Notification | null => {
  const first = items[0];
  if (first === undefined) {
    return null;
  }
  return {
    title: "Review ready",
    message: `${items.length} to review: ${labelOf(first)}`,
    url: plainUrl(first.url),
    group: "review",
  };
};

/** The pre-load announcement for `title` and `targetUrls`, or `null` if empty. */
export const announcement = (
  title: string,
  targetUrls: readonly string[],
): Notification | null => {
  if (targetUrls.length === 0) {
    return null;
  }
  const plural = targetUrls.length > 1 ? "s" : "";
  return {
    title: "Review queue",
    message: `Loading ${targetUrls.length} review item${plural} into the ${title} tab group`,
    group: "review-start",
  };
};

/** Whether `terminal-notifier -list <group>` output shows a row for `group`. */
export const delivered = (group: string, output: string): boolean =>
  output
    .split(/\r?\n/)
    .slice(1)
    .some((line) => line.split("\t")[0] === group);

/** Extracts the single matching named group from a protocol `2` `query` body. */
export const extractNamedGroup = (
  data: TabGroupData,
  title: string,
):
  | {
      readonly groupId: number | null;
      readonly pages: readonly string[] | null;
    }
  | { readonly failure: string } => {
  const rawWindows = Array.isArray(data.windows) ? data.windows : [];
  const groups = rawWindows.flatMap((win) => {
    if (!isRecord(win) || !Array.isArray(win.items)) {
      return [];
    }
    return win.items.flatMap((item) => {
      if (
        !isRecord(item) ||
        item.kind !== "group" ||
        item.title !== title ||
        typeof item.id !== "number"
      ) {
        return [];
      }
      const tabs = Array.isArray(item.tabs)
        ? item.tabs.flatMap((t) =>
            isRecord(t) && typeof t.url === "string" ? [t.url] : [],
          )
        : [];
      return [{ id: item.id, tabs }];
    });
  });
  if (groups.length === 0) {
    return { groupId: null, pages: null };
  }
  if (groups.length > 1) {
    return {
      failure: `${groups.length} tab groups are titled ${JSON.stringify(title)}`,
    };
  }
  return { groupId: groups[0]!.id, pages: groups[0]!.tabs };
};

/** Interprets the output of `declarative-tab-groups query|apply --json`. */
export const interpretTabGroupResponse = (
  result: ExecResult,
): TabGroupResponse => {
  let answer: Readonly<Record<string, unknown>> | null = null;
  try {
    const parsed: unknown = JSON.parse(result.stdout);
    if (isRecord(parsed)) {
      answer = parsed;
    }
  } catch {
    answer = null;
  }
  const errObj =
    answer !== null && isRecord(answer.error) ? answer.error : null;
  const code = typeof errObj?.code === "string" ? errObj.code : undefined;
  const message =
    typeof errObj?.message === "string" ? errObj.message : undefined;
  const said =
    code !== undefined ? `${code}: ${message ?? ""}` : result.stderr.trim();
  const fail = (text: string): TabGroupResponse =>
    code === undefined ? { failure: text } : { failure: text, code };

  if (result.exit === 4) {
    return fail(
      `${PROGRAM} can't reach Google Chrome's extension (${said}); start Google Chrome with the extension. ${INSTALL_HINT}`,
    );
  }
  if (result.exit === 2) {
    return fail(`${PROGRAM} refused its arguments: ${said}`);
  }
  if (answer === null) {
    const parts = [result.stdout.trim(), result.stderr.trim()].filter(
      (part) => part !== "",
    );
    return fail(
      `${PROGRAM} exited ${result.exit} without a JSON response: ${parts.join(" ")}`,
    );
  }
  if ((result.exit === 0 || result.exit === 3) && answer.ok === true) {
    const { protocol: _p, ok: _o, command: _c, ...rest } = answer;
    return { "tab-group": rest as TabGroupData };
  }
  return fail(`${PROGRAM} failed: ${said}`);
};

/** Warnings to print on standard error and exit status (1 on failure, else 0). */
export const report = (
  result: ReconcileResult,
): { readonly warnings: readonly string[]; readonly exit: number } => {
  const warnings: string[] = [];
  if (result.announcement?.delivered === false) {
    warnings.push("the announcement notification wasn't delivered");
  }
  if (result.notification?.delivered === false) {
    warnings.push("the Review ready notification wasn't delivered");
  }
  const skipped = Array.isArray(result["tab-group"]?.skipped)
    ? result["tab-group"].skipped
    : [];
  for (const entry of skipped) {
    if (isRecord(entry) && entry.reason === "unsubmitted-form") {
      warnings.push(
        `left open for its unsubmitted form: ${String(entry.message ?? "")}`,
      );
    }
  }
  if (result.failure !== undefined) {
    warnings.push(result.failure);
  }
  return { warnings, exit: result.failure !== undefined ? 1 : 0 };
};
