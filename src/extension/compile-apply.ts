// Pure synchronous `apply` compiler: evaluates batch `require` rules,
// per-change existence, `when` preconditions, Chrome eligibility, form
// safety, and `patch` vs. `replace` semantic diffs against `BrowserState`,
// emitting deterministic non-focusing steps with `discard-tab` last.

import {
  type AppliedOutcome,
  type ApplyChange,
  type ApplyMode,
  type ApplyRequest,
  type ApplySuccess,
  CLEARABLE_GROUP_DEFAULTS,
  CLEARABLE_TAB_DEFAULTS,
  evalBoolean,
  failure,
  type Failure,
  type GroupChange,
  type GroupNode,
  type GroupTarget,
  type MismatchPolicy,
  type PreconditionMismatch,
  PROTOCOL_VERSION,
  type RuleList,
  type SkipReason,
  type SkippedOutcome,
  type TabChange,
  type TabNode,
  type TabSpec,
  type UnchangedOutcome,
  type WindowChange,
  type WindowNode,
  type WindowTarget,
} from "../protocol/index.ts";
import type { AffectedTabDiff } from "./history.ts";
import type { BrowserState } from "./state.ts";
import {
  type GroupHandle,
  LOAD_TIMEOUT_MS,
  type Step,
  type TabHandle,
  type WindowHandle,
} from "./steps.ts";
import type { TabUpdateProperties } from "./tab-strip.ts";

export type CompiledApply =
  | {
      readonly kind: "aborted";
      readonly failure: Failure;
      readonly affectedTabs: readonly AffectedTabDiff[];
    }
  | {
      readonly kind: "dry-run";
      readonly response: ApplySuccess;
      readonly affectedTabs: readonly AffectedTabDiff[];
    }
  | {
      readonly kind: "execute";
      readonly steps: readonly Step[];
      readonly plannedApplied: readonly AppliedOutcome[];
      readonly unchanged: readonly UnchangedOutcome[];
      readonly skipped: readonly SkippedOutcome[];
      readonly affectedTabs: readonly AffectedTabDiff[];
    };

const isFileUrl = (value: string): boolean =>
  URL.parse(value)?.protocol === "file:";

/** Whether any URL in `request` uses the `file:` scheme. */
export const applyNeedsFileAccess = (request: ApplyRequest): boolean =>
  request.changes.some((change) => {
    if (change.to === undefined || change.to === null) {
      return false;
    }
    if (change.kind === "tab") {
      return change.to.url !== undefined && isFileUrl(change.to.url);
    }
    if (change.kind === "group") {
      return change.to.tabs?.some((tab) => isFileUrl(tab.url)) === true;
    }
    return (
      (change.to.url !== undefined && isFileUrl(change.to.url)) ||
      change.to.tabs?.some((tab) => isFileUrl(tab.url)) === true
    );
  });

/**
 * Returns the tab IDs that require an unsubmitted-form check before
 * compiling `request` against `state`.
 */
export const applyFormTargetIds = (
  state: BrowserState,
  request: ApplyRequest,
): ReadonlySet<number> => {
  const batchMode: ApplyMode = request.mode ?? "patch";
  const ids = request.changes.flatMap((change): readonly number[] => {
    if (change.force === true || change.id === undefined) {
      return [];
    }
    const mode = change.mode ?? batchMode;
    if (change.kind === "tab") {
      const tab = state.byId.tab[String(change.id)];
      if (tab === undefined) {
        return [];
      }
      const destructive =
        change.to === null ||
        (change.to !== undefined &&
          (change.to.discarded === true ||
            (change.to.url !== undefined && change.to.url !== tab.url)));
      return destructive ? [tab.id] : [];
    }
    if (change.kind === "group") {
      const group = state.byId.group[String(change.id)];
      if (group === undefined) {
        return [];
      }
      const touchesTabs =
        change.to === null ||
        (change.to !== undefined &&
          (change.to.tabs !== undefined || mode === "replace"));
      return touchesTabs ? group.tabs.map((t) => t.id) : [];
    }
    const win = state.byId.window[String(change.id)];
    if (win === undefined || change.to !== null) {
      return [];
    }
    return win.items.flatMap((item) =>
      item.kind === "group" ? item.tabs.map((t) => t.id) : [item.id],
    );
  });
  return new Set(ids);
};

const firstFailingRule = (rules: RuleList, data: unknown): number | null => {
  const idx = rules.findIndex((rule) => !evalBoolean(rule, data));
  return idx === -1 ? null : idx;
};

const resolveWindowHandle = (
  state: BrowserState,
  target: WindowTarget | undefined,
): WindowHandle | null => {
  if (target === undefined) {
    return state.lastFocusedWindowId === null
      ? null
      : { kind: "id", id: state.lastFocusedWindowId };
  }
  if (typeof target === "object") {
    return { kind: "ref", ref: target.ref };
  }
  return state.byId.window[String(target)] === undefined
    ? null
    : { kind: "id", id: target };
};

const resolveGroupHandle = (
  state: BrowserState,
  target: GroupTarget,
): GroupHandle | null =>
  typeof target === "object"
    ? { kind: "ref", ref: target.ref }
    : state.byId.group[String(target)] === undefined
      ? null
      : { kind: "id", id: target };

