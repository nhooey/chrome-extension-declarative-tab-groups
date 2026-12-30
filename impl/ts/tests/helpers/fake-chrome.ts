// An in-memory Chrome for `narrowTabStrip` to narrow: windows, tab groups
// and tabs, with a virtual clock. Records every call with the arguments
// Chrome would receive, and models Chrome's tab/group/discard behavior.

import type { Color } from "../../src/protocol/index.ts";
import type { Services } from "../../src/extension/commands.ts";
import type { FrameResult } from "../../src/extension/form-check.ts";
import {
  HISTORY_STORAGE_KEY,
  type HistoryEntry,
} from "../../src/extension/history.ts";
import type { HistoryStorage } from "../../src/extension/service-worker.ts";
import {
  type ChromeGroup,
  type ChromeTab,
  type ChromeTabStrip,
  type ChromeWindow,
  type Clock,
  narrowTabStrip,
} from "../../src/extension/tab-strip.ts";

export type FakeTab = {
  readonly id: number;
  readonly windowId: number;
  readonly groupId: number;
  readonly url: string;
  readonly title: string;
  readonly active: boolean;
  readonly pinned: boolean;
  readonly discarded: boolean;
  readonly frozen: boolean;
  readonly autoDiscardable: boolean;
  readonly audible: boolean;
  readonly muted: boolean;
  readonly unloaded: boolean;
  readonly lastAccessed: number;
  /** When the tab finishes loading, on the clock. */
  readonly loadsAt: number;
  /** What the form check's frames answer; "refused" or "hang". */
  readonly frames: readonly FrameResult[] | "refused" | "hang";
};

export type FakeGroup = {
  readonly id: number;
  readonly windowId: number;
  readonly title: string;
  readonly color: Color;
  readonly collapsed: boolean;
};

export type FakeWindow = {
  readonly id: number;
  readonly type: "normal" | "popup";
  readonly focused: boolean;
  /** The window's tabs, in tab-strip order. */
  readonly tabIds: readonly number[];
};

export type World = {
  readonly windows: readonly FakeWindow[];
  readonly tabs: readonly FakeTab[];
  readonly groups: readonly FakeGroup[];
  readonly lastFocused: number | null;
  readonly nextId: number;
};

/** One call, with the arguments it was given. */
export type Call = {
  readonly operation: string;
  readonly args: readonly unknown[];
};

export const DRAG_MESSAGE =
  "Tabs cannot be edited right now (user may be dragging a tab).";

export type FakeOptions = {
  /** Initial virtual clock value; 0 when absent. */
  readonly startNow?: number;
  /** How long a URL takes to load; 0 when absent. */
  readonly loadMs?: (url: string) => number;
  /** Until when, on the clock, every change is refused as during a drag. */
  readonly dragUntil?: number;
  /** How many changes are refused as during a drag before they succeed. */
  readonly dragRefusals?: number;
  /** Whether the user allows the extension file URLs; false when absent. */
  readonly fileAccess?: boolean;
  /** Whether `tabs.discard` assigns a fresh replacement `tab.id`, as Chromium can. */
  readonly replaceIdOnDiscard?: boolean;
  /** Whether this call never answers, by its operation. */
  readonly hang?: (operation: string) => boolean;
  /** How long, on the clock, this call waits before acting. */
  readonly stall?: (operation: string) => number;
  /** Changes the world just before each call, simulating concurrent drift. */
  readonly before?: (operation: string, w: World) => World;
};

export type Fake = {
  readonly tabStrip: ChromeTabStrip;
  readonly clock: Clock;
  readonly calls: () => readonly Call[];
  readonly world: () => World;
};

export const world = (fields: Partial<World> = {}): World => ({
  windows: [],
  tabs: [],
  groups: [],
  lastFocused: null,
  nextId: 1000,
  ...fields,
});

export const tab = (
  id: number,
  windowId: number,
  fields: Partial<FakeTab> = {},
): FakeTab => ({
  id,
  windowId,
  groupId: -1,
  url: `https://example.com/${id}`,
  title: `Page ${id}`,
  active: false,
  pinned: false,
  discarded: false,
  frozen: false,
  autoDiscardable: true,
  audible: false,
  muted: false,
  unloaded: false,
  lastAccessed: 0,
  loadsAt: 0,
  frames: [{ result: false }],
  ...fields,
});

