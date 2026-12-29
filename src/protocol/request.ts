// Protocol `2` request schemas built with Valibot, plus domain semantic
// checks for `apply` create/update rules and symbolic reference scoping.

import * as v from "valibot";

import {
  boundedTextSchema,
  cleanStringSchema,
  countSchema,
  describe,
  fail,
  fieldProjectionSchema,
  groupIdSchema,
  isJsonObject,
  mapError,
  own,
  parseWith,
  quote,
  ruleListSchema,
  succeed,
  symbolicRefSchema,
  tabIdSchema,
  urlSchema,
  windowIdSchema,
} from "./check.ts";
import { COLORS, COMMANDS, PROTOCOL_VERSION } from "./constants.ts";
import { failure } from "./response.ts";
import {
  APPLY_MODES,
  DEPTHS,
  GROUP_FIELDS,
  META_CALLER_MAX_LENGTH,
  META_REASON_MAX_LENGTH,
  MISMATCH_POLICIES,
  type NodeKind,
  type SymbolicRef,
  TAB_FIELDS,
  WINDOW_FIELDS,
} from "./schema.ts";
import type {
  ApplyChange,
  ApplyRequest,
  QueryRequest,
  RefTarget,
  Request,
  Result,
} from "./types.ts";

const protocolSchema = v.literal(PROTOCOL_VERSION);

const requestMetaSchema = v.strictObject({
  caller: v.exactOptional(boundedTextSchema(META_CALLER_MAX_LENGTH)),
  reason: v.exactOptional(boundedTextSchema(META_REASON_MAX_LENGTH)),
});

const queryFieldsSchema = v.strictObject({
  window: v.exactOptional(fieldProjectionSchema(WINDOW_FIELDS)),
  group: v.exactOptional(fieldProjectionSchema(GROUP_FIELDS)),
  tab: v.exactOptional(fieldProjectionSchema(TAB_FIELDS)),
});

const queryWhereSchema = v.strictObject({
  window: v.exactOptional(ruleListSchema),
  group: v.exactOptional(ruleListSchema),
  tab: v.exactOptional(ruleListSchema),
});

const queryRequestSchema = v.strictObject({
  protocol: protocolSchema,
  command: v.literal("query"),
  meta: v.exactOptional(requestMetaSchema),
  depth: v.exactOptional(v.picklist(DEPTHS)),
  fields: v.exactOptional(queryFieldsSchema),
  where: v.exactOptional(queryWhereSchema),
  pruneEmpty: v.exactOptional(v.boolean()),
});

const discardedTrueSchema = v.literal(
  true,
  "must be true; Chrome reloads discarded tabs only when activated",
);

const refTargetSchema = v.strictObject({ ref: symbolicRefSchema });
const windowTargetSchema = v.union([refTargetSchema, windowIdSchema]);
const groupTargetSchema = v.union([refTargetSchema, groupIdSchema]);

const tabSpecSchema = v.strictObject({
  url: urlSchema,
  pinned: v.exactOptional(v.boolean()),
  discarded: v.exactOptional(discardedTrueSchema),
  autoDiscardable: v.exactOptional(v.boolean()),
  muted: v.exactOptional(v.boolean()),
});

const tabToSchema = v.strictObject({
  url: v.exactOptional(urlSchema),
  windowId: v.exactOptional(windowTargetSchema),
  groupId: v.exactOptional(v.nullable(groupTargetSchema)),
  index: v.exactOptional(countSchema),
  pinned: v.exactOptional(v.boolean()),
  discarded: v.exactOptional(discardedTrueSchema),
  autoDiscardable: v.exactOptional(v.boolean()),
  muted: v.exactOptional(v.boolean()),
});

const groupToSchema = v.strictObject({
  windowId: v.exactOptional(windowTargetSchema),
  createWindow: v.exactOptional(v.boolean()),
  title: v.exactOptional(v.nullable(cleanStringSchema)),
  color: v.exactOptional(v.picklist(COLORS)),
  collapsed: v.exactOptional(v.boolean()),
  tabs: v.exactOptional(v.array(tabSpecSchema)),
});

const windowToSchema = v.strictObject({
  url: v.exactOptional(urlSchema),
  tabs: v.exactOptional(v.array(tabSpecSchema)),
});

const commonChangeEntries = {
  ref: v.exactOptional(symbolicRefSchema),
  when: v.exactOptional(ruleListSchema),
  mode: v.exactOptional(v.picklist(APPLY_MODES)),
  onMismatch: v.exactOptional(v.picklist(MISMATCH_POLICIES)),
  force: v.exactOptional(v.boolean()),
};

const applyChangeSchema = v.variant("kind", [
  v.strictObject({
    kind: v.literal("window"),
    id: v.exactOptional(windowIdSchema),
    to: v.exactOptional(v.nullable(windowToSchema)),
    ...commonChangeEntries,
  }),
  v.strictObject({
    kind: v.literal("group"),
    id: v.exactOptional(groupIdSchema),
    to: v.exactOptional(v.nullable(groupToSchema)),
    ...commonChangeEntries,
  }),
  v.strictObject({
    kind: v.literal("tab"),
    id: v.exactOptional(tabIdSchema),
    to: v.exactOptional(v.nullable(tabToSchema)),
    ...commonChangeEntries,
  }),
]);

const applyRequestSchema = v.strictObject({
  protocol: protocolSchema,
  command: v.literal("apply"),
  changes: v.array(applyChangeSchema),
  meta: v.exactOptional(requestMetaSchema),
  mode: v.exactOptional(v.picklist(APPLY_MODES)),
  onMismatch: v.exactOptional(v.picklist(MISMATCH_POLICIES)),
  dryRun: v.exactOptional(v.boolean()),
  waitForLoad: v.exactOptional(v.boolean()),
  require: v.exactOptional(ruleListSchema),
});

