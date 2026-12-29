// Immutable observed browser state built purely from raw Chrome reads,
// with canonical ordering and O(1) `byId` lookup maps for JsonLogic.

import {
  type BrowserInfo,
  type Color,
  COLORS,
  type FormState,
  type GroupId,
  type GroupNode,
  type TabId,
  type TabNode,
  type TabStatus,
  toGroupId,
  toTabId,
  toWindowId,
  type WindowId,
  type WindowNode,
} from "../protocol/index.ts";
import type { ChromeGroup, ChromeTab, ChromeWindow } from "./tab-strip.ts";

export type IndexedNodes = {
  readonly window: { readonly [id: string]: WindowNode };
  readonly group: { readonly [id: string]: GroupNode };
  readonly tab: { readonly [id: string]: TabNode };
};

export type BrowserState = {
  readonly capturedAt: number;
  readonly extension: string;
  readonly browser: BrowserInfo;
  readonly lastFocusedWindowId: WindowId | null;
  readonly windows: readonly WindowNode[];
  readonly byId: IndexedNodes;
};

/** A tab's URL, or the URL it is navigating to while it has none yet. */
export const tabUrl = (tab: ChromeTab): string =>
  tab.url !== undefined && tab.url !== "" ? tab.url : (tab.pendingUrl ?? "");

const colorOf = (raw: string): Color =>
  COLORS.find((color) => color === raw) ?? "grey";

const statusOf = (raw: string | undefined): TabStatus =>
  raw === "loading" || raw === "complete" || raw === "unloaded"
    ? raw
    : "complete";

const toTabNode = (
  raw: ChromeTab,
  windowId: WindowId,
  groupById: ReadonlyMap<number, GroupId>,
  forms: ReadonlyMap<number, FormState>,
): TabNode | null => {
  const id = toTabId(raw.id);
  if (!id.ok) {
    return null;
  }
  const groupId = groupById.get(raw.groupId) ?? null;
  const form = forms.get(id.value);
  return {
    kind: "tab",
    id: id.value,
    windowId,
    groupId,
    index: raw.index,
    url: tabUrl(raw),
    pendingUrl:
      raw.pendingUrl !== undefined && raw.pendingUrl !== ""
        ? raw.pendingUrl
        : null,
    title: raw.title ?? "",
    active: raw.active,
    pinned: raw.pinned,
    discarded: raw.discarded,
    frozen: raw.frozen === true,
    autoDiscardable: raw.autoDiscardable,
    audible: raw.audible === true,
    muted: raw.mutedInfo?.muted === true,
    status: statusOf(raw.status),
    lastAccessed:
      typeof raw.lastAccessed === "number" && Number.isFinite(raw.lastAccessed)
        ? raw.lastAccessed
        : null,
    ...(form === undefined ? {} : { form }),
  };
};

/**
 * Folds ordered tabs of a window into contiguous `GroupNode` and ungrouped
 * `TabNode` items in exact tab-strip order.
 */
const buildWindowItems = (
  tabs: readonly TabNode[],
  rawGroups: ReadonlyMap<number, ChromeGroup>,
  windowId: WindowId,
): readonly (GroupNode | TabNode)[] => {
  const step = (
    index: number,
    acc: readonly (GroupNode | TabNode)[],
  ): readonly (GroupNode | TabNode)[] => {
    const tab = tabs[index];
    if (tab === undefined) {
      return acc;
    }
    if (tab.groupId === null) {
      return step(index + 1, [...acc, tab]);
    }
    const gid = tab.groupId;
    const rawGroup = rawGroups.get(gid);
    if (rawGroup === undefined) {
      return step(index + 1, [...acc, tab]);
    }
    const nextNonMember = tabs.findIndex(
      (candidate, i) => i > index && candidate.groupId !== gid,
    );
    const end = nextNonMember === -1 ? tabs.length : nextNonMember;
    const members = tabs.slice(index, end);
    const groupNode: GroupNode = {
      kind: "group",
      id: gid,
      windowId,
      title: rawGroup.title ?? "",
      color: colorOf(rawGroup.color),
      collapsed: rawGroup.collapsed,
      tabCount: members.length,
      tabs: members,
    };
    return step(end, [...acc, groupNode]);
  };
  return step(0, []);
};

/** Builds `byId` lookup tables purely from canonical `windows`. */
export const indexById = (windows: readonly WindowNode[]): IndexedNodes => {
  const windowEntries = windows.map((w) => [String(w.id), w] as const);
  const groupEntries = windows.flatMap((w) =>
    w.items.flatMap((item) =>
      item.kind === "group" ? ([[String(item.id), item]] as const) : [],
    ),
  );
  const tabEntries = windows.flatMap((w) =>
    w.items.flatMap((item) =>
      item.kind === "group"
        ? item.tabs.map((t) => [String(t.id), t] as const)
        : ([[String(item.id), item]] as const),
    ),
  );
  return {
    window: Object.fromEntries(windowEntries),
    group: Object.fromEntries(groupEntries),
    tab: Object.fromEntries(tabEntries),
  };
};

/**
 * Pure constructor from raw Chrome observations into canonical `BrowserState`:
 * windows sorted ascending by `id`, items ordered by tab-strip `index`.
 */
export const buildBrowserState = (input: {
  readonly capturedAt: number;
  readonly extension: string;
  readonly browser: BrowserInfo;
  readonly lastFocusedWindowId: number | null;
  readonly rawWindows: readonly ChromeWindow[];
  readonly rawGroups: readonly ChromeGroup[];
  readonly forms?: ReadonlyMap<number, FormState>;
}): BrowserState => {
  const forms = input.forms ?? new Map<number, FormState>();
  const rawGroupMap = new Map<number, ChromeGroup>(
    input.rawGroups.map((group) => [group.id, group]),
  );
  const brandedGroupMap = new Map<number, GroupId>(
    input.rawGroups.flatMap((group) => {
      const gid = toGroupId(group.id);
      return gid.ok ? [[group.id, gid.value] as const] : [];
    }),
  );

  const windows: readonly WindowNode[] = input.rawWindows
    .flatMap((rawWindow) => {
      const wid = toWindowId(rawWindow.id);
      if (!wid.ok) {
        return [];
      }
      const tabs = [...(rawWindow.tabs ?? [])]
        .toSorted((left, right) => left.index - right.index)
        .flatMap((rawTab) => {
          const node = toTabNode(rawTab, wid.value, brandedGroupMap, forms);
          return node === null ? [] : [node];
        });
      const items = buildWindowItems(tabs, rawGroupMap, wid.value);
      const activeTab = tabs.find((t) => t.active);
      const groupCount = items.filter((item) => item.kind === "group").length;
      const node: WindowNode = {
        kind: "window",
        id: wid.value,
        focused: rawWindow.focused,
        activeTabId: activeTab?.id ?? null,
        groupCount,
        tabCount: tabs.length,
        items,
      };
      return [node];
    })
    .toSorted((left, right) => left.id - right.id);

  const lastFocused =
    input.lastFocusedWindowId === null
      ? null
      : (() => {
          const parsed = toWindowId(input.lastFocusedWindowId);
          return parsed.ok && windows.some((w) => w.id === parsed.value)
            ? parsed.value
            : null;
        })();

  return {
    capturedAt: input.capturedAt,
    extension: input.extension,
    browser: input.browser,
    lastFocusedWindowId: lastFocused,
    windows,
    byId: indexById(windows),
  };
};
