// Thin effectful step interpreter over `narrowTabStrip`: executes the pure
// `Step[]` emitted by `compileApply` with drag-refusal retry, cooperative
// `AbortSignal` deadline enforcement, symbolic `ref` tracking, and
// per-change mid-flight drift recovery.

import { fail, succeed } from "../protocol/check.ts";
import {
  type AppliedOutcome,
  type ApplySuccess,
  type FailedOutcome,
  type Failure,
  failure,
  PROTOCOL_VERSION,
  type Result,
  type SkippedOutcome,
  type UnchangedOutcome,
} from "../protocol/index.ts";
import type { AffectedTabDiff } from "./history.ts";
import type { GroupHandle, Step, TabHandle, WindowHandle } from "./steps.ts";
import { type Edge, isAbandoned, messageOf } from "./tab-strip.ts";

/** How long a step retries a tab-strip change Chrome refuses while a tab is dragged. */
export const DRAG_RETRY_MS = 5_000;
/** The pause between two tries of a refused change. */
export const DRAG_RETRY_INTERVAL_MS = 100;
/** The pause between two looks at whether newly opened tabs have loaded. */
export const LOAD_POLL_MS = 250;

const DRAG_REFUSAL = "Tabs cannot be edited right now";
const GONE_PATTERN = /No (tab|group|window) with id:/i;

export const isDragRefusal = (message: string): boolean =>
  message.startsWith(DRAG_REFUSAL);

const isGoneError = (message: string): boolean => GONE_PATTERN.test(message);

const internal = (message: string): Failure => failure("internal", message);

const ABANDONED = internal(
  "the request passed its deadline, so its run stopped",
);

const attempt = async <T>(
  edge: Edge,
  started: number,
  call: () => Promise<T>,
): Promise<Result<T>> => {
  if (isAbandoned(edge)) {
    return fail(ABANDONED);
  }
  try {
    return succeed(await call());
  } catch (error) {
    const message = messageOf(error);
    if (!isDragRefusal(message)) {
      return fail(internal(`Chrome refused a change: ${message}`));
    }
    if (edge.clock.now() - started >= DRAG_RETRY_MS) {
      return fail(
        failure(
          "busy",
          `Chrome refused to change the tab strip for ${DRAG_RETRY_MS / 1000} seconds, as it does while a tab is being dragged`,
        ),
      );
    }
    await edge.clock.sleep(DRAG_RETRY_INTERVAL_MS);
    return attempt(edge, started, call);
  }
};

type RuntimeState = {
  readonly refs: ReadonlyMap<string, number>;
  readonly slots: ReadonlyMap<string, number>;
  readonly createdIds: ReadonlyMap<number, number>;
  readonly newIds: ReadonlyMap<number, number>;
  readonly midFlightSkipped: ReadonlyMap<number, SkippedOutcome>;
  readonly midFlightFailed: ReadonlyMap<number, FailedOutcome>;
  readonly loading: number;
};

const INITIAL_RUNTIME: RuntimeState = {
  refs: new Map(),
  slots: new Map(),
  createdIds: new Map(),
  newIds: new Map(),
  midFlightSkipped: new Map(),
  midFlightFailed: new Map(),
  loading: 0,
};

const resolveWindow = (
  state: RuntimeState,
  handle: WindowHandle,
): Result<number> => {
  if (handle.kind === "id") {
    return succeed(handle.id);
  }
  const id = state.refs.get(handle.ref);
  return id === undefined
    ? fail(internal(`symbolic window ref ${handle.ref} was not created`))
    : succeed(id);
};

const resolveGroup = (
  state: RuntimeState,
  handle: GroupHandle,
): Result<number> => {
  if (handle.kind === "id") {
    return succeed(handle.id);
  }
  const id = state.refs.get(handle.ref);
  return id === undefined
    ? fail(internal(`symbolic group ref ${handle.ref} was not created`))
    : succeed(id);
};

const resolveTab = (state: RuntimeState, handle: TabHandle): Result<number> => {
  if (handle.kind === "id") {
    return succeed(handle.id);
  }
  const id = state.slots.get(handle.slot);
  return id === undefined
    ? fail(internal(`opened tab slot ${handle.slot} was not created`))
    : succeed(id);
};

const exists = (edge: Edge, tabId: number): Promise<boolean> =>
  edge.tabStrip.tabs.get(tabId).then(
    () => true,
    () => false,
  );