const fail = (message: string): never => {
  throw new Error(message);
};

const tabOf = (w: World, tabId: number): FakeTab =>
  w.tabs.find((each) => each.id === tabId) ?? fail(`No tab with id: ${tabId}.`);

const windowOf = (w: World, windowId: number): FakeWindow =>
  w.windows.find((each) => each.id === windowId) ??
  fail(`No window with id: ${windowId}.`);

const groupOf = (w: World, groupId: number): FakeGroup =>
  w.groups.find((each) => each.id === groupId) ??
  fail(`No group with id: ${groupId}.`);

const withTab = (w: World, changed: FakeTab): World => ({
  ...w,
  tabs: w.tabs.map((each) => (each.id === changed.id ? changed : each)),
});

const withGroup = (w: World, changed: FakeGroup): World => ({
  ...w,
  groups: w.groups.map((each) => (each.id === changed.id ? changed : each)),
});

const withStrip = (
  w: World,
  windowId: number,
  tabIds: readonly number[],
): World => ({
  ...w,
  windows: w.windows.map((each) =>
    each.id === windowId ? { ...each, tabIds } : each,
  ),
});

const insert = (
  ids: readonly number[],
  index: number,
  id: number,
): readonly number[] => {
  const at = Math.max(0, Math.min(index, ids.length));
  return [...ids.slice(0, at), id, ...ids.slice(at)];
};

const pruneGroups = (w: World): World => ({
  ...w,
  groups: w.groups.filter((group) =>
    w.tabs.some((each) => each.groupId === group.id),
  ),
});

const activateSuccessors = (before: World, after: World): World => {
  const successors = before.windows.flatMap((window) => {
    const strip = window.tabIds;
    const active = strip.findIndex((id) => tabOf(before, id).active);
    const survives = (id: number) => after.tabs.some((each) => each.id === id);
    if (active === -1 || survives(strip[active] ?? -1)) {
      return [];
    }
    const next =
      strip.slice(active + 1).find(survives) ??
      strip.slice(0, active).findLast(survives);
    return next === undefined ? [] : [next];
  });
  return {
    ...after,
    tabs: after.tabs.map((each) =>
      successors.includes(each.id) ? { ...each, active: true } : each,
    ),
  };
};

const enclosingGroup = (w: World, strip: readonly number[], index: number) => {
  const left = strip[index - 1];
  const right = strip[index + 1];
  if (left === undefined || right === undefined) {
    return -1;
  }
  const leftGroup = tabOf(w, left).groupId;
  return leftGroup !== -1 && leftGroup === tabOf(w, right).groupId
    ? leftGroup
    : -1;
};

const joinGroup = (w: World, tabId: number, groupId: number): World => {
  const group = groupOf(w, groupId);
  const moving = tabOf(w, tabId);
  if (moving.groupId === groupId) {
    return w;
  }
  if (moving.windowId !== group.windowId) {
    return fail("The fake moves no tab between windows in tabs.group.");
  }
  const strip = windowOf(w, group.windowId).tabIds;
  const members = strip.filter((id) => tabOf(w, id).groupId === groupId);
  const first = strip.indexOf(members[0] ?? -1);
  const last = strip.indexOf(members.at(-1) ?? -1);
  const index = strip.indexOf(tabId);
  const adjacent = index === first - 1 || index === last + 1;
  const without = strip.filter((id) => id !== tabId);
  const placed = adjacent
    ? strip
    : insert(without, without.indexOf(members.at(-1) ?? -1) + 1, tabId);
  return pruneGroups(
    withGroup(
      withTab(withStrip(w, group.windowId, placed), {
        ...moving,
        groupId,
      }),
      { ...group, collapsed: false },
    ),
  );
};

type Timer = {
  readonly at: number;
  readonly order: number;
  readonly resolve: () => void;
};