const groupTitleOf = (
  state: BrowserState,
  groupId: number | null,
): string | undefined =>
  groupId === null ? undefined : state.byId.group[String(groupId)]?.title;

const tabMatchesSpec = (tab: TabNode, spec: TabSpec): boolean =>
  tab.url === spec.url &&
  (spec.pinned === undefined || tab.pinned === spec.pinned) &&
  (spec.autoDiscardable === undefined ||
    tab.autoDiscardable === spec.autoDiscardable) &&
  (spec.muted === undefined || tab.muted === spec.muted) &&
  (spec.discarded !== true || tab.discarded);

type ChangeDraft = {
  readonly mainSteps: readonly Step[];
  readonly discardSteps: readonly Step[];
  readonly openedForLoad: readonly {
    readonly changeIndex: number;
    readonly tab: TabHandle;
  }[];
  readonly applied: readonly AppliedOutcome[];
  readonly unchanged: readonly UnchangedOutcome[];
  readonly mismatches: readonly {
    readonly policy: MismatchPolicy;
    readonly mismatch: PreconditionMismatch;
    readonly skipped: SkippedOutcome;
  }[];
  readonly affectedTabs: readonly AffectedTabDiff[];
};

const EMPTY_DRAFT: ChangeDraft = {
  mainSteps: [],
  discardSteps: [],
  openedForLoad: [],
  applied: [],
  unchanged: [],
  mismatches: [],
  affectedTabs: [],
};

const mergeDrafts = (a: ChangeDraft, b: ChangeDraft): ChangeDraft => ({
  mainSteps: [...a.mainSteps, ...b.mainSteps],
  discardSteps: [...a.discardSteps, ...b.discardSteps],
  openedForLoad: [...a.openedForLoad, ...b.openedForLoad],
  applied: [...a.applied, ...b.applied],
  unchanged: [...a.unchanged, ...b.unchanged],
  mismatches: [...a.mismatches, ...b.mismatches],
  affectedTabs: [...a.affectedTabs, ...b.affectedTabs],
});

const singleMismatch = (
  index: number,
  change: ApplyChange,
  policy: MismatchPolicy,
  reason: SkipReason,
  message: string,
  affectedTabs: readonly AffectedTabDiff[] = [],
  failedRuleIndex?: number,
): ChangeDraft => ({
  ...EMPTY_DRAFT,
  mismatches: [
    {
      policy,
      mismatch: {
        scope: "change",
        index,
        kind: change.kind,
        ...(change.id === undefined ? {} : { id: change.id }),
        reason,
        message,
        ...(failedRuleIndex === undefined ? {} : { failedRuleIndex }),
      },
      skipped: {
        index,
        kind: change.kind,
        ...(change.id === undefined ? {} : { id: change.id }),
        ...(change.ref === undefined ? {} : { ref: change.ref }),
        reason,
        message,
        ...(failedRuleIndex === undefined ? {} : { failedRuleIndex }),
      },
    },
  ],
  affectedTabs,
});

const checkWhen = (
  state: BrowserState,
  index: number,
  change: ApplyChange,
  policy: MismatchPolicy,
  context: {
    readonly node: WindowNode | GroupNode | TabNode;
    readonly window: WindowNode | null;
    readonly group: GroupNode | null;
    readonly tab: TabNode | null;
  },
): ChangeDraft | null => {
  if (change.when === undefined || change.when.length === 0) {
    return null;
  }
  const failedAt = firstFailingRule(change.when, {
    now: state.capturedAt,
    node: context.node,
    window: context.window,
    group: context.group,
    tab: context.tab,
    byId: state.byId,
  });
  if (failedAt === null) {
    return null;
  }
  const grpTitle =
    context.tab === null ? undefined : groupTitleOf(state, context.tab.groupId);
  const affected: readonly AffectedTabDiff[] =
    context.tab === null
      ? []
      : [
          {
            id: context.tab.id,
            title: context.tab.title,
            url: context.tab.url,
            ...(grpTitle === undefined ? {} : { groupTitle: grpTitle }),
            action: "skipped",
            reason: `when rule #${failedAt} evaluated to false`,
          },
        ];
  return singleMismatch(
    index,
    change,
    policy,
    "precondition-failed",
    `when rule #${failedAt} evaluated to false`,
    affected,
    failedAt,
  );
};