const closeEach = async (
  edge: Edge,
  call: <T>(f: () => Promise<T>) => Promise<Result<T>>,
  tabIds: readonly number[],
): Promise<Result<null>> => {
  const [tabId, ...rest] = tabIds;
  if (tabId === undefined) {
    return succeed(null);
  }
  if (isAbandoned(edge)) {
    return fail(ABANDONED);
  }
  if (await exists(edge, tabId)) {
    const closed = await call(() => edge.tabStrip.tabs.remove([tabId]));
    if (!closed.ok && (isAbandoned(edge) || (await exists(edge, tabId)))) {
      return closed;
    }
  }
  return closeEach(edge, call, rest);
};

const stillLoading = async (
  edge: Edge,
  tabIds: readonly number[],
): Promise<readonly number[]> => {
  const flags = await Promise.all(
    tabIds.map(async (tabId) => {
      try {
        return (await edge.tabStrip.tabs.get(tabId)).status !== "complete";
      } catch {
        return false;
      }
    }),
  );
  return tabIds.filter((_, idx) => flags[idx] === true);
};

const waitForTabs = async (
  edge: Edge,
  tabIds: readonly number[],
  deadline: number,
): Promise<number> => {
  if (tabIds.length === 0 || isAbandoned(edge)) {
    return tabIds.length;
  }
  const remaining = await stillLoading(edge, tabIds);
  if (remaining.length === 0) {
    return 0;
  }
  if (edge.clock.now() >= deadline) {
    return remaining.length;
  }
  await edge.clock.sleep(Math.min(LOAD_POLL_MS, deadline - edge.clock.now()));
  return waitForTabs(edge, remaining, deadline);
};

const withEntry = <K, V>(
  map: ReadonlyMap<K, V>,
  key: K,
  value: V,
): ReadonlyMap<K, V> => new Map([...map, [key, value]]);

const recordStepError = (
  state: RuntimeState,
  changeIndex: number,
  plannedByIndex: ReadonlyMap<number, AppliedOutcome>,
  err: Failure,
): RuntimeState => {
  const planned = plannedByIndex.get(changeIndex);
  const kind = planned?.kind ?? "tab";
  const message = err.error.message;
  if (isGoneError(message)) {
    return {
      ...state,
      midFlightSkipped: withEntry(state.midFlightSkipped, changeIndex, {
        index: changeIndex,
        kind,
        ...(planned?.id === undefined ? {} : { id: planned.id }),
        ...(planned?.ref === undefined ? {} : { ref: planned.ref }),
        reason: "gone",
        message,
      }),
    };
  }
  return {
    ...state,
    midFlightFailed: withEntry(state.midFlightFailed, changeIndex, {
      index: changeIndex,
      kind,
      ...(planned?.id === undefined ? {} : { id: planned.id }),
      ...(planned?.ref === undefined ? {} : { ref: planned.ref }),
      code: err.error.code,
      message,
    }),
  };
};

