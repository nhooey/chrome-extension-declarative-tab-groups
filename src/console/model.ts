// Pure state, filtering, search, and human-formatting helpers for the
// toolbar command console, using native `Intl.RelativeTimeFormat` and
// `pretty-ms`. Zero DOM or Chrome API dependencies.

import prettyMs from "pretty-ms";

import type { HistoryEntry } from "../extension/history.ts";

export const FEED_FILTERS = [
  "mutations",
  "problems",
  "all",
  "queries",
] as const;
export type FeedFilter = (typeof FEED_FILTERS)[number];

export const FEED_FILTER_LABELS: Readonly<Record<FeedFilter, string>> = {
  mutations: "Mutations",
  problems: "Failures & Skips",
  all: "All",
  queries: "Queries",
};

const RELATIVE_TIME = new Intl.RelativeTimeFormat("en", {
  numeric: "auto",
  style: "short",
});

const RELATIVE_UNITS: readonly (readonly [
  unit: Intl.RelativeTimeFormatUnit,
  seconds: number,
])[] = [
  ["day", 86_400],
  ["hour", 3_600],
  ["minute", 60],
  ["second", 1],
];

/** Whether `entry` belongs in the selected feed filter tab. */
export const matchesFilter = (
  entry: HistoryEntry,
  filter: FeedFilter,
): boolean => {
  switch (filter) {
    case "all":
      return true;
    case "mutations":
      return entry.request.command === "apply";
    case "queries":
      return entry.request.command === "query";
    case "problems":
      return (
        entry.summary.status === "aborted" ||
        entry.summary.status === "error" ||
        (entry.summary.counts.skipped ?? 0) > 0 ||
        (entry.summary.counts.failed ?? 0) > 0
      );
  }
};

const searchableText = (entry: HistoryEntry): string => {
  const meta = entry.request.meta;
  const tabBits = entry.summary.affectedTabs.flatMap((t) => [
    t.title,
    t.url,
    t.groupTitle ?? "",
    t.action,
    t.reason ?? "",
    ...(t.transitions ?? []),
  ]);
  return [
    entry.request.command,
    entry.source,
    entry.summary.headline,
    entry.summary.status,
    meta?.caller ?? "",
    meta?.reason ?? "",
    ...tabBits,
    JSON.stringify(entry.request),
  ]
    .join(" ")
    .toLowerCase();
};

/** Case-insensitive substring search across summary, provenance, tabs, and request JSON. */
export const matchesSearch = (
  entry: HistoryEntry,
  rawQuery: string,
): boolean => {
  const needle = rawQuery.trim().toLowerCase();
  return needle === "" || searchableText(entry).includes(needle);
};

/** Filters history entries by active tab and search box text. */
export const filterEntries = (
  entries: readonly HistoryEntry[],
  filter: FeedFilter,
  search: string,
): readonly HistoryEntry[] =>
  entries.filter(
    (entry) => matchesFilter(entry, filter) && matchesSearch(entry, search),
  );

/** Counts matching entries for every filter tab badge. */
export const countByFilter = (
  entries: readonly HistoryEntry[],
): Readonly<Record<FeedFilter, number>> => ({
  mutations: entries.filter((e) => matchesFilter(e, "mutations")).length,
  problems: entries.filter((e) => matchesFilter(e, "problems")).length,
  all: entries.length,
  queries: entries.filter((e) => matchesFilter(e, "queries")).length,
});

/** Human-friendly relative timestamp via native `Intl.RelativeTimeFormat`. */
export const formatRelativeAge = (
  timestampMs: number,
  nowMs: number,
): string => {
  const diffSec = Math.max(0, Math.floor((nowMs - timestampMs) / 1000));
  if (diffSec < 5) {
    return RELATIVE_TIME.format(0, "second");
  }
  const match =
    RELATIVE_UNITS.find(([, seconds]) => diffSec >= seconds) ??
    RELATIVE_UNITS[RELATIVE_UNITS.length - 1]!;
  return RELATIVE_TIME.format(-Math.floor(diffSec / match[1]), match[0]);
};

/** Human-friendly idle age badge for a tab's `lastAccessed` timestamp via `pretty-ms`. */
export const formatIdleAge = (
  lastAccessedMs: number | null | undefined,
  nowMs: number,
): string | null => {
  if (
    lastAccessedMs === null ||
    lastAccessedMs === undefined ||
    !Number.isFinite(lastAccessedMs)
  ) {
    return null;
  }
  const ageMs = Math.max(0, nowMs - lastAccessedMs);
  return ageMs < 60_000
    ? "idle <1m"
    : `idle ${prettyMs(ageMs, { compact: true })}`;
};

/** Formats a request execution duration via `pretty-ms`. */
export const formatDuration = (durationMs: number): string =>
  prettyMs(Math.max(0, Math.round(durationMs)));
