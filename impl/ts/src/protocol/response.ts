// Protocol `2` response schemas built with Valibot.

import * as v from "valibot";

import {
  countSchema,
  describe,
  fail,
  finiteNumberSchema,
  groupIdSchema,
  isJsonObject,
  mapError,
  own,
  parseWith,
  symbolicRefSchema,
  tabIdSchema,
  windowIdSchema,
} from "./check.ts";
import {
  COLORS,
  COMMANDS,
  ERROR_CODES,
  type ErrorCode,
  PROTOCOL_VERSION,
} from "./constants.ts";
import {
  FORM_STATES,
  NODE_KINDS,
  SKIP_REASONS,
  TAB_STATUSES,
} from "./schema.ts";
import type {
  ApplySuccess,
  Failure,
  PreconditionMismatch,
  QuerySuccess,
  Response,
  Result,
} from "./types.ts";

/** The failure response with this code, message, and optional precondition mismatches. */
export const failure = (
  code: ErrorCode,
  message: string,
  mismatches?: readonly PreconditionMismatch[],
): Failure => ({
  protocol: PROTOCOL_VERSION,
  ok: false,
  error: {
    code,
    message,
    ...(mismatches === undefined ? {} : { mismatches }),
  },
});

const protocolSchema = v.literal(PROTOCOL_VERSION);

const browserInfoSchema = v.strictObject({
  name: v.string(),
  version: v.string(),
});

const projectedTabSchema = v.strictObject({
  kind: v.exactOptional(v.literal("tab")),
  id: v.exactOptional(tabIdSchema),
  windowId: v.exactOptional(windowIdSchema),
  groupId: v.exactOptional(v.nullable(groupIdSchema)),
  index: v.exactOptional(countSchema),
  url: v.exactOptional(v.string()),
  pendingUrl: v.exactOptional(v.nullable(v.string())),
  title: v.exactOptional(v.string()),
  active: v.exactOptional(v.boolean()),
  pinned: v.exactOptional(v.boolean()),
  discarded: v.exactOptional(v.boolean()),
  frozen: v.exactOptional(v.boolean()),
  autoDiscardable: v.exactOptional(v.boolean()),
  audible: v.exactOptional(v.boolean()),
  muted: v.exactOptional(v.boolean()),
  status: v.exactOptional(v.picklist(TAB_STATUSES)),
  lastAccessed: v.exactOptional(v.nullable(finiteNumberSchema)),
  form: v.exactOptional(v.picklist(FORM_STATES)),
});

const projectedGroupSchema = v.strictObject({
  kind: v.exactOptional(v.literal("group")),
  id: v.exactOptional(groupIdSchema),
  windowId: v.exactOptional(windowIdSchema),
  title: v.exactOptional(v.string()),
  color: v.exactOptional(v.picklist(COLORS)),
  collapsed: v.exactOptional(v.boolean()),
  tabCount: v.exactOptional(countSchema),
  tabs: v.exactOptional(v.array(projectedTabSchema)),
});

const projectedItemSchema = v.union([projectedGroupSchema, projectedTabSchema]);

const projectedWindowSchema = v.strictObject({
  kind: v.exactOptional(v.literal("window")),
  id: v.exactOptional(windowIdSchema),
  focused: v.exactOptional(v.boolean()),
  activeTabId: v.exactOptional(v.nullable(tabIdSchema)),
  groupCount: v.exactOptional(countSchema),
  tabCount: v.exactOptional(countSchema),
  items: v.exactOptional(v.array(projectedItemSchema)),
});

const appliedOutcomeSchema = v.strictObject({
  index: countSchema,
  kind: v.picklist(NODE_KINDS),
  id: v.exactOptional(countSchema),
  ref: v.exactOptional(symbolicRefSchema),
  newId: v.exactOptional(countSchema),
  detail: v.exactOptional(v.string()),
});

const unchangedOutcomeSchema = v.strictObject({
  index: countSchema,
  kind: v.picklist(NODE_KINDS),
  id: v.exactOptional(countSchema),
  ref: v.exactOptional(symbolicRefSchema),
});

const skippedOutcomeSchema = v.strictObject({
  index: countSchema,
  kind: v.picklist(NODE_KINDS),
  reason: v.picklist(SKIP_REASONS),
  message: v.string(),
  id: v.exactOptional(countSchema),
  ref: v.exactOptional(symbolicRefSchema),
  failedRuleIndex: v.exactOptional(countSchema),
});

const failedOutcomeSchema = v.strictObject({
  index: countSchema,
  kind: v.picklist(NODE_KINDS),
  code: v.picklist(ERROR_CODES),
  message: v.string(),
  id: v.exactOptional(countSchema),
  ref: v.exactOptional(symbolicRefSchema),
});

const mismatchSchema = v.strictObject({
  scope: v.picklist(["require", "change"] as const),
  index: countSchema,
  reason: v.picklist(SKIP_REASONS),
  message: v.string(),
  kind: v.exactOptional(v.picklist(NODE_KINDS)),
  id: v.exactOptional(countSchema),
  failedRuleIndex: v.exactOptional(countSchema),
});

const failureSchema = v.strictObject({
  protocol: protocolSchema,
  ok: v.literal(false),
  error: v.strictObject({
    code: v.picklist(ERROR_CODES),
    message: v.string(),
    mismatches: v.exactOptional(v.array(mismatchSchema)),
  }),
});

const querySuccessSchema = v.strictObject({
  protocol: protocolSchema,
  ok: v.literal(true),
  command: v.literal("query"),
  capturedAt: finiteNumberSchema,
  extension: v.string(),
  browser: browserInfoSchema,
  windows: v.exactOptional(v.array(projectedWindowSchema)),
});

const applySuccessSchema = v.strictObject({
  protocol: protocolSchema,
  ok: v.literal(true),
  command: v.literal("apply"),
  dryRun: v.boolean(),
  applied: v.array(appliedOutcomeSchema),
  unchanged: v.array(unchangedOutcomeSchema),
  skipped: v.array(skippedOutcomeSchema),
  failed: v.array(failedOutcomeSchema),
  loading: countSchema,
});

const commandSchema = v.picklist(COMMANDS);

const malformed = (message: string): Failure =>
  failure("internal", `malformed response: ${message}`);

/**
 * Validates a decoded response, as the command reads it. A response of
 * another protocol is `unsupported-protocol`; any other fault is
 * `internal`, since the tool's own parts sent it.
 */
export const validateResponse = (value: unknown): Result<Response> => {
  if (!isJsonObject(value)) {
    return fail(malformed("a response must be one JSON object"));
  }
  if (own(value, "protocol") !== PROTOCOL_VERSION) {
    return fail(
      failure(
        "unsupported-protocol",
        `the response's protocol is ${describe(own(value, "protocol"))}; this client speaks protocol ${PROTOCOL_VERSION}`,
      ),
    );
  }
  const ok = own(value, "ok");
  if (typeof ok !== "boolean") {
    return fail(malformed('field "ok" must be true or false'));
  }
  if (!ok) {
    return mapError(parseWith<Failure>(failureSchema, value), malformed);
  }
  const cmd = parseWith(commandSchema, own(value, "command"));
  if (!cmd.ok) {
    return fail(
      malformed(`field "command" must be one of ${COMMANDS.join(", ")}`),
    );
  }
  return cmd.value === "query"
    ? mapError(parseWith<QuerySuccess>(querySuccessSchema, value), malformed)
    : mapError(parseWith<ApplySuccess>(applySuccessSchema, value), malformed);
};