const runOneStep = async (
  edge: Edge,
  step: Step,
  state: RuntimeState,
  plannedByIndex: ReadonlyMap<number, AppliedOutcome>,
): Promise<RuntimeState> => {
  if (isAbandoned(edge)) {
    return state;
  }
  const started = edge.clock.now();
  const call = <T>(f: () => Promise<T>): Promise<Result<T>> =>
    attempt(edge, started, f);

  if (
    step.kind !== "wait-for-load" &&
    (state.midFlightFailed.has(step.changeIndex) ||
      state.midFlightSkipped.has(step.changeIndex))
  ) {
    return state;
  }

  switch (step.kind) {
    case "create-window": {
      const created = await call(() =>
        edge.tabStrip.windows.create({
          url: step.url,
          focused: false,
          type: "normal",
        }),
      );
      if (!created.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          created.error,
        );
      }
      const windowId = created.value?.id;
      const tabId = created.value?.tabs?.[0]?.id;
      if (windowId === undefined || tabId === undefined) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          internal("Chrome created a window without an ID or initial tab"),
        );
      }
      return {
        ...state,
        refs:
          step.ref === undefined
            ? state.refs
            : withEntry(state.refs, step.ref, windowId),
        slots: withEntry(state.slots, step.slot, tabId),
        createdIds: state.createdIds.has(step.changeIndex)
          ? state.createdIds
          : withEntry(state.createdIds, step.changeIndex, windowId),
      };
    }

    case "open-tab": {
      const windowId = resolveWindow(state, step.window);
      if (!windowId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          windowId.error,
        );
      }
      const created = await call(() =>
        edge.tabStrip.tabs.create({
          windowId: windowId.value,
          url: step.url,
          ...(step.index === undefined ? {} : { index: step.index }),
          ...(step.pinned === undefined ? {} : { pinned: step.pinned }),
          active: false,
        }),
      );
      if (!created.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          created.error,
        );
      }
      const tabId = created.value.id;
      if (tabId === undefined) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          internal("Chrome created a tab without an id"),
        );
      }
      if (step.autoDiscardable !== undefined || step.muted !== undefined) {
        const updated = await call(() =>
          edge.tabStrip.tabs.update(tabId, {
            ...(step.autoDiscardable === undefined
              ? {}
              : { autoDiscardable: step.autoDiscardable }),
            ...(step.muted === undefined ? {} : { muted: step.muted }),
          }),
        );
        if (!updated.ok) {
          return recordStepError(
            state,
            step.changeIndex,
            plannedByIndex,
            updated.error,
          );
        }
      }
      return {
        ...state,
        slots: withEntry(state.slots, step.slot, tabId),
        createdIds: state.createdIds.has(step.changeIndex)
          ? state.createdIds
          : withEntry(state.createdIds, step.changeIndex, tabId),
      };
    }

    case "update-tab": {
      const tabId = resolveTab(state, step.tab);
      if (!tabId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          tabId.error,
        );
      }
      const updated = await call(() =>
        edge.tabStrip.tabs.update(tabId.value, step.properties),
      );
      return updated.ok
        ? state
        : recordStepError(
            state,
            step.changeIndex,
            plannedByIndex,
            updated.error,
          );
    }

    case "move-tab": {
      const tabId = resolveTab(state, step.tab);
      if (!tabId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          tabId.error,
        );
      }
      const windowId =
        step.window === undefined
          ? succeed(undefined)
          : resolveWindow(state, step.window);
      if (!windowId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          windowId.error,
        );
      }
      const moved = await call(() =>
        edge.tabStrip.tabs.move(tabId.value, {
          ...(windowId.value === undefined ? {} : { windowId: windowId.value }),
          index: step.index,
        }),
      );
      return moved.ok
        ? state
        : recordStepError(state, step.changeIndex, plannedByIndex, moved.error);
    }

    case "group-tabs": {
      const resolvedTabs = step.tabs.map((handle) => resolveTab(state, handle));
      const badTab = resolvedTabs.find((r) => !r.ok);
      if (badTab !== undefined && !badTab.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          badTab.error,
        );
      }
      const tabIds = resolvedTabs.flatMap((r) => (r.ok ? [r.value] : []));
      if (tabIds.length === 0) {
        return state;
      }
      const nonEmptyTabIds = tabIds as [number, ...number[]];
      const groupResult =
        step.group !== undefined
          ? await (async () => {
              const gid = resolveGroup(state, step.group!);
              if (!gid.ok) return gid;
              return call(() =>
                edge.tabStrip.tabs.group({
                  tabIds: nonEmptyTabIds,
                  groupId: gid.value,
                }),
              );
            })()
          : await (async () => {
              const wid = resolveWindow(state, step.createInWindow!);
              if (!wid.ok) return wid;
              return call(() =>
                edge.tabStrip.tabs.group({
                  tabIds: nonEmptyTabIds,
                  createProperties: { windowId: wid.value },
                }),
              );
            })();
      if (!groupResult.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          groupResult.error,
        );
      }
      const groupId = groupResult.value;
      if (
        step.title !== undefined ||
        step.color !== undefined ||
        step.collapsed !== undefined
      ) {
        const updated = await call(() =>
          edge.tabStrip.tabGroups.update(groupId, {
            ...(step.title === undefined ? {} : { title: step.title }),
            ...(step.color === undefined ? {} : { color: step.color }),
            ...(step.collapsed === undefined
              ? {}
              : { collapsed: step.collapsed }),
          }),
        );
        if (!updated.ok) {
          return recordStepError(
            state,
            step.changeIndex,
            plannedByIndex,
            updated.error,
          );
        }
      }
      return {
        ...state,
        refs:
          step.ref === undefined
            ? state.refs
            : withEntry(state.refs, step.ref, groupId),
        createdIds:
          step.createInWindow !== undefined
            ? withEntry(state.createdIds, step.changeIndex, groupId)
            : state.createdIds,
      };
    }

    case "ungroup-tabs": {
      const resolvedTabs = step.tabs.map((handle) => resolveTab(state, handle));
      const badTab = resolvedTabs.find((r) => !r.ok);
      if (badTab !== undefined && !badTab.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          badTab.error,
        );
      }
      const tabIds = resolvedTabs.flatMap((r) => (r.ok ? [r.value] : []));
      if (tabIds.length === 0) {
        return state;
      }
      const ungrouped = await call(() =>
        edge.tabStrip.tabs.ungroup(tabIds as [number, ...number[]]),
      );
      return ungrouped.ok
        ? state
        : recordStepError(
            state,
            step.changeIndex,
            plannedByIndex,
            ungrouped.error,
          );
    }

    case "update-group": {
      const groupId = resolveGroup(state, step.group);
      if (!groupId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          groupId.error,
        );
      }
      const updated = await call(() =>
        edge.tabStrip.tabGroups.update(groupId.value, {
          ...(step.title === undefined ? {} : { title: step.title }),
          ...(step.color === undefined ? {} : { color: step.color }),
          ...(step.collapsed === undefined
            ? {}
            : { collapsed: step.collapsed }),
        }),
      );
      return updated.ok
        ? state
        : recordStepError(
            state,
            step.changeIndex,
            plannedByIndex,
            updated.error,
          );
    }

    case "close-tabs": {
      const closed = await call(() =>
        edge.tabStrip.tabs.remove([...step.tabIds]),
      );
      if (closed.ok) {
        return state;
      }
      if (closed.error.error.code === "busy") {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          closed.error,
        );
      }
      const each = await closeEach(edge, call, step.tabIds);
      return each.ok
        ? state
        : recordStepError(state, step.changeIndex, plannedByIndex, each.error);
    }

    case "wait-for-load": {
      const ids = step.tabs.flatMap(({ tab }) => {
        const resolved = resolveTab(state, tab);
        return resolved.ok ? [resolved.value] : [];
      });
      const loading = await waitForTabs(edge, ids, started + step.timeoutMs);
      return { ...state, loading };
    }

    case "discard-tab": {
      const tabId = resolveTab(state, step.tab);
      if (!tabId.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          tabId.error,
        );
      }
      const discarded = await call(() =>
        edge.tabStrip.tabs.discard(tabId.value),
      );
      if (!discarded.ok) {
        return recordStepError(
          state,
          step.changeIndex,
          plannedByIndex,
          discarded.error,
        );
      }
      const replacementId = discarded.value?.id;
      return replacementId !== undefined && replacementId !== tabId.value
        ? {
            ...state,
            newIds: withEntry(state.newIds, step.changeIndex, replacementId),
          }
        : state;
    }
  }
};

