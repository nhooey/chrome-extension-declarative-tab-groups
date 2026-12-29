// The one way the extension's engine reaches Chrome's tabs, windows,
// groups and scripts: `TabStrip`, a narrowed interface naming exactly the
// Chrome operations the engine needs, with Chrome's names and shapes.
// None of them can focus a window or activate a tab: there is no
// `windows.update` or `tabs.highlight`, `tabs.create` takes only
// `active: false`, `windows.create` only `focused: false`, and
// `tabs.update` excludes `active` and `highlighted`.

import type { Color } from "../protocol/index.ts";
import { type FrameResult, hasUnsubmittedForm } from "./form-check.ts";

/** The fields of a `chrome.tabs.Tab` the extension reads. */
export type ChromeTab = {
  readonly id?: number | undefined;
  readonly index: number;
  readonly windowId: number;
  readonly groupId: number;
  readonly url?: string | undefined;
  readonly pendingUrl?: string | undefined;
  readonly title?: string | undefined;
  readonly status?: string | undefined;
  readonly active: boolean;
  readonly pinned: boolean;
  readonly discarded: boolean;
  /** Whether Chrome froze the tab; absent before Chrome 132. */
  readonly frozen?: boolean | undefined;
  readonly autoDiscardable: boolean;
  readonly audible?: boolean | undefined;
  readonly mutedInfo?: { readonly muted?: boolean | undefined } | undefined;
  readonly lastAccessed?: number | undefined;
};

/** The fields of a `chrome.tabGroups.TabGroup` the extension reads. */
export type ChromeGroup = {
  readonly id: number;
  readonly title?: string | undefined;
  readonly color: string;
  readonly collapsed: boolean;
  readonly windowId: number;
};

/** The fields of a `chrome.windows.Window` the extension reads. */
export type ChromeWindow = {
  readonly id?: number | undefined;
  readonly focused: boolean;
  readonly tabs?: readonly ChromeTab[] | undefined;
};

type NormalWindows = { readonly windowTypes: "normal"[] };
type PopulatedNormalWindows = {
  readonly windowTypes: "normal"[];
  readonly populate: true;
};

export type TabUpdateProperties = {
  readonly url?: string;
  readonly pinned?: boolean;
  readonly autoDiscardable?: boolean;
  readonly muted?: boolean;
};

export type TabStrip = {
  readonly tabs: {
    readonly get: (tabId: number) => Promise<ChromeTab>;
    readonly create: (properties: {
      readonly windowId: number;
      readonly url: string;
      readonly index?: number;
      readonly pinned?: boolean;
      readonly active: false;
    }) => Promise<ChromeTab>;
    /** Updates non-activating tab fields only; `active` and `highlighted` are forbidden. */
    readonly update: (
      tabId: number,
      properties: TabUpdateProperties,
    ) => Promise<ChromeTab | undefined>;
    readonly move: (
      tabId: number,
      properties: { readonly windowId?: number; readonly index: number },
    ) => Promise<unknown>;
    readonly group: (
      options:
        | {
            readonly tabIds: number | [number, ...number[]];
            readonly groupId: number;
          }
        | {
            readonly tabIds: number | [number, ...number[]];
            readonly createProperties: { readonly windowId: number };
          },
    ) => Promise<number>;
    readonly ungroup: (tabIds: [number, ...number[]]) => Promise<void>;
    readonly discard: (tabId: number) => Promise<ChromeTab | undefined>;
    readonly remove: (tabIds: number[]) => Promise<void>;
  };
  readonly tabGroups: {
    readonly query: (
      query: Record<never, never>,
    ) => Promise<readonly ChromeGroup[]>;
    readonly update: (
      groupId: number,
      properties: {
        readonly title?: string;
        readonly color?: Color;
        readonly collapsed?: boolean;
      },
    ) => Promise<unknown>;
  };
  readonly windows: {
    readonly getAll: (
      options: PopulatedNormalWindows,
    ) => Promise<readonly ChromeWindow[]>;
    readonly getLastFocused: (options: NormalWindows) => Promise<ChromeWindow>;
    readonly create: (data: {
      readonly url: string;
      readonly focused: false;
      readonly type: "normal";
    }) => Promise<ChromeWindow | undefined>;
  };
  readonly scripting: {
    /** Runs the form check, `hasUnsubmittedForm`, in every frame of the tab; injects nothing else. */
    readonly executeScript: (injection: {
      readonly target: { readonly tabId: number; readonly allFrames: true };
    }) => Promise<readonly FrameResult[]>;
  };
  readonly extension: {
    /** Whether the user allows the extension file URLs, which `tabs.create` needs to open one. */
    readonly isAllowedFileSchemeAccess: () => Promise<boolean>;
  };
};

/**
 * What `narrowTabStrip` needs of Chrome: the same operations, with
 * `scripting.executeScript` taking the function to inject, as Chrome's does.
 */