export const fakeChrome = (start: World, options: FakeOptions = {}): Fake => {
  let state = start;
  let now = options.startNow ?? 0;
  let refusals = options.dragRefusals ?? 0;
  let timers: readonly Timer[] = [];
  let ticking = false;
  let order = 0;
  const log: Call[] = [];
  const loadMs = options.loadMs ?? (() => 0);

  const schedule = (): void => {
    if (!ticking && timers.length > 0) {
      ticking = true;
      setImmediate(() => {
        ticking = false;
        const [next] = timers.toSorted(
          (left, right) => left.at - right.at || left.order - right.order,
        );
        if (next !== undefined) {
          timers = timers.filter((timer) => timer !== next);
          now = Math.max(now, next.at);
          next.resolve();
        }
        schedule();
      });
    }
  };

  const clock: Clock = {
    now: () => now,
    sleep: (milliseconds, signal) =>
      new Promise((resolve) => {
        if (signal?.aborted === true) {
          return;
        }
        const timer: Timer = { at: now + milliseconds, order, resolve };
        order += 1;
        timers = [...timers, timer];
        signal?.addEventListener(
          "abort",
          () => {
            timers = timers.filter((each) => each !== timer);
          },
          { once: true },
        );
        schedule();
      }),
  };

  const settle = <T>(f: () => T): Promise<T> => {
    try {
      return Promise.resolve(f());
    } catch (error) {
      return Promise.reject(error);
    }
  };

  const answer = <T>(
    operation: string,
    args: readonly unknown[],
    f: () => T,
  ): Promise<T> => {
    log.push({ operation, args });
    state = options.before?.(operation, state) ?? state;
    if (options.hang?.(operation) === true) {
      return new Promise(() => undefined);
    }
    const stall = options.stall?.(operation) ?? 0;
    return stall > 0 ? clock.sleep(stall).then(() => settle(f)) : settle(f);
  };

  const change = <T>(
    operation: string,
    args: readonly unknown[],
    f: (w: World) => readonly [World, T],
  ): Promise<T> =>
    answer(operation, args, () => {
      if (now < (options.dragUntil ?? -1) || refusals > 0) {
        refusals = Math.max(0, refusals - 1);
        return fail(DRAG_MESSAGE);
      }
      const [next, result] = f(state);
      state = next;
      return result;
    });

  const view = (w: World, each: FakeTab): ChromeTab => ({
    id: each.id,
    index: windowOf(w, each.windowId).tabIds.indexOf(each.id),
    windowId: each.windowId,
    groupId: each.groupId,
    url: each.url,
    title: each.title,
    status: each.unloaded
      ? "unloaded"
      : now >= each.loadsAt
        ? "complete"
        : "loading",
    active: each.active,
    pinned: each.pinned,
    discarded: each.discarded,
    frozen: each.frozen,
    autoDiscardable: each.autoDiscardable,
    audible: each.audible,
    mutedInfo: { muted: each.muted },
    lastAccessed: each.lastAccessed,
  });

  const windowView = (w: World, each: FakeWindow): ChromeWindow => ({
    id: each.id,
    focused: each.focused,
    tabs: each.tabIds.map((id) => view(w, tabOf(w, id))),
  });

  const newTab = (
    w: World,
    windowId: number,
    url: string,
    active: boolean,
    pinned = false,
  ): FakeTab => ({
    ...tab(w.nextId, windowId),
    url,
    title: url,
    active,
    pinned,
    lastAccessed: now,
    loadsAt: now + loadMs(url),
  });

  const removeTabs = (w: World, tabIds: readonly number[]): World =>
    pruneGroups(
      activateSuccessors(w, {
        ...w,
        tabs: w.tabs.filter((each) => !tabIds.includes(each.id)),
        windows: w.windows
          .map((each) => ({
            ...each,
            tabIds: each.tabIds.filter((id) => !tabIds.includes(id)),
          }))
          .filter((each) => each.tabIds.length > 0),
      }),
    );

  const tabStrip: ChromeTabStrip = {
    tabs: {
      get: (tabId) =>
        answer("tabs.get", [tabId], () => view(state, tabOf(state, tabId))),
      create: (properties) =>
        change("tabs.create", [properties], (w) => {
          const strip = windowOf(w, properties.windowId).tabIds;
          const created = newTab(
            w,
            properties.windowId,
            properties.url,
            properties.active,
            properties.pinned ?? false,
          );
          const placed = insert(
            strip,
            properties.index ?? strip.length,
            created.id,
          );
          const added = withStrip(
            {
              ...w,
              tabs: [...w.tabs, created],
              nextId: w.nextId + 1,
            },
            properties.windowId,
            placed,
          );
          const groupId = enclosingGroup(
            added,
            placed,
            placed.indexOf(created.id),
          );
          const finalWorld = withTab(added, { ...created, groupId });
          return [finalWorld, view(finalWorld, tabOf(finalWorld, created.id))];
        }),
      update: (tabId, properties) =>
        change("tabs.update", [tabId, properties], (w) => {
          const current = tabOf(w, tabId);
          const updated: FakeTab = {
            ...current,
            ...(properties.url === undefined ? {} : { url: properties.url }),
            ...(properties.pinned === undefined
              ? {}
              : { pinned: properties.pinned }),
            ...(properties.autoDiscardable === undefined
              ? {}
              : { autoDiscardable: properties.autoDiscardable }),
            ...(properties.muted === undefined
              ? {}
              : { muted: properties.muted }),
          };
          const next = withTab(w, updated);
          return [next, view(next, updated)];
        }),
      move: (tabId, properties) =>
        change("tabs.move", [tabId, properties], (w) => {
          const moving = tabOf(w, tabId);
          const targetWindowId = properties.windowId ?? moving.windowId;
          const sourceWithout = withStrip(
            w,
            moving.windowId,
            windowOf(w, moving.windowId).tabIds.filter((id) => id !== tabId),
          );
          const targetStrip = windowOf(sourceWithout, targetWindowId).tabIds;
          const placed = insert(targetStrip, properties.index, tabId);
          const moved = withStrip(sourceWithout, targetWindowId, placed);
          const idx = placed.indexOf(tabId);
          const enclosing = enclosingGroup(moved, placed, idx);
          const neighbours = [placed[idx - 1], placed[idx + 1]].flatMap((id) =>
            id === undefined ? [] : [tabOf(moved, id).groupId],
          );
          const groupId =
            targetWindowId !== moving.windowId
              ? enclosing
              : enclosing !== -1
                ? enclosing
                : neighbours.includes(moving.groupId)
                  ? moving.groupId
                  : -1;
          return [
            pruneGroups(
              withTab(moved, {
                ...moving,
                windowId: targetWindowId,
                groupId,
              }),
            ),
            null,
          ];
        }),
      group: (options) =>
        change("tabs.group", [options], (w) => {
          const ids = Array.isArray(options.tabIds)
            ? options.tabIds
            : [options.tabIds];
          if ("groupId" in options) {
            const next = ids.reduce(
              (acc, id) => joinGroup(acc, id, options.groupId),
              w,
            );
            return [next, options.groupId];
          }
          const windowId = options.createProperties.windowId;
          const first = tabOf(w, ids[0]!);
          if (first.windowId !== windowId) {
            return fail("The fake moves no tab between windows in tabs.group.");
          }
          const group: FakeGroup = {
            id: w.nextId,
            windowId,
            title: "",
            color: "grey",
            collapsed: false,
          };
          const created = pruneGroups(
            withTab(
              { ...w, groups: [...w.groups, group], nextId: w.nextId + 1 },
              { ...first, groupId: group.id },
            ),
          );
          const next = ids
            .slice(1)
            .reduce((acc, id) => joinGroup(acc, id, group.id), created);
          return [next, group.id];
        }),
      ungroup: (tabIds) =>
        change("tabs.ungroup", [tabIds], (w) => {
          const next = tabIds.reduce((acc, id) => {
            const current = tabOf(acc, id);
            return withTab(acc, { ...current, groupId: -1 });
          }, w);
          return [pruneGroups(next), undefined];
        }),
      discard: (tabId) =>
        change("tabs.discard", [tabId], (w) => {
          const current = tabOf(w, tabId);
          if (current.active) {
            return fail(`Cannot discard active tab: ${tabId}.`);
          }
          const replacementId =
            options.replaceIdOnDiscard === true ? w.nextId : tabId;
          const discardedTab: FakeTab = {
            ...current,
            id: replacementId,
            discarded: true,
            unloaded: true,
          };
          const nextTabs = w.tabs.map((each) =>
            each.id === tabId ? discardedTab : each,
          );
          const nextWindows = w.windows.map((win) =>
            win.id === current.windowId
              ? {
                  ...win,
                  tabIds: win.tabIds.map((id) =>
                    id === tabId ? replacementId : id,
                  ),
                }
              : win,
          );
          const nextWorld: World = {
            ...w,
            tabs: nextTabs,
            windows: nextWindows,
            nextId:
              options.replaceIdOnDiscard === true ? w.nextId + 1 : w.nextId,
          };
          return [nextWorld, view(nextWorld, discardedTab)];
        }),
      remove: (tabIds) =>
        change("tabs.remove", [tabIds], (w) => {
          const missing = tabIds.find(
            (id) => !w.tabs.some((each) => each.id === id),
          );
          if (missing !== undefined) {
            state = removeTabs(w, tabIds);
            return fail(`No tab with id: ${missing}.`);
          }
          return [removeTabs(w, tabIds), undefined];
        }),
    },
    tabGroups: {
      query: (query) =>
        answer(
          "tabGroups.query",
          [query],
          (): readonly ChromeGroup[] => state.groups,
        ),
      update: (groupId, properties) =>
        change("tabGroups.update", [groupId, properties], (w) => {
          const group = groupOf(w, groupId);
          return [withGroup(w, { ...group, ...properties }), null];
        }),
    },
    windows: {
      getAll: (opts) =>
        answer("windows.getAll", [opts], () =>
          state.windows
            .filter((each) => opts.windowTypes.includes(each.type as "normal"))
            .map((each) => windowView(state, each)),
        ),
      getLastFocused: (opts) =>
        answer("windows.getLastFocused", [opts], () => {
          const last = state.windows.find(
            (each) => each.id === state.lastFocused && each.type === "normal",
          );
          return last === undefined
            ? fail("No last-focused window")
            : windowView(state, last);
        }),
      create: (data) =>
        answer("windows.create", [data], () => {
          const windowId = state.nextId;
          const created = newTab(
            { ...state, nextId: windowId + 1 },
            windowId,
            data.url,
            true,
          );
          const win: FakeWindow = {
            id: windowId,
            type: data.type,
            focused: data.focused,
            tabIds: [created.id],
          };
          state = {
            ...state,
            windows: [...state.windows, win],
            tabs: [...state.tabs, created],
            lastFocused: data.focused ? windowId : state.lastFocused,
            nextId: windowId + 2,
          };
          return windowView(state, win);
        }),
    },
    scripting: {
      executeScript: (injection) => {
        const frames = state.tabs.find(
          (each) => each.id === injection.target.tabId,
        )?.frames;
        return frames === "hang"
          ? answer("scripting.executeScript", [injection], () => null).then(
              () => new Promise<readonly FrameResult[]>(() => undefined),
            )
          : answer("scripting.executeScript", [injection], () =>
              frames === undefined || frames === "refused"
                ? fail("Cannot access contents of the page.")
                : frames,
            );
      },
    },
    extension: {
      isAllowedFileSchemeAccess: () =>
        answer(
          "extension.isAllowedFileSchemeAccess",
          [],
          () => options.fileAccess ?? false,
        ),
    },
  };

  return {
    tabStrip,
    clock,
    calls: () => [...log],
    world: () => state,
  };
};

export type FakeHistory = {
  readonly storage: HistoryStorage;
  readonly entries: () => readonly HistoryEntry[];
};

export const fakeHistoryStorage = (
  initial: readonly HistoryEntry[] = [],
  options: { readonly reject?: boolean } = {},
): FakeHistory => {
  let items: readonly HistoryEntry[] = initial;
  return {
    storage: {
      get: (key) =>
        options.reject === true
          ? Promise.reject(new Error("storage get refused"))
          : Promise.resolve(
              key === HISTORY_STORAGE_KEY
                ? { [HISTORY_STORAGE_KEY]: items }
                : {},
            ),
      set: (written) =>
        options.reject === true
          ? Promise.reject(new Error("storage set refused"))
          : (() => {
              items = written[HISTORY_STORAGE_KEY];
              return Promise.resolve();
            })(),
    },
    entries: () => items,
  };
};

/** Services over the fake, reached strictly through `narrowTabStrip`. */
export const servicesOf = (fake: Fake): Services => ({
  tabStrip: narrowTabStrip(fake.tabStrip),
  clock: fake.clock,
  versions: () =>
    Promise.resolve({
      extension: "0.2.0",
      browser: { name: "Google Chrome", version: "158.0.0.0" },
    }),
});