export type RunResult = {
  readonly response: ApplySuccess | Failure;
  readonly affectedTabs: readonly AffectedTabDiff[];
};

/** Executes compiled steps through `edge` and builds the final `ApplySuccess` response. */
export const runSteps = async (
  edge: Edge,
  input: {
    readonly steps: readonly Step[];
    readonly plannedApplied: readonly AppliedOutcome[];
    readonly unchanged: readonly UnchangedOutcome[];
    readonly skipped: readonly SkippedOutcome[];
    readonly affectedTabs: readonly AffectedTabDiff[];
  },
): Promise<RunResult> => {
  const plannedByIndex = new Map<number, AppliedOutcome>(
    input.plannedApplied.map((item) => [item.index, item]),
  );

  const execute = async (
    index: number,
    state: RuntimeState,
  ): Promise<RuntimeState> => {
    const step = input.steps[index];
    if (step === undefined || isAbandoned(edge)) {
      return state;
    }
    const next = await runOneStep(edge, step, state, plannedByIndex);
    return execute(index + 1, next);
  };

  try {
    const finalState = await execute(0, INITIAL_RUNTIME);
    const applied: readonly AppliedOutcome[] = input.plannedApplied.flatMap(
      (item) => {
        if (
          finalState.midFlightSkipped.has(item.index) ||
          finalState.midFlightFailed.has(item.index)
        ) {
          return [];
        }
        const assignedId = item.id ?? finalState.createdIds.get(item.index);
        const newId = finalState.newIds.get(item.index);
        return [
          {
            ...item,
            ...(assignedId === undefined ? {} : { id: assignedId }),
            ...(newId === undefined ? {} : { newId }),
          },
        ];
      },
    );
    const skipped: readonly SkippedOutcome[] = [
      ...input.skipped,
      ...finalState.midFlightSkipped.values(),
    ].toSorted((a, b) => a.index - b.index);
    const failed: readonly FailedOutcome[] = [
      ...finalState.midFlightFailed.values(),
    ].toSorted((a, b) => a.index - b.index);

    const affectedTabs: readonly AffectedTabDiff[] = input.affectedTabs.map(
      (entry) => {
        if (entry.id === undefined) {
          return entry;
        }
        const matchingApplied = applied.find((a) => a.id === entry.id);
        return matchingApplied?.newId !== undefined
          ? { ...entry, newId: matchingApplied.newId }
          : entry;
      },
    );

    return {
      response: {
        protocol: PROTOCOL_VERSION,
        ok: true,
        command: "apply",
        dryRun: false,
        applied,
        unchanged: input.unchanged,
        skipped,
        failed,
        loading: finalState.loading,
      },
      affectedTabs,
    };
  } catch (error) {
    return {
      response: internal(`executing apply steps failed: ${messageOf(error)}`),
      affectedTabs: input.affectedTabs,
    };
  }
};