export type ChromeTabStrip = Omit<TabStrip, "scripting"> & {
  readonly scripting: {
    readonly executeScript: (injection: {
      readonly target: { readonly tabId: number; readonly allFrames: true };
      readonly func: () => boolean;
      readonly injectImmediately: true;
    }) => Promise<readonly FrameResult[]>;
  };
};

const copyTabIds = (
  tabIds: number | [number, ...number[]],
): number | [number, ...number[]] =>
  Array.isArray(tabIds) ? ([...tabIds] as [number, ...number[]]) : tabIds;

/**
 * A `TabStrip` holding only the interface's operations, each calling the
 * same operation of `source` with arguments built from the interface's
 * named fields alone, and injecting only the form check: whatever a caller
 * passes, nothing of Chrome outside the interface is reachable through it.
 */
export const narrowTabStrip = (source: ChromeTabStrip): TabStrip => ({
  tabs: {
    get: (tabId) => source.tabs.get(tabId),
    create: (properties) =>
      source.tabs.create({
        windowId: properties.windowId,
        url: properties.url,
        ...(properties.index === undefined ? {} : { index: properties.index }),
        ...(properties.pinned === undefined
          ? {}
          : { pinned: properties.pinned }),
        active: false,
      }),
    update: (tabId, properties) =>
      source.tabs.update(tabId, {
        ...(properties.url === undefined ? {} : { url: properties.url }),
        ...(properties.pinned === undefined
          ? {}
          : { pinned: properties.pinned }),
        ...(properties.autoDiscardable === undefined
          ? {}
          : { autoDiscardable: properties.autoDiscardable }),
        ...(properties.muted === undefined ? {} : { muted: properties.muted }),
      }),
    move: (tabId, properties) =>
      source.tabs.move(tabId, {
        ...(properties.windowId === undefined
          ? {}
          : { windowId: properties.windowId }),
        index: properties.index,
      }),
    group: (options) =>
      source.tabs.group(
        "groupId" in options
          ? { tabIds: copyTabIds(options.tabIds), groupId: options.groupId }
          : {
              tabIds: copyTabIds(options.tabIds),
              createProperties: {
                windowId: options.createProperties.windowId,
              },
            },
      ),
    ungroup: (tabIds) =>
      source.tabs.ungroup([...tabIds] as [number, ...number[]]),
    discard: (tabId) => source.tabs.discard(tabId),
    remove: (tabIds) => source.tabs.remove([...tabIds]),
  },
  tabGroups: {
    query: () => source.tabGroups.query({}),
    update: (groupId, properties) =>
      source.tabGroups.update(groupId, {
        ...(properties.title === undefined ? {} : { title: properties.title }),
        ...(properties.color === undefined ? {} : { color: properties.color }),
        ...(properties.collapsed === undefined
          ? {}
          : { collapsed: properties.collapsed }),
      }),
  },
  windows: {
    getAll: () =>
      source.windows.getAll({ windowTypes: ["normal"], populate: true }),
    getLastFocused: () =>
      source.windows.getLastFocused({ windowTypes: ["normal"] }),
    create: (data) =>
      source.windows.create({ url: data.url, focused: false, type: "normal" }),
  },
  scripting: {
    executeScript: (injection) =>
      source.scripting.executeScript({
        target: { tabId: injection.target.tabId, allFrames: true },
        func: hasUnsubmittedForm,
        injectImmediately: true,
      }),
  },
  extension: {
    isAllowedFileSchemeAccess: () =>
      source.extension.isAllowedFileSchemeAccess(),
  },
});

/** Time, for delays and timeouts; a test passes a clock that never waits. */
export type Clock = {
  readonly now: () => number;
  /** Resolves after `milliseconds`, or never once `signal` aborts. */
  readonly sleep: (milliseconds: number, signal?: AbortSignal) => Promise<void>;
};

/**
 * The work's value, or `fallback` once `milliseconds` pass on the clock
 * first; work that has not settled by then is left to finish unheeded.
 */
export const within = async <T>(
  clock: Clock,
  milliseconds: number,
  work: Promise<T>,
  fallback: T,
): Promise<T> => {
  const timer = new AbortController();
  try {
    return await Promise.race([
      work,
      clock.sleep(milliseconds, timer.signal).then(() => fallback),
    ]);
  } finally {
    timer.abort();
  }
};

/** What the extension's commands act through. */
export type Edge = {
  readonly tabStrip: TabStrip;
  readonly clock: Clock;
  /**
   * Aborts once the request being served is given up at its deadline;
   * from then on its run calls Chrome no more.
   */
  readonly signal?: AbortSignal | undefined;
};

/** Whether the request the edge serves has been given up. */
export const isAbandoned = (edge: Edge): boolean =>
  edge.signal?.aborted === true;

/** The message of whatever a Chrome call rejected with. */
export const messageOf = (error: unknown): string =>
  error instanceof Error ? error.message : String(error);
