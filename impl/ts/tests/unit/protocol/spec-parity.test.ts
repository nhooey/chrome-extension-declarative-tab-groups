// Runtime protocol constants and literal union types match
// `spec/protocol-schema.json` exactly.

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

import {
  type Color,
  COLORS,
  type Command,
  COMMANDS,
  type ErrorCode,
  ERROR_CODES,
  MAX_REQUEST_LINE_BYTES,
  PROTOCOL_VERSION,
  type Refusal,
  REFUSALS,
  URL_PREFIXES,
  type UrlPrefix,
} from "../../../src/protocol/constants.ts";
import {
  APPLY_MODES,
  type ApplyMode,
  CLEARABLE_GROUP_DEFAULTS,
  CLEARABLE_TAB_DEFAULTS,
  type Depth,
  DEPTHS,
  FORM_STATES,
  type FormState,
  GROUP_FIELDS,
  type GroupField,
  META_CALLER_MAX_LENGTH,
  META_REASON_MAX_LENGTH,
  MISMATCH_POLICIES,
  type MismatchPolicy,
  MUTABLE_GROUP_FIELDS,
  MUTABLE_TAB_FIELDS,
  type MutableGroupField,
  type MutableTabField,
  NODE_KINDS,
  type NodeKind,
  SKIP_REASONS,
  type SkipReason,
  SYMBOLIC_REF_MAX_LENGTH,
  TAB_FIELDS,
  TAB_STATUSES,
  type TabField,
  type TabStatus,
  WINDOW_FIELDS,
  type WindowField,
} from "../../../src/protocol/schema.ts";

const spec = JSON.parse(
  readFileSync(
    new URL("../../../../../spec/protocol-schema.json", import.meta.url),
    "utf8",
  ),
) as {
  readonly protocolVersion: number;
  readonly maxRequestLineBytes: number;
  readonly commands: readonly string[];
  readonly errorCodes: readonly string[];
  readonly colors: readonly string[];
  readonly urlPrefixes: readonly string[];
  readonly refusals: readonly string[];
  readonly depths: readonly string[];
  readonly applyModes: readonly string[];
  readonly mismatchPolicies: readonly string[];
  readonly nodeKinds: readonly string[];
  readonly formStates: readonly string[];
  readonly tabStatuses: readonly string[];
  readonly skipReasons: readonly string[];
  readonly fields: {
    readonly window: readonly string[];
    readonly group: readonly string[];
    readonly tab: readonly string[];
  };
  readonly mutableFields: {
    readonly group: readonly string[];
    readonly tab: readonly string[];
  };
  readonly clearableDefaults: {
    readonly group: Readonly<Record<string, unknown>>;
    readonly tab: Readonly<Record<string, unknown>>;
  };
  readonly limits: {
    readonly metaCallerMaxLength: number;
    readonly metaReasonMaxLength: number;
    readonly symbolicRefMaxLength: number;
  };
};

// Compile-time exhaustive key maps ensure no union member is added or removed
// without updating `spec/protocol-schema.json`.
const EXHAUSTIVE = {
  commands: { query: true, apply: true } satisfies Record<Command, true>,
  errorCodes: {
    "invalid-request": true,
    "unsupported-protocol": true,
    "precondition-failed": true,
    "ambiguous-browser": true,
    busy: true,
    "not-connected": true,
    "unsupported-browser": true,
    internal: true,
  } satisfies Record<ErrorCode, true>,
  colors: {
    grey: true,
    blue: true,
    red: true,
    yellow: true,
    green: true,
    pink: true,
    purple: true,
    cyan: true,
    orange: true,
  } satisfies Record<Color, true>,
  urlPrefixes: {
    "http://": true,
    "https://": true,
    "file://": true,
  } satisfies Record<UrlPrefix, true>,
  refusals: {
    "unsupported-browser": true,
    "socket-in-use": true,
  } satisfies Record<Refusal, true>,
  depths: {
    meta: true,
    windows: true,
    groups: true,
    tabs: true,
  } satisfies Record<Depth, true>,
  applyModes: {
    patch: true,
    replace: true,
  } satisfies Record<ApplyMode, true>,
  mismatchPolicies: {
    abort: true,
    skip: true,
  } satisfies Record<MismatchPolicy, true>,
  nodeKinds: {
    window: true,
    group: true,
    tab: true,
  } satisfies Record<NodeKind, true>,
  formStates: {
    clean: true,
    unsubmitted: true,
    unchecked: true,
  } satisfies Record<FormState, true>,
  tabStatuses: {
    loading: true,
    complete: true,
    unloaded: true,
  } satisfies Record<TabStatus, true>,
  skipReasons: {
    gone: true,
    active: true,
    "already-discarded": true,
    "unsubmitted-form": true,
    "precondition-failed": true,
    "no-window": true,
    busy: true,
  } satisfies Record<SkipReason, true>,
  windowFields: {
    kind: true,
    id: true,
    focused: true,
    activeTabId: true,
    groupCount: true,
    tabCount: true,
    items: true,
  } satisfies Record<WindowField, true>,
  groupFields: {
    kind: true,
    id: true,
    windowId: true,
    title: true,
    color: true,
    collapsed: true,
    tabCount: true,
    tabs: true,
  } satisfies Record<GroupField, true>,
  tabFields: {
    kind: true,
    id: true,
    windowId: true,
    groupId: true,
    index: true,
    url: true,
    pendingUrl: true,
    title: true,
    active: true,
    pinned: true,
    discarded: true,
    frozen: true,
    autoDiscardable: true,
    audible: true,
    muted: true,
    status: true,
    lastAccessed: true,
    form: true,
  } satisfies Record<TabField, true>,
  mutableGroupFields: {
    title: true,
    color: true,
    collapsed: true,
    tabs: true,
  } satisfies Record<MutableGroupField, true>,
  mutableTabFields: {
    url: true,
    windowId: true,
    groupId: true,
    index: true,
    pinned: true,
    discarded: true,
    autoDiscardable: true,
    muted: true,
  } satisfies Record<MutableTabField, true>,
} as const;