const compileTabChange = (
  state: BrowserState,
  index: number,
  change: TabChange,
  mode: ApplyMode,
  policy: MismatchPolicy,
): ChangeDraft => {
  const force = change.force === true;
  if (change.id === undefined) {
    const to = change.to!;
    const windowHandle = resolveWindowHandle(state, to.windowId);
    if (windowHandle === null) {
      return singleMismatch(
        index,
        change,
        policy,
        to.windowId === undefined ? "no-window" : "gone",
        to.windowId === undefined
          ? "no normal browser window is open to hold the new tab"
          : `window ${String(to.windowId)} does not exist`,
      );
    }
    const groupHandle =
      to.groupId !== undefined && to.groupId !== null
        ? resolveGroupHandle(state, to.groupId)
        : null;
    if (
      to.groupId !== undefined &&
      to.groupId !== null &&
      groupHandle === null
    ) {
      return singleMismatch(
        index,
        change,
        policy,
        "gone",
        `group ${String(to.groupId)} does not exist`,
      );
    }
    const slot = `c${index}.t0`;
    const handle: TabHandle = { kind: "slot", slot };
    const mainSteps: Step[] = [
      {
        kind: "open-tab",
        changeIndex: index,
        slot,
        window: windowHandle,
        url: to.url!,
        ...(to.index === undefined ? {} : { index: to.index }),
        ...(to.pinned === undefined ? {} : { pinned: to.pinned }),
        ...(to.autoDiscardable === undefined
          ? {}
          : { autoDiscardable: to.autoDiscardable }),
        ...(to.muted === undefined ? {} : { muted: to.muted }),
      },
      ...(groupHandle === null
        ? []
        : [
            {
              kind: "group-tabs" as const,
              changeIndex: index,
              tabs: [handle],
              group: groupHandle,
            },
          ]),
    ];
    const discardSteps: readonly Step[] =
      to.discarded === true
        ? [{ kind: "discard-tab", changeIndex: index, tab: handle }]
        : [];
    return {
      ...EMPTY_DRAFT,
      mainSteps,
      discardSteps,
      openedForLoad: [{ changeIndex: index, tab: handle }],
      applied: [
        {
          index,
          kind: "tab",
          ...(change.ref === undefined ? {} : { ref: change.ref }),
          detail: to.discarded === true ? "opened and discarded" : "opened",
        },
      ],
      affectedTabs: [
        {
          title: to.url!,
          url: to.url!,
          action: "opened",
          transitions: [`→ ${to.url!}`],
        },
      ],
    };
  }

  const tab = state.byId.tab[String(change.id)];
  if (tab === undefined) {
    return singleMismatch(
      index,
      change,
      policy,
      "gone",
      `tab ${change.id} no longer exists`,
    );
  }
  const win = state.byId.window[String(tab.windowId)] ?? null;
  const grp =
    tab.groupId === null
      ? null
      : (state.byId.group[String(tab.groupId)] ?? null);
  const whenFail = checkWhen(state, index, change, policy, {
    node: tab,
    window: win,
    group: grp,
    tab,
  });
  if (whenFail !== null) {
    return whenFail;
  }
  if (change.to === undefined) {
    return {
      ...EMPTY_DRAFT,
      unchanged: [{ index, kind: "tab", id: tab.id }],
    };
  }
  if (change.to === null) {
    if (!force && tab.form === "unsubmitted") {
      return singleMismatch(
        index,
        change,
        policy,
        "unsubmitted-form",
        `tab ${tab.id} holds an unsubmitted form`,
        [
          {
            id: tab.id,
            title: tab.title,
            url: tab.url,
            ...(grp === null ? {} : { groupTitle: grp.title }),
            action: "skipped",
            reason: "unsubmitted form",
          },
        ],
      );
    }
    return {
      ...EMPTY_DRAFT,
      mainSteps: [{ kind: "close-tabs", changeIndex: index, tabIds: [tab.id] }],
      applied: [{ index, kind: "tab", id: tab.id, detail: "closed" }],
      affectedTabs: [
        {
          id: tab.id,
          title: tab.title,
          url: tab.url,
          ...(grp === null ? {} : { groupTitle: grp.title }),
          action: "closed",
          transitions: [`${tab.url} → closed`],
        },
      ],
    };
  }

  const rawTo = change.to;
  const to =
    mode === "replace"
      ? {
          ...CLEARABLE_TAB_DEFAULTS,
          ...rawTo,
        }
      : rawTo;

  const transitions: string[] = [];
  const mainSteps: Step[] = [];
  const discardSteps: Step[] = [];
  const tabHandle: TabHandle = { kind: "id", id: tab.id };

  const urlChanging = to.url !== undefined && to.url !== tab.url;
  const wantsDiscard = to.discarded === true && !tab.discarded;

  if (wantsDiscard && tab.active) {
    return singleMismatch(
      index,
      change,
      policy,
      "active",
      `tab ${tab.id} is the active tab of window ${tab.windowId} and cannot be discarded`,
      [
        {
          id: tab.id,
          title: tab.title,
          url: tab.url,
          ...(grp === null ? {} : { groupTitle: grp.title }),
          action: "skipped",
          reason: "active tab",
        },
      ],
    );
  }
  if ((wantsDiscard || urlChanging) && !force && tab.form === "unsubmitted") {
    return singleMismatch(
      index,
      change,
      policy,
      "unsubmitted-form",
      `tab ${tab.id} holds an unsubmitted form`,
      [
        {
          id: tab.id,
          title: tab.title,
          url: tab.url,
          ...(grp === null ? {} : { groupTitle: grp.title }),
          action: "skipped",
          reason: "unsubmitted form",
        },
      ],
    );
  }

  const updateProps: {
    url?: string;
    pinned?: boolean;
    autoDiscardable?: boolean;
    muted?: boolean;
  } = {};
  if (urlChanging && to.url !== undefined) {
    updateProps.url = to.url;
    transitions.push(`url: ${tab.url} → ${to.url}`);
  }
  if (to.pinned !== undefined && to.pinned !== tab.pinned) {
    updateProps.pinned = to.pinned;
    transitions.push(`pinned: ${tab.pinned} → ${to.pinned}`);
  }
  if (
    to.autoDiscardable !== undefined &&
    to.autoDiscardable !== tab.autoDiscardable
  ) {
    updateProps.autoDiscardable = to.autoDiscardable;
    transitions.push(
      `autoDiscardable: ${tab.autoDiscardable} → ${to.autoDiscardable}`,
    );
  }
  if (to.muted !== undefined && to.muted !== tab.muted) {
    updateProps.muted = to.muted;
    transitions.push(`muted: ${tab.muted} → ${to.muted}`);
  }
  if (Object.keys(updateProps).length > 0) {
    mainSteps.push({
      kind: "update-tab",
      changeIndex: index,
      tab: tabHandle,
      properties: updateProps as TabUpdateProperties,
    });
  }

  if (to.windowId !== undefined || to.index !== undefined) {
    const targetWindow =
      to.windowId === undefined
        ? undefined
        : resolveWindowHandle(state, to.windowId);
    if (to.windowId !== undefined && targetWindow === null) {
      return singleMismatch(
        index,
        change,
        policy,
        "gone",
        `window ${String(to.windowId)} does not exist`,
      );
    }
    const resolvedTargetWindow: WindowHandle | undefined =
      targetWindow ?? undefined;
    const windowChanged =
      resolvedTargetWindow !== undefined &&
      (resolvedTargetWindow.kind === "ref" ||
        resolvedTargetWindow.id !== tab.windowId);
    const indexChanged = to.index !== undefined && to.index !== tab.index;
    if (windowChanged || indexChanged) {
      mainSteps.push({
        kind: "move-tab",
        changeIndex: index,
        tab: tabHandle,
        ...(windowChanged && resolvedTargetWindow !== undefined
          ? { window: resolvedTargetWindow }
          : {}),
        index: to.index ?? tab.index,
      });
      if (windowChanged && resolvedTargetWindow !== undefined) {
        transitions.push(
          `windowId: ${tab.windowId} → ${resolvedTargetWindow.kind === "ref" ? resolvedTargetWindow.ref : resolvedTargetWindow.id}`,
        );
      }
      if (indexChanged) {
        transitions.push(`index: ${tab.index} → ${to.index}`);
      }
    }
  }

  if (to.groupId !== undefined) {
    if (to.groupId === null) {
      if (tab.groupId !== null) {
        mainSteps.push({
          kind: "ungroup-tabs",
          changeIndex: index,
          tabs: [tabHandle],
        });
        transitions.push(`group: ${grp?.title ?? tab.groupId} → ungrouped`);
      }
    } else {
      const targetGroup = resolveGroupHandle(state, to.groupId);
      if (targetGroup === null) {
        return singleMismatch(
          index,
          change,
          policy,
          "gone",
          `group ${String(to.groupId)} does not exist`,
        );
      }
      if (targetGroup.kind === "ref" || targetGroup.id !== tab.groupId) {
        mainSteps.push({
          kind: "group-tabs",
          changeIndex: index,
          tabs: [tabHandle],
          group: targetGroup,
        });
        transitions.push(
          `group: ${grp?.title ?? "ungrouped"} → ${targetGroup.kind === "ref" ? targetGroup.ref : (state.byId.group[String(targetGroup.id)]?.title ?? targetGroup.id)}`,
        );
      }
    }
  }

  if (wantsDiscard) {
    discardSteps.push({
      kind: "discard-tab",
      changeIndex: index,
      tab: tabHandle,
    });
    transitions.push("discarded: false → true");
  }

  if (mainSteps.length === 0 && discardSteps.length === 0) {
    return {
      ...EMPTY_DRAFT,
      unchanged: [{ index, kind: "tab", id: tab.id }],
      affectedTabs: [
        {
          id: tab.id,
          title: tab.title,
          url: tab.url,
          ...(grp === null ? {} : { groupTitle: grp.title }),
          action: "unchanged",
        },
      ],
    };
  }

  const primaryAction =
    wantsDiscard && mainSteps.length === 0
      ? "discarded"
      : mainSteps.some((s) => s.kind === "ungroup-tabs") &&
          mainSteps.length === 1
        ? "ungrouped"
        : mainSteps.some((s) => s.kind === "group-tabs") &&
            mainSteps.length === 1
          ? "grouped"
          : mainSteps.some((s) => s.kind === "move-tab") &&
              mainSteps.length === 1
            ? "moved"
            : "updated";

  return {
    ...EMPTY_DRAFT,
    mainSteps,
    discardSteps,
    applied: [
      {
        index,
        kind: "tab",
        id: tab.id,
        detail: transitions.join("; "),
      },
    ],
    affectedTabs: [
      {
        id: tab.id,
        title: tab.title,
        url: tab.url,
        ...(grp === null ? {} : { groupTitle: grp.title }),
        action: primaryAction,
        transitions,
      },
    ],
  };
};

