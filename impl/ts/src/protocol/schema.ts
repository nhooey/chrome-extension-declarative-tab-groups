// Single-owner vocabularies, field registries, mutable/clearable tables,
// and branded identifier constructors derived from `spec/protocol-schema.json`.

import protocolSpec from "../../../../spec/protocol-schema.json" with { type: "json" };
import { asNonEmpty, type Color } from "./constants.ts";
import type { Result } from "./types.ts";

declare const windowIdBrand: unique symbol;
declare const groupIdBrand: unique symbol;
declare const tabIdBrand: unique symbol;
declare const symbolicRefBrand: unique symbol;

/** A Chrome normal window ID, conferred solely via `toWindowId`. */
export type WindowId = number & { readonly [windowIdBrand]: "WindowId" };
/** A Chrome tab group ID, conferred solely via `toGroupId`. */
export type GroupId = number & { readonly [groupIdBrand]: "GroupId" };
/** A Chrome tab ID, conferred solely via `toTabId`. */
export type TabId = number & { readonly [tabIdBrand]: "TabId" };
/** A symbolic reference (`$name`) tying a created node to later changes in one `apply`. */
export type SymbolicRef = string & {
  readonly [symbolicRefBrand]: "SymbolicRef";
};

export type Depth = "meta" | "windows" | "groups" | "tabs";
export const DEPTHS = asNonEmpty<Depth>(protocolSpec.depths);

export type ApplyMode = "patch" | "replace";
export const APPLY_MODES = asNonEmpty<ApplyMode>(protocolSpec.applyModes);

export type MismatchPolicy = "abort" | "skip";
export const MISMATCH_POLICIES = asNonEmpty<MismatchPolicy>(
  protocolSpec.mismatchPolicies,
);

export type NodeKind = "window" | "group" | "tab";
export const NODE_KINDS = asNonEmpty<NodeKind>(protocolSpec.nodeKinds);

export type FormState = "clean" | "unsubmitted" | "unchecked";
export const FORM_STATES = asNonEmpty<FormState>(protocolSpec.formStates);

export type TabStatus = "loading" | "complete" | "unloaded";
export const TAB_STATUSES = asNonEmpty<TabStatus>(protocolSpec.tabStatuses);

export type SkipReason =
  | "gone"
  | "active"
  | "already-discarded"
  | "unsubmitted-form"
  | "precondition-failed"
  | "no-window"
  | "busy";
export const SKIP_REASONS = asNonEmpty<SkipReason>(protocolSpec.skipReasons);

export type WindowField =
  | "kind"
  | "id"
  | "focused"
  | "activeTabId"
  | "groupCount"
  | "tabCount"
  | "items";
export const WINDOW_FIELDS = asNonEmpty<WindowField>(
  protocolSpec.fields.window,
);

export type GroupField =
  | "kind"
  | "id"
  | "windowId"
  | "title"
  | "color"
  | "collapsed"
  | "tabCount"
  | "tabs";
export const GROUP_FIELDS = asNonEmpty<GroupField>(protocolSpec.fields.group);

export type TabField =
  | "kind"
  | "id"
  | "windowId"
  | "groupId"
  | "index"
  | "url"
  | "pendingUrl"
  | "title"
  | "active"
  | "pinned"
  | "discarded"
  | "frozen"
  | "autoDiscardable"
  | "audible"
  | "muted"
  | "status"
  | "lastAccessed"
  | "form";
export const TAB_FIELDS = asNonEmpty<TabField>(protocolSpec.fields.tab);

export type MutableGroupField = "title" | "color" | "collapsed" | "tabs";
export const MUTABLE_GROUP_FIELDS = asNonEmpty<MutableGroupField>(
  protocolSpec.mutableFields.group,
);

export type MutableTabField =
  | "url"
  | "windowId"
  | "groupId"
  | "index"
  | "pinned"
  | "discarded"
  | "autoDiscardable"
  | "muted";
export const MUTABLE_TAB_FIELDS = asNonEmpty<MutableTabField>(
  protocolSpec.mutableFields.tab,
);

export const CLEARABLE_GROUP_DEFAULTS: {
  readonly title: string;
  readonly color: Color;
  readonly collapsed: boolean;
  readonly tabs: readonly [];
} = {
  title: protocolSpec.clearableDefaults.group.title,
  color: protocolSpec.clearableDefaults.group.color as Color,
  collapsed: protocolSpec.clearableDefaults.group.collapsed,
  tabs: [] as const,
};

export const CLEARABLE_TAB_DEFAULTS = protocolSpec.clearableDefaults.tab as {
  readonly groupId: null;
  readonly pinned: false;
  readonly autoDiscardable: true;
  readonly muted: false;
};

export const META_CALLER_MAX_LENGTH: number =
  protocolSpec.limits.metaCallerMaxLength;
export const META_REASON_MAX_LENGTH: number =
  protocolSpec.limits.metaReasonMaxLength;
export const SYMBOLIC_REF_MAX_LENGTH: number =
  protocolSpec.limits.symbolicRefMaxLength;

const SYMBOLIC_REF_PATTERN = new RegExp(protocolSpec.symbolicRefPattern);

const isNonNegativeInt = (value: unknown): value is number =>
  typeof value === "number" && Number.isSafeInteger(value) && value >= 0;

/** Validates and brands a Chrome window ID. */
export const toWindowId = (
  value: unknown,
  path = "windowId",
): Result<WindowId, string> =>
  isNonNegativeInt(value)
    ? { ok: true, value: value as WindowId }
    : {
        ok: false,
        error: `field ${JSON.stringify(path)} must be a whole number of 0 or more`,
      };

/** Validates and brands a Chrome tab group ID. */
export const toGroupId = (
  value: unknown,
  path = "groupId",
): Result<GroupId, string> =>
  isNonNegativeInt(value)
    ? { ok: true, value: value as GroupId }
    : {
        ok: false,
        error: `field ${JSON.stringify(path)} must be a whole number of 0 or more`,
      };

/** Validates and brands a Chrome tab ID. */
export const toTabId = (
  value: unknown,
  path = "tabId",
): Result<TabId, string> =>
  isNonNegativeInt(value)
    ? { ok: true, value: value as TabId }
    : {
        ok: false,
        error: `field ${JSON.stringify(path)} must be a whole number of 0 or more`,
      };

/** Validates and brands a symbolic reference (`$name`, 2–64 ASCII characters). */
export const toSymbolicRef = (
  value: unknown,
  path = "ref",
): Result<SymbolicRef, string> =>
  typeof value === "string" && SYMBOLIC_REF_PATTERN.test(value)
    ? { ok: true, value: value as SymbolicRef }
    : {
        ok: false,
        error: `field ${JSON.stringify(path)} must begin with "$" followed by 1 to 63 ASCII letters, digits, "-" or "_"`,
      };