describe("protocol-schema.json parity", () => {
  it("matches every exported protocol constant and default", () => {
    assert.equal(PROTOCOL_VERSION, spec.protocolVersion);
    assert.equal(MAX_REQUEST_LINE_BYTES, spec.maxRequestLineBytes);
    assert.deepEqual(COMMANDS, spec.commands);
    assert.deepEqual(ERROR_CODES, spec.errorCodes);
    assert.deepEqual(COLORS, spec.colors);
    assert.deepEqual(URL_PREFIXES, spec.urlPrefixes);
    assert.deepEqual(REFUSALS, spec.refusals);
    assert.deepEqual(DEPTHS, spec.depths);
    assert.deepEqual(APPLY_MODES, spec.applyModes);
    assert.deepEqual(MISMATCH_POLICIES, spec.mismatchPolicies);
    assert.deepEqual(NODE_KINDS, spec.nodeKinds);
    assert.deepEqual(FORM_STATES, spec.formStates);
    assert.deepEqual(TAB_STATUSES, spec.tabStatuses);
    assert.deepEqual(SKIP_REASONS, spec.skipReasons);
    assert.deepEqual(WINDOW_FIELDS, spec.fields.window);
    assert.deepEqual(GROUP_FIELDS, spec.fields.group);
    assert.deepEqual(TAB_FIELDS, spec.fields.tab);
    assert.deepEqual(MUTABLE_GROUP_FIELDS, spec.mutableFields.group);
    assert.deepEqual(MUTABLE_TAB_FIELDS, spec.mutableFields.tab);
    assert.deepEqual(CLEARABLE_GROUP_DEFAULTS, spec.clearableDefaults.group);
    assert.deepEqual(CLEARABLE_TAB_DEFAULTS, spec.clearableDefaults.tab);
    assert.equal(META_CALLER_MAX_LENGTH, spec.limits.metaCallerMaxLength);
    assert.equal(META_REASON_MAX_LENGTH, spec.limits.metaReasonMaxLength);
    assert.equal(SYMBOLIC_REF_MAX_LENGTH, spec.limits.symbolicRefMaxLength);
  });

  it("matches exhaustive literal union key sets", () => {
    assert.deepEqual(Object.keys(EXHAUSTIVE.commands), spec.commands);
    assert.deepEqual(Object.keys(EXHAUSTIVE.errorCodes), spec.errorCodes);
    assert.deepEqual(Object.keys(EXHAUSTIVE.colors), spec.colors);
    assert.deepEqual(Object.keys(EXHAUSTIVE.urlPrefixes), spec.urlPrefixes);
    assert.deepEqual(Object.keys(EXHAUSTIVE.refusals), spec.refusals);
    assert.deepEqual(Object.keys(EXHAUSTIVE.depths), spec.depths);
    assert.deepEqual(Object.keys(EXHAUSTIVE.applyModes), spec.applyModes);
    assert.deepEqual(
      Object.keys(EXHAUSTIVE.mismatchPolicies),
      spec.mismatchPolicies,
    );
    assert.deepEqual(Object.keys(EXHAUSTIVE.nodeKinds), spec.nodeKinds);
    assert.deepEqual(Object.keys(EXHAUSTIVE.formStates), spec.formStates);
    assert.deepEqual(Object.keys(EXHAUSTIVE.tabStatuses), spec.tabStatuses);
    assert.deepEqual(Object.keys(EXHAUSTIVE.skipReasons), spec.skipReasons);
    assert.deepEqual(Object.keys(EXHAUSTIVE.windowFields), spec.fields.window);
    assert.deepEqual(Object.keys(EXHAUSTIVE.groupFields), spec.fields.group);
    assert.deepEqual(Object.keys(EXHAUSTIVE.tabFields), spec.fields.tab);
    assert.deepEqual(
      Object.keys(EXHAUSTIVE.mutableGroupFields),
      spec.mutableFields.group,
    );
    assert.deepEqual(
      Object.keys(EXHAUSTIVE.mutableTabFields),
      spec.mutableFields.tab,
    );
  });
});
