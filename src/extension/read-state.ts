// Thin Chrome observation edge: reads normal windows, groups, versions,
// and targeted unsubmitted-form states, then hands plain values to pure
// `buildBrowserState`. Reading never focuses any window or activates a tab.

import type { BrowserInfo, FormState } from "../protocol/index.ts";
import { tabFormState } from "./form-check.ts";
import { type BrowserState, buildBrowserState } from "./state.ts";
import {
  type ChromeTab,
  type Edge,
  type TabStrip,
  within,
} from "./tab-strip.ts";

/** How long one tab's form check may take before the tab counts as `unchecked`. */
export const FORM_CHECK_TIMEOUT_MS = 5_000;

export type Versions = {
  readonly extension: string;
  readonly browser: BrowserInfo;
};

/**
 * The form check of one tab: `unchecked` without running it on a tab that
 * is discarded, frozen or unloaded, else the fold of every frame's answer,
 * and `unchecked` when Chrome refuses to run it or it has not answered
 * within `FORM_CHECK_TIMEOUT_MS`.
 */
export const formStateOf = async (
  edge: Edge,
  tab: ChromeTab & { readonly id: number },
): Promise<FormState> => {
  if (tab.discarded || tab.frozen === true || tab.status === "unloaded") {
    return "unchecked";
  }
  edge.signal?.throwIfAborted();
  const check = edge.tabStrip.scripting
    .executeScript({ target: { tabId: tab.id, allFrames: true } })
    .then(tabFormState, (): FormState => "unchecked");
  return within(edge.clock, FORM_CHECK_TIMEOUT_MS, check, "unchecked");
};

/** The last-focused normal window's id; null when there is none. */
export const lastFocusedWindow = async (
  tabStrip: TabStrip,
): Promise<number | null> => {
  try {
    return (
      (await tabStrip.windows.getLastFocused({ windowTypes: ["normal"] })).id ??
      null
    );
  } catch {
    return null;
  }
};

export type ObserveOptions = {
  /** Skip window/group/tab queries completely (used by `query` `depth: "meta"`). */
  readonly metaOnly?: boolean;
  /** Selects which tab IDs require `formStateOf`, or `"all"` for every tab. */
  readonly formTargets?: "all" | ((state: BrowserState) => ReadonlySet<number>);
};

/** Observes Chrome into an immutable `BrowserState`. */
export const observeBrowser = async (
  edge: Edge,
  versions: () => Promise<Versions>,
  options: ObserveOptions = {},
): Promise<BrowserState> => {
  edge.signal?.throwIfAborted();
  const capturedAt = edge.clock.now();
  if (options.metaOnly === true) {
    const meta = await versions();
    return buildBrowserState({
      capturedAt,
      extension: meta.extension,
      browser: meta.browser,
      lastFocusedWindowId: null,
      rawWindows: [],
      rawGroups: [],
    });
  }
  const [rawWindows, rawGroups, lastFocusedWindowId, meta] = await Promise.all([
    edge.tabStrip.windows.getAll({ windowTypes: ["normal"], populate: true }),
    edge.tabStrip.tabGroups.query({}),
    lastFocusedWindow(edge.tabStrip),
    versions(),
  ]);
  edge.signal?.throwIfAborted();
  const initial = buildBrowserState({
    capturedAt,
    extension: meta.extension,
    browser: meta.browser,
    lastFocusedWindowId,
    rawWindows,
    rawGroups,
  });
  const selector = options.formTargets;
  if (selector === undefined) {
    return initial;
  }
  const allTabs = rawWindows.flatMap((win) =>
    (win.tabs ?? []).flatMap((t) =>
      t.id === undefined ? [] : [{ ...t, id: t.id }],
    ),
  );
  const targetIds = selector === "all" ? null : selector(initial);
  const tabsToCheck =
    targetIds === null ? allTabs : allTabs.filter((t) => targetIds.has(t.id));
  if (tabsToCheck.length === 0) {
    return initial;
  }
  const checkedEntries = await Promise.all(
    tabsToCheck.map(
      async (tab) => [tab.id, await formStateOf(edge, tab)] as const,
    ),
  );
  return buildBrowserState({
    capturedAt,
    extension: meta.extension,
    browser: meta.browser,
    lastFocusedWindowId,
    rawWindows,
    rawGroups,
    forms: new Map(checkedEntries),
  });
};