const compileGroupChange = (
  state: BrowserState,
  index: number,
  change: GroupChange,
  mode: ApplyMode,
  policy: MismatchPolicy,
): ChangeDraft => {
  const force = change.force === true;
  if (change.id === undefined) {
    const to = change.to!;
    const specs = to.tabs!;
    const explicitWin =
      to.windowId === undefined
        ? null
        : resolveWindowHandle(state, to.windowId);
    if (to.windowId !== undefined && explicitWin === null) {
      return singleMismatch(
        index,
        change,
        policy,
        "gone",
        `window ${String(to.windowId)} does not exist`,
      );
    }
    const existingWin: WindowHandle | null =
      explicitWin ??
      (state.lastFocusedWindowId === null
        ? null
        : { kind: "id", id: state.lastFocusedWindowId });
    if (existingWin === null && to.createWindow !== true) {
      return singleMismatch(
        index,
        change,
        policy,
        "no-window",
        "no normal browser window can hold the new group and createWindow is not true",
      );
    }

    const firstSpec = specs[0]!;
    const firstSlot = `c${index}.t0`;
    const firstHandle: TabHandle = { kind: "slot", slot: firstSlot };
    const winRef = `$__win_${index}` as const;
    const windowHandle: WindowHandle = existingWin ?? {
      kind: "ref",
      ref: winRef,
    };

    const openFirst: Step =
      existingWin === null
        ? {
            kind: "create-window",
            changeIndex: index,
            ref: winRef as never,
            slot: firstSlot,
            url: firstSpec.url,
          }
        : {
            kind: "open-tab",
            changeIndex: index,
            slot: firstSlot,
            window: existingWin,
            url: firstSpec.url,
            ...(firstSpec.pinned === undefined
              ? {}
              : { pinned: firstSpec.pinned }),
            ...(firstSpec.autoDiscardable === undefined
              ? {}
              : { autoDiscardable: firstSpec.autoDiscardable }),
            ...(firstSpec.muted === undefined
              ? {}
              : { muted: firstSpec.muted }),
          };

    const restEntries = specs.slice(1).map((spec, offset) => {
      const slot = `c${index}.t${offset + 1}`;
      const handle: TabHandle = { kind: "slot", slot };
      const step: Step = {
        kind: "open-tab",
        changeIndex: index,
        slot,
        window: windowHandle,
        url: spec.url,
        ...(spec.pinned === undefined ? {} : { pinned: spec.pinned }),
        ...(spec.autoDiscardable === undefined
          ? {}
          : { autoDiscardable: spec.autoDiscardable }),
        ...(spec.muted === undefined ? {} : { muted: spec.muted }),
      };
      return { spec, handle, step };
    });

    const allHandles: readonly TabHandle[] = [
      firstHandle,
      ...restEntries.map((e) => e.handle),
    ];
    const title = to.title === null ? "" : to.title;
    const groupStep: Step = {
      kind: "group-tabs",
      changeIndex: index,
      ...(change.ref === undefined ? {} : { ref: change.ref }),
      tabs: allHandles,
      createInWindow: windowHandle,
      ...(title === undefined ? {} : { title }),
      ...(to.color === undefined ? {} : { color: to.color }),
      ...(to.collapsed === undefined ? {} : { collapsed: to.collapsed }),
    };

    const discardSteps: readonly Step[] = [
      ...(firstSpec.discarded === true && existingWin !== null
        ? [
            {
              kind: "discard-tab" as const,
              changeIndex: index,
              tab: firstHandle,
            },
          ]
        : []),
      ...restEntries.flatMap((e) =>
        e.spec.discarded === true
          ? [
              {
                kind: "discard-tab" as const,
                changeIndex: index,
                tab: e.handle,
              },
            ]
          : [],
      ),
    ];

    return {
      ...EMPTY_DRAFT,
      mainSteps: [openFirst, ...restEntries.map((e) => e.step), groupStep],
      discardSteps,
      openedForLoad: allHandles.map((tab) => ({ changeIndex: index, tab })),
      applied: [
        {
          index,
          kind: "group",
          ...(change.ref === undefined ? {} : { ref: change.ref }),
          detail: `created group ${JSON.stringify(title ?? "")} with ${specs.length} tab(s)`,
        },
      ],
      affectedTabs: specs.map((spec) => ({
        title: spec.url,
        url: spec.url,
        ...(title === undefined ? {} : { groupTitle: title }),
        action: "opened",
        transitions: [`→ ${spec.url}`],
      })),
    };
  }

  const group = state.byId.group[String(change.id)];
  if (group === undefined) {
    return singleMismatch(
      index,
      change,
      policy,
      "gone",
      `group ${change.id} no longer exists`,
    );
  }
  const win = state.byId.window[String(group.windowId)] ?? null;
  const whenFail = checkWhen(state, index, change, policy, {
    node: group,
    window: win,
    group,
    tab: null,
  });
  if (whenFail !== null) {
    return whenFail;
  }
  if (change.to === undefined) {
    return {
      ...EMPTY_DRAFT,
      unchanged: [{ index, kind: "group", id: group.id }],
    };
  }
  if (change.to === null) {
    const kept = force
      ? []
      : group.tabs.filter((tab) => tab.form === "unsubmitted");
    const closing = group.tabs.filter((tab) => !kept.includes(tab));
    if (kept.length > 0 && policy === "abort") {
      return singleMismatch(
        index,
        change,
        policy,
        "unsubmitted-form",
        `${kept.length} tab(s) in group ${JSON.stringify(group.title)} hold unsubmitted forms`,
        kept.map((tab) => ({
          id: tab.id,
          title: tab.title,
          url: tab.url,
          groupTitle: group.title,
          action: "skipped",
          reason: "unsubmitted form",
        })),
      );
    }
    const steps: readonly Step[] =
      closing.length > 0
        ? [
            {
              kind: "close-tabs",
              changeIndex: index,
              tabIds: closing.map((t) => t.id),
            },
          ]
        : [];
    const affected: readonly AffectedTabDiff[] = [
      ...closing.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        groupTitle: group.title,
        action: "closed" as const,
        transitions: [`${tab.url} → closed`],
      })),
      ...kept.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        groupTitle: group.title,
        action: "skipped" as const,
        reason: "unsubmitted form",
      })),
    ];
    if (closing.length === 0 && kept.length > 0) {
      return singleMismatch(
        index,
        change,
        policy,
        "unsubmitted-form",
        `all ${kept.length} tab(s) in group ${JSON.stringify(group.title)} hold unsubmitted forms`,
        affected,
      );
    }
    return {
      ...EMPTY_DRAFT,
      mainSteps: steps,
      applied: [
        {
          index,
          kind: "group",
          id: group.id,
          detail: `closed ${closing.length} tab(s)${kept.length > 0 ? `, kept ${kept.length} with unsubmitted forms` : ""}`,
        },
      ],
      affectedTabs: affected,
    };
  }

  const rawTo = change.to;
  const desiredTitle =
    rawTo.title === null
      ? ""
      : rawTo.title !== undefined
        ? rawTo.title
        : mode === "replace"
          ? CLEARABLE_GROUP_DEFAULTS.title
          : group.title;
  const desiredColor =
    rawTo.color !== undefined
      ? rawTo.color
      : mode === "replace"
        ? CLEARABLE_GROUP_DEFAULTS.color
        : group.color;
  const desiredCollapsed =
    rawTo.collapsed !== undefined
      ? rawTo.collapsed
      : mode === "replace"
        ? CLEARABLE_GROUP_DEFAULTS.collapsed
        : group.collapsed;
  const desiredTabs: readonly TabSpec[] | undefined =
    rawTo.tabs !== undefined
      ? rawTo.tabs
      : mode === "replace"
        ? CLEARABLE_GROUP_DEFAULTS.tabs
        : undefined;

  const mainSteps: Step[] = [];
  const discardSteps: Step[] = [];
  const openedForLoad: {
    readonly changeIndex: number;
    readonly tab: TabHandle;
  }[] = [];
  const affectedTabs: AffectedTabDiff[] = [];
  const details: string[] = [];

  const groupHandle: GroupHandle = { kind: "id", id: group.id };
  const metaChanged =
    desiredTitle !== group.title ||
    desiredColor !== group.color ||
    desiredCollapsed !== group.collapsed;
  if (metaChanged) {
    mainSteps.push({
      kind: "update-group",
      changeIndex: index,
      group: groupHandle,
      ...(desiredTitle !== group.title ? { title: desiredTitle } : {}),
      ...(desiredColor !== group.color ? { color: desiredColor } : {}),
      ...(desiredCollapsed !== group.collapsed
        ? { collapsed: desiredCollapsed }
        : {}),
    });
    if (desiredTitle !== group.title) {
      details.push(
        `title: ${JSON.stringify(group.title)} → ${JSON.stringify(desiredTitle)}`,
      );
    }
    if (desiredColor !== group.color) {
      details.push(`color: ${group.color} → ${desiredColor}`);
    }
    if (desiredCollapsed !== group.collapsed) {
      details.push(`collapsed: ${group.collapsed} → ${desiredCollapsed}`);
    }
  }

  if (desiredTabs !== undefined) {
    const alreadyMatches =
      group.tabs.length === desiredTabs.length &&
      group.tabs.every((tab, idx) => tabMatchesSpec(tab, desiredTabs[idx]!));

    if (!alreadyMatches) {
      const kept = force
        ? []
        : group.tabs.filter((tab) => tab.form === "unsubmitted");
      const leaving = group.tabs.filter((tab) => !kept.includes(tab));

      if (kept.length > 0 && policy === "abort") {
        return singleMismatch(
          index,
          change,
          policy,
          "unsubmitted-form",
          `${kept.length} tab(s) in group ${JSON.stringify(group.title)} hold unsubmitted forms`,
          kept.map((tab) => ({
            id: tab.id,
            title: tab.title,
            url: tab.url,
            groupTitle: group.title,
            action: "skipped",
            reason: "unsubmitted form",
          })),
        );
      }

      // Keep one leaving tab alive while opening the first replacement tab
      // so Chrome does not delete the group before the new tabs join it.
      const keeper =
        kept.length === 0 && desiredTabs.length > 0
          ? leaving.at(-1)
          : undefined;
      const closeBefore = leaving.filter((t) => t !== keeper);

      if (closeBefore.length > 0) {
        mainSteps.push({
          kind: "close-tabs",
          changeIndex: index,
          tabIds: closeBefore.map((t) => t.id),
        });
      }

      const windowHandle: WindowHandle = { kind: "id", id: group.windowId };
      const openedHandles = desiredTabs.map((spec, offset) => {
        const slot = `c${index}.t${offset}`;
        const handle: TabHandle = { kind: "slot", slot };
        mainSteps.push({
          kind: "open-tab",
          changeIndex: index,
          slot,
          window: windowHandle,
          url: spec.url,
          ...(spec.pinned === undefined ? {} : { pinned: spec.pinned }),
          ...(spec.autoDiscardable === undefined
            ? {}
            : { autoDiscardable: spec.autoDiscardable }),
          ...(spec.muted === undefined ? {} : { muted: spec.muted }),
        });
        openedForLoad.push({ changeIndex: index, tab: handle });
        if (spec.discarded === true) {
          discardSteps.push({
            kind: "discard-tab",
            changeIndex: index,
            tab: handle,
          });
        }
        affectedTabs.push({
          title: spec.url,
          url: spec.url,
          groupTitle: desiredTitle,
          action: "opened",
          transitions: [`→ ${spec.url}`],
        });
        return handle;
      });

      if (openedHandles.length > 0) {
        mainSteps.push({
          kind: "group-tabs",
          changeIndex: index,
          tabs: openedHandles,
          group: groupHandle,
        });
      }

      if (keeper !== undefined) {
        mainSteps.push({
          kind: "close-tabs",
          changeIndex: index,
          tabIds: [keeper.id],
        });
      }

      if (desiredCollapsed && openedHandles.length > 0) {
        mainSteps.push({
          kind: "update-group",
          changeIndex: index,
          group: groupHandle,
          collapsed: true,
        });
      }

      for (const tab of leaving) {
        affectedTabs.push({
          id: tab.id,
          title: tab.title,
          url: tab.url,
          groupTitle: group.title,
          action: "closed",
          transitions: [`${tab.url} → closed`],
        });
      }
      for (const tab of kept) {
        affectedTabs.push({
          id: tab.id,
          title: tab.title,
          url: tab.url,
          groupTitle: group.title,
          action: "skipped",
          reason: "unsubmitted form",
        });
      }
      details.push(
        `opened ${desiredTabs.length}, closed ${leaving.length}${kept.length > 0 ? `, kept ${kept.length}` : ""}`,
      );
    }
  }

  if (mainSteps.length === 0 && discardSteps.length === 0) {
    return {
      ...EMPTY_DRAFT,
      unchanged: [{ index, kind: "group", id: group.id }],
    };
  }

  return {
    ...EMPTY_DRAFT,
    mainSteps,
    discardSteps,
    openedForLoad,
    applied: [
      {
        index,
        kind: "group",
        id: group.id,
        detail: details.join("; "),
      },
    ],
    affectedTabs,
  };
};

