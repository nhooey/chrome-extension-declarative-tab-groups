// Pure synchronous `query` evaluator: filters windows, groups, and tabs
// with JsonLogic `where`, applies `pruneEmpty`, truncates to `depth`, and
// projects per-node `fields` (`include` / `exclude`) deterministically.

import {
  type Depth,
  evalBoolean,
  type FieldProjection,
  type GroupField,
  type GroupNode,
  type ProjectedGroup,
  type ProjectedTab,
  type ProjectedWindow,
  PROTOCOL_VERSION,
  type QueryRequest,
  type QuerySuccess,
  type RuleList,
  type TabField,
  type TabNode,
  type WindowField,
  type WindowNode,
} from "../protocol/index.ts";
import type { BrowserState } from "./state.ts";

/** Whether `request` requires running the unsubmitted-form check on observed tabs. */
export const queryNeedsForms = (request: QueryRequest): boolean => {
  if (
    request.depth === "meta" ||
    request.depth === "windows" ||
    request.depth === "groups"
  ) {
    return false;
  }
  const tabProj = request.fields?.tab;
  return (
    tabProj !== undefined &&
    "include" in tabProj &&
    tabProj.include.includes("form")
  );
};

const matchesAll = (rules: RuleList | undefined, data: unknown): boolean =>
  rules === undefined || rules.every((rule) => evalBoolean(rule, data));

const projectObject = <T extends Record<string, unknown>, F extends string>(
  source: T,
  projection: FieldProjection<F> | undefined,
  structuralKeys: readonly F[],
): Partial<T> => {
  if (projection === undefined) {
    return source;
  }
  if ("include" in projection) {
    const keep = new Set<string>([...projection.include, ...structuralKeys]);
    return Object.fromEntries(
      Object.entries(source).filter(([key]) => keep.has(key)),
    ) as Partial<T>;
  }
  const drop = new Set<string>(projection.exclude);
  return Object.fromEntries(
    Object.entries(source).filter(([key]) => !drop.has(key)),
  ) as Partial<T>;
};

const projectTab = (
  tab: TabNode,
  projection: FieldProjection<TabField> | undefined,
): ProjectedTab => projectObject(tab, projection, []);

const projectGroup = (
  group: GroupNode,
  tabs: readonly ProjectedTab[] | undefined,
  depth: Depth,
  projection: FieldProjection<GroupField> | undefined,
): ProjectedGroup => {
  const withDepth =
    depth === "tabs"
      ? { ...group, tabs: tabs ?? [] }
      : (Object.fromEntries(
          Object.entries(group).filter(([key]) => key !== "tabs"),
        ) as Omit<GroupNode, "tabs">);
  const structural: readonly GroupField[] =
    depth === "tabs" &&
    !(
      projection !== undefined &&
      "exclude" in projection &&
      projection.exclude.includes("tabs")
    )
      ? ["tabs"]
      : [];
  return projectObject(withDepth, projection, structural) as ProjectedGroup;
};

const projectWindow = (
  window: WindowNode,
  items: readonly (ProjectedGroup | ProjectedTab)[] | undefined,
  depth: Depth,
  projection: FieldProjection<WindowField> | undefined,
): ProjectedWindow => {
  const withDepth =
    depth === "windows"
      ? (Object.fromEntries(
          Object.entries(window).filter(([key]) => key !== "items"),
        ) as Omit<WindowNode, "items">)
      : { ...window, items: items ?? [] };
  const structural: readonly WindowField[] =
    depth !== "windows" &&
    !(
      projection !== undefined &&
      "exclude" in projection &&
      projection.exclude.includes("items")
    )
      ? ["items"]
      : [];
  return projectObject(withDepth, projection, structural) as ProjectedWindow;
};

/** Evaluates `request` purely against observed `state`. */
export const evaluateQuery = (
  state: BrowserState,
  request: QueryRequest,
): QuerySuccess => {
  const depth: Depth = request.depth ?? "tabs";
  const base = {
    protocol: PROTOCOL_VERSION,
    ok: true as const,
    command: "query" as const,
    capturedAt: state.capturedAt,
    extension: state.extension,
    browser: state.browser,
  };
  if (depth === "meta") {
    return base;
  }

  const now = state.capturedAt;
  const whereWindow = request.where?.window;
  const whereGroup = request.where?.group;
  const whereTab = request.where?.tab;
  const filtersDeeper =
    (whereGroup !== undefined && whereGroup.length > 0) ||
    (whereTab !== undefined && whereTab.length > 0);
  const pruneEmpty = request.pruneEmpty ?? filtersDeeper;

  const windows: readonly ProjectedWindow[] = state.windows.flatMap((win) => {
    if (!matchesAll(whereWindow, { now, window: win })) {
      return [];
    }
    if (depth === "windows") {
      return [projectWindow(win, undefined, depth, request.fields?.window)];
    }

    const items: readonly (ProjectedGroup | ProjectedTab)[] = win.items.flatMap(
      (item): readonly (ProjectedGroup | ProjectedTab)[] => {
        if (item.kind === "group") {
          if (!matchesAll(whereGroup, { now, window: win, group: item })) {
            return [];
          }
          if (depth === "groups") {
            return [
              projectGroup(item, undefined, depth, request.fields?.group),
            ];
          }
          const matchedTabs = item.tabs
            .filter((tab) =>
              matchesAll(whereTab, { now, window: win, group: item, tab }),
            )
            .map((tab) => projectTab(tab, request.fields?.tab));
          if (
            pruneEmpty &&
            whereTab !== undefined &&
            whereTab.length > 0 &&
            matchedTabs.length === 0
          ) {
            return [];
          }
          return [
            projectGroup(item, matchedTabs, depth, request.fields?.group),
          ];
        }
        // Ungrouped tab
        if (depth === "groups") {
          return [];
        }
        if (whereGroup !== undefined && whereGroup.length > 0) {
          return [];
        }
        if (
          !matchesAll(whereTab, { now, window: win, group: null, tab: item })
        ) {
          return [];
        }
        return [projectTab(item, request.fields?.tab)];
      },
    );

    if (pruneEmpty && filtersDeeper && items.length === 0) {
      return [];
    }
    return [projectWindow(win, items, depth, request.fields?.window)];
  });

  return { ...base, windows };
};
