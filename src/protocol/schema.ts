// Single-owner vocabularies, field registries, mutable/clearable tables,
// and branded identifier constructors shared across protocol `2`.

import type { Color } from "./constants.ts";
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

export const DEPTHS = ["meta", "windows", "groups", "tabs"] as const;
export type Depth = (typeof DEPTHS)[number];

export const APPLY_MODES = ["patch", "replace"] as const;
export type ApplyMode = (typeof APPLY_MODES)[number];

export const MISMATCH_POLICIES = ["abort", "skip"] as const;
export type MismatchPolicy = (typeof MISMATCH_POLICIES)[number];

export const NODE_KINDS = ["window", "group", "tab"] as const;
export type NodeKind = (typeof NODE_KINDS)[number];

export const FORM_STATES = ["clean", "unsubmitted", "unchecked"] as const;
export type FormState = (typeof FORM_STATES)[number];

export const TAB_STATUSES = ["loading", "complete", "unloaded"] as const;
export type TabStatus = (typeof TAB_STATUSES)[number];

export const SKIP_REASONS = [
  "gone",
  "active",
  "already-discarded",
  "unsubmitted-form",
  "precondition-failed",
  "no-window",
  "busy",
] as const;
export type SkipReason = (typeof SKIP_REASONS)[number];

export const WINDOW_FIELDS = [
  "kind",
  "id",
  "focused",
  "activeTabId",
  "groupCount",
  "tabCount",
  "items",
] as const;
export type WindowField = (typeof WINDOW_FIELDS)[number];

export const GROUP_FIELDS = [
  "kind",
  "id",
  "windowId",
  "title",
  "color",
  "collapsed",
  "tabCount",
  "tabs",
] as const;
export type GroupField = (typeof GROUP_FIELDS)[number];

export const TAB_FIELDS = [
  "kind",
  "id",
  "windowId",
  "groupId",
  "index",
  "url",
  "pendingUrl",
  "title",
  "active",
  "pinned",
  "discarded",
  "frozen",
  "autoDiscardable",
  "audible",
  "muted",
  "status",
  "lastAccessed",
  "form",
] as const;
export type TabField = (typeof TAB_FIELDS)[number];

export const MUTABLE_GROUP_FIELDS = [
  "title",
  "color",
  "collapsed",
  "tabs",
] as const;
export type MutableGroupField = (typeof MUTABLE_GROUP_FIELDS)[number];

export const MUTABLE_TAB_FIELDS = [
  "url",
  "windowId",
  "groupId",
  "index",
  "pinned",
  "discarded",
  "autoDiscardable",
  "muted",
] as const;
export type MutableTabField = (typeof MUTABLE_TAB_FIELDS)[number];

export const CLEARABLE_GROUP_DEFAULTS: {
  readonly title: string;
  readonly color: Color;
  readonly collapsed: boolean;
  readonly tabs: readonly [];
} = {
  title: "",
  color: "grey",
  collapsed: false,
  tabs: [],
};

export const CLEARABLE_TAB_DEFAULTS = {
  groupId: null,
  pinned: false,
  autoDiscardable: true,
  muted: false,
} as const;

export const META_CALLER_MAX_LENGTH = 64;
export const META_REASON_MAX_LENGTH = 256;
export const SYMBOLIC_REF_MAX_LENGTH = 64;

const SYMBOLIC_REF_PATTERN = /^\$[A-Za-z0-9_-]{1,63}$/;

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