const compileWindowChange = (
  state: BrowserState,
  index: number,
  change: WindowChange,
  policy: MismatchPolicy,
): ChangeDraft => {
  const force = change.force === true;
  if (change.id === undefined) {
    const to = change.to!;
    const specs: readonly TabSpec[] =
      to.tabs !== undefined ? to.tabs : [{ url: to.url! }];
    const first = specs[0]!;
    const firstSlot = `c${index}.t0`;
    const firstHandle: TabHandle = { kind: "slot", slot: firstSlot };
    const winRef = change.ref ?? (`$__win_${index}` as never);
    const winHandle: WindowHandle = { kind: "ref", ref: winRef };

    const mainSteps: Step[] = [
      {
        kind: "create-window",
        changeIndex: index,
        ref: winRef,
        slot: firstSlot,
        url: first.url,
      },
      ...specs.slice(1).map((spec, offset): Step => ({
        kind: "open-tab",
        changeIndex: index,
        slot: `c${index}.t${offset + 1}`,
        window: winHandle,
        url: spec.url,
        ...(spec.pinned === undefined ? {} : { pinned: spec.pinned }),
        ...(spec.autoDiscardable === undefined
          ? {}
          : { autoDiscardable: spec.autoDiscardable }),
        ...(spec.muted === undefined ? {} : { muted: spec.muted }),
      })),
    ];
    const allHandles: readonly TabHandle[] = [
      firstHandle,
      ...specs.slice(1).map((_, offset): TabHandle => ({
        kind: "slot",
        slot: `c${index}.t${offset + 1}`,
      })),
    ];
    const discardSteps: readonly Step[] = specs
      .slice(1)
      .flatMap((spec, offset) =>
        spec.discarded === true
          ? [
              {
                kind: "discard-tab" as const,
                changeIndex: index,
                tab: {
                  kind: "slot" as const,
                  slot: `c${index}.t${offset + 1}`,
                },
              },
            ]
          : [],
      );

    return {
      ...EMPTY_DRAFT,
      mainSteps,
      discardSteps,
      openedForLoad: allHandles.map((tab) => ({ changeIndex: index, tab })),
      applied: [
        {
          index,
          kind: "window",
          ...(change.ref === undefined ? {} : { ref: change.ref }),
          detail: `created unfocused window with ${specs.length} tab(s)`,
        },
      ],
      affectedTabs: specs.map((spec) => ({
        title: spec.url,
        url: spec.url,
        action: "opened",
        transitions: [`→ ${spec.url}`],
      })),
    };
  }

  const win = state.byId.window[String(change.id)];
  if (win === undefined) {
    return singleMismatch(
      index,
      change,
      policy,
      "gone",
      `window ${change.id} no longer exists`,
    );
  }
  const whenFail = checkWhen(state, index, change, policy, {
    node: win,
    window: win,
    group: null,
    tab: null,
  });
  if (whenFail !== null) {
    return whenFail;
  }
  if (change.to === undefined) {
    return {
      ...EMPTY_DRAFT,
      unchanged: [{ index, kind: "window", id: win.id }],
    };
  }

  const allTabs = win.items.flatMap((item) =>
    item.kind === "group" ? item.tabs : [item],
  );
  const kept = force ? [] : allTabs.filter((t) => t.form === "unsubmitted");
  const closing = allTabs.filter((t) => !kept.includes(t));
  if (kept.length > 0 && policy === "abort") {
    return singleMismatch(
      index,
      change,
      policy,
      "unsubmitted-form",
      `${kept.length} tab(s) in window ${win.id} hold unsubmitted forms`,
      kept.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        action: "skipped",
        reason: "unsubmitted form",
      })),
    );
  }
  if (closing.length === 0) {
    return singleMismatch(
      index,
      change,
      policy,
      "unsubmitted-form",
      `all tabs in window ${win.id} hold unsubmitted forms`,
      kept.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        action: "skipped",
        reason: "unsubmitted form",
      })),
    );
  }
  return {
    ...EMPTY_DRAFT,
    mainSteps: [
      {
        kind: "close-tabs",
        changeIndex: index,
        tabIds: closing.map((t) => t.id),
      },
    ],
    applied: [
      {
        index,
        kind: "window",
        id: win.id,
        detail: `closed ${closing.length} tab(s)${kept.length > 0 ? `, kept ${kept.length} with unsubmitted forms` : ""}`,
      },
    ],
    affectedTabs: [
      ...closing.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        action: "closed" as const,
        transitions: [`${tab.url} → closed`],
      })),
      ...kept.map((tab) => ({
        id: tab.id,
        title: tab.title,
        url: tab.url,
        action: "skipped" as const,
        reason: "unsubmitted form",
      })),
    ],
  };
};