const validateChangeSemantics = (
  change: ApplyChange,
  path: string,
): string | null => {
  if (change.id !== undefined) {
    if (change.ref !== undefined) {
      return `field ${quote(`${path}.ref`)} is only valid when creating a node without "id"`;
    }
    if (change.to === undefined && change.when === undefined) {
      return `field ${quote(path)} must specify "to" or "when" when "id" is given`;
    }
    if (
      change.kind === "window" &&
      change.to !== undefined &&
      change.to !== null
    ) {
      return `field ${quote(`${path}.to`)} for an existing window may only be null (close) or omitted (assertion)`;
    }
    return null;
  }
  if (change.to === undefined || change.to === null) {
    return `field ${quote(`${path}.to`)} must be an object when creating a node without "id"`;
  }
  if (change.kind === "tab" && change.to.url === undefined) {
    return `missing field ${quote(`${path}.to.url`)} when creating a tab`;
  }
  if (
    change.kind === "group" &&
    (change.to.tabs === undefined || change.to.tabs.length === 0)
  ) {
    return `field ${quote(`${path}.to.tabs`)} must contain at least one tab when creating a group`;
  }
  if (change.kind === "window") {
    const hasUrl = change.to.url !== undefined;
    const hasTabs = change.to.tabs !== undefined;
    if (hasUrl && hasTabs) {
      return `field ${quote(`${path}.to`)} cannot specify both "url" and "tabs"`;
    }
    if (!hasUrl && (!hasTabs || change.to.tabs.length === 0)) {
      return `field ${quote(`${path}.to`)} must specify "url" or a non-empty "tabs" array when creating a window`;
    }
  }
  return null;
};

const isRefTarget = (value: unknown): value is RefTarget =>
  isJsonObject(value) && typeof own(value, "ref") === "string";

const checkRefTarget = (
  target: unknown,
  expectedKind: NodeKind,
  defined: ReadonlyMap<SymbolicRef, NodeKind>,
  path: string,
): string | null => {
  if (!isRefTarget(target)) {
    return null;
  }
  const owner = defined.get(target.ref);
  if (owner === undefined) {
    return `field ${quote(path)} references undefined symbolic ref ${quote(target.ref)} (refs must be created by an earlier change)`;
  }
  if (owner !== expectedKind) {
    return `field ${quote(path)} references ${quote(target.ref)} of kind ${quote(owner)}, expected ${quote(expectedKind)}`;
  }
  return null;
};

const validateApplyDomain = (
  changes: readonly ApplyChange[],
): string | null => {
  const step = (
    index: number,
    defined: ReadonlyMap<SymbolicRef, NodeKind>,
  ): string | null => {
    const change = changes[index];
    if (change === undefined) {
      return null;
    }
    const base = `changes[${index}]`;
    const semanticErr = validateChangeSemantics(change, base);
    if (semanticErr !== null) {
      return semanticErr;
    }
    if (change.to !== undefined && change.to !== null) {
      if (change.kind === "group" || change.kind === "tab") {
        const winErr = checkRefTarget(
          change.to.windowId,
          "window",
          defined,
          `${base}.to.windowId`,
        );
        if (winErr !== null) {
          return winErr;
        }
      }
      if (change.kind === "tab") {
        const grpErr = checkRefTarget(
          change.to.groupId,
          "group",
          defined,
          `${base}.to.groupId`,
        );
        if (grpErr !== null) {
          return grpErr;
        }
      }
    }
    if (change.ref !== undefined) {
      if (defined.has(change.ref)) {
        return `field ${quote(`${base}.ref`)} duplicates symbolic ref ${quote(change.ref)}`;
      }
      return step(index + 1, new Map([...defined, [change.ref, change.kind]]));
    }
    return step(index + 1, defined);
  };
  return step(0, new Map());
};

const commandSchema = v.picklist(COMMANDS);

/**
 * Validates a decoded request. `protocol` is checked before anything else
 * so a client of another protocol always receives `unsupported-protocol`;
 * every other fault returns `invalid-request`.
 */
export const validateRequest = (value: unknown): Result<Request> => {
  if (!isJsonObject(value)) {
    return fail(failure("invalid-request", "request must be one JSON object"));
  }
  if (!Object.hasOwn(value, "protocol")) {
    return fail(
      failure(
        "unsupported-protocol",
        `missing field "protocol"; this host speaks protocol ${PROTOCOL_VERSION}`,
      ),
    );
  }
  if (own(value, "protocol") !== PROTOCOL_VERSION) {
    return fail(
      failure(
        "unsupported-protocol",
        `the request's protocol is ${describe(own(value, "protocol"))}; this host speaks protocol ${PROTOCOL_VERSION}`,
      ),
    );
  }
  if (!Object.hasOwn(value, "command")) {
    return fail(failure("invalid-request", 'missing field "command"'));
  }
  const cmd = parseWith(commandSchema, own(value, "command"));
  if (!cmd.ok) {
    return fail(
      failure(
        "invalid-request",
        `field "command" must be one of ${COMMANDS.join(", ")}`,
      ),
    );
  }
  if (cmd.value === "query") {
    return mapError(
      parseWith<QueryRequest>(queryRequestSchema, value),
      (message) => failure("invalid-request", message),
    );
  }
  const parsed = parseWith<ApplyRequest>(applyRequestSchema, value);
  if (!parsed.ok) {
    return fail(failure("invalid-request", parsed.error));
  }
  const domainErr = validateApplyDomain(parsed.value.changes);
  return domainErr === null
    ? succeed(parsed.value)
    : fail(failure("invalid-request", domainErr));
};