/**
 * Purely compiles `request` against observed `state`.
 * Evaluates all `require` rules, per-change `when` rules, Chrome constraints,
 * and unsubmitted-form checks before producing any steps; orders all
 * `discard-tab` steps strictly last.
 */
export const compileApply = (
  state: BrowserState,
  request: ApplyRequest,
  fileAccessAllowed: boolean,
): CompiledApply => {
  if (applyNeedsFileAccess(request) && !fileAccessAllowed) {
    return {
      kind: "aborted",
      failure: failure(
        "invalid-request",
        'request contains a file:// URL, and the extension\'s "Allow access to file URLs" setting is off',
      ),
      affectedTabs: [],
    };
  }

  const requireMismatches: readonly PreconditionMismatch[] = (
    request.require ?? []
  ).flatMap((rule, ruleIndex): readonly PreconditionMismatch[] =>
    evalBoolean(rule, {
      now: state.capturedAt,
      windows: state.windows,
      byId: state.byId,
    })
      ? []
      : [
          {
            scope: "require",
            index: ruleIndex,
            reason: "precondition-failed",
            message: `require rule #${ruleIndex} evaluated to false`,
            failedRuleIndex: ruleIndex,
          },
        ],
  );

  const batchMode: ApplyMode = request.mode ?? "patch";
  const batchPolicy: MismatchPolicy = request.onMismatch ?? "skip";

  const combined = request.changes.reduce<ChangeDraft>((acc, change, index) => {
    const mode = change.mode ?? batchMode;
    const policy = change.onMismatch ?? batchPolicy;
    const draft =
      change.kind === "tab"
        ? compileTabChange(state, index, change, mode, policy)
        : change.kind === "group"
          ? compileGroupChange(state, index, change, mode, policy)
          : compileWindowChange(state, index, change, policy);
    return mergeDrafts(acc, draft);
  }, EMPTY_DRAFT);

  const abortMismatches: readonly PreconditionMismatch[] = [
    ...requireMismatches,
    ...combined.mismatches
      .filter((entry) => entry.policy === "abort")
      .map((entry) => entry.mismatch),
  ];

  if (abortMismatches.length > 0) {
    return {
      kind: "aborted",
      failure: failure(
        "precondition-failed",
        `${abortMismatches.length} precondition${abortMismatches.length === 1 ? "" : "s"} failed; aborted with zero mutations`,
        abortMismatches,
      ),
      affectedTabs: combined.affectedTabs,
    };
  }

  const skipped: readonly SkippedOutcome[] = combined.mismatches.map(
    (entry) => entry.skipped,
  );

  if (request.dryRun === true) {
    return {
      kind: "dry-run",
      response: {
        protocol: PROTOCOL_VERSION,
        ok: true,
        command: "apply",
        dryRun: true,
        applied: combined.applied,
        unchanged: combined.unchanged,
        skipped,
        failed: [],
        loading: 0,
      },
      affectedTabs: combined.affectedTabs,
    };
  }

  const loadSteps: readonly Step[] =
    request.waitForLoad === true && combined.openedForLoad.length > 0
      ? [
          {
            kind: "wait-for-load",
            tabs: combined.openedForLoad,
            timeoutMs: LOAD_TIMEOUT_MS,
          },
        ]
      : [];

  return {
    kind: "execute",
    steps: [...combined.mainSteps, ...loadSteps, ...combined.discardSteps],
    plannedApplied: combined.applied,
    unchanged: combined.unchanged,
    skipped,
    affectedTabs: combined.affectedTabs,
  };
};
