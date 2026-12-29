// Reusable Valibot schemas and Result adapters for protocol `2` validation.

import * as v from "valibot";

import { URL_PREFIXES } from "./constants.ts";
import { parseRule } from "./json-logic.ts";
import {
  type GroupId,
  type SymbolicRef,
  type TabId,
  toGroupId,
  toSymbolicRef,
  toTabId,
  toWindowId,
  type WindowId,
} from "./schema.ts";
import type { FieldProjection, Result, RuleList } from "./types.ts";

export type JsonObject = { readonly [key: string]: unknown };

export const succeed = <T>(
  value: T,
): { readonly ok: true; readonly value: T } => ({
  ok: true,
  value,
});

export const fail = <E>(
  error: E,
): { readonly ok: false; readonly error: E } => ({
  ok: false,
  error,
});

export const mapError = <T, E, F>(
  result: Result<T, E>,
  f: (error: E) => F,
): Result<T, F> => (result.ok ? result : fail(f(result.error)));

export const isJsonObject = (value: unknown): value is JsonObject =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** The object's own property `key`, never one it inherits. */
export const own = (value: JsonObject, key: string): unknown =>
  Object.hasOwn(value, key) ? value[key] : undefined;

const MAX_QUOTED_LENGTH = 64;

/** A string from a client, quoted for a message and cut to a short length. */
export const quote = (text: string): string =>
  JSON.stringify(
    text.length > MAX_QUOTED_LENGTH
      ? `${text.slice(0, MAX_QUOTED_LENGTH)}…`
      : text,
  );

/** Describes a value concisely for protocol diagnostics without deep serialization. */
export const describe = (value: unknown): string =>
  typeof value === "string"
    ? quote(value)
    : typeof value === "number" || typeof value === "boolean"
      ? String(value)
      : value === null
        ? "null"
        : value === undefined
          ? "missing"
          : Array.isArray(value)
            ? "an array"
            : "an object";

/** A control character: U+0000 to U+001F, or U+007F. */
const CONTROL = /[\u0000-\u001f\u007f]/;

/** A control character or a space: U+0000 to U+0020, or U+007F. */
const CONTROL_OR_SPACE = /[\u0000- \u007f]/;

const asciiLowerCase = (text: string): string =>
  Array.from(text)
    .map((character) =>
      character >= "A" && character <= "Z"
        ? String.fromCharCode(character.charCodeAt(0) + 32)
        : character,
    )
    .join("");

export const countSchema = v.pipe(
  v.number("must be a whole number of 0 or more"),
  v.safeInteger("must be a whole number of 0 or more"),
  v.minValue(0, "must be a whole number of 0 or more"),
);

export const finiteNumberSchema = v.pipe(
  v.number("must be a finite number"),
  v.finite("must be a finite number"),
);

export const cleanStringSchema = v.pipe(
  v.string("must be a string"),
  v.check((s) => !CONTROL.test(s), "must not hold a control character"),
);

export const boundedTextSchema = (maxLength: number) =>
  v.pipe(
    v.string("must be a string"),
    v.check((s) => s.trim() !== "", "must not be empty or only whitespace"),
    v.check((s) => !CONTROL.test(s), "must not hold a control character"),
    v.maxLength(maxLength, `must be at most ${maxLength} characters`),
  );

export const urlSchema = v.pipe(
  v.string("must be a string"),
  v.check(
    (s) => !CONTROL_OR_SPACE.test(s),
    "must not hold a space or control character",
  ),
  v.check((s) => !s.includes("\\"), "must not hold a backslash"),
  v.check(
    (s) =>
      URL_PREFIXES.some(
        (prefix) => asciiLowerCase(s.slice(0, prefix.length)) === prefix,
      ),
    `must begin with ${URL_PREFIXES.join(", ")}`,
  ),
  v.check((s) => URL.parse(s) !== null, "must be a URL"),
);

const brandedSchema = <T>(
  ctor: (value: unknown, path?: string) => Result<T, string>,
  fallbackLabel: string,
) =>
  v.pipe(
    v.unknown(),
    v.rawTransform<unknown, T>(({ dataset, addIssue, NEVER }) => {
      const checked = ctor(dataset.value, fallbackLabel);
      if (!checked.ok) {
        addIssue({ message: checked.error });
        return NEVER;
      }
      return checked.value;
    }),
  );

export const windowIdSchema = brandedSchema<WindowId>(toWindowId, "windowId");
export const groupIdSchema = brandedSchema<GroupId>(toGroupId, "groupId");
export const tabIdSchema = brandedSchema<TabId>(toTabId, "tabId");
export const symbolicRefSchema = brandedSchema<SymbolicRef>(
  toSymbolicRef,
  "ref",
);

/** Accepts either a single JsonLogic rule or an array of rules, normalized to a `RuleList`. */
export const ruleListSchema = v.pipe(
  v.unknown(),
  v.rawTransform<unknown, RuleList>(({ dataset, addIssue, NEVER }) => {
    const raw = dataset.value;
    if (Array.isArray(raw)) {
      const out = [];
      for (let i = 0; i < raw.length; i += 1) {
        const parsed = parseRule(raw[i], `[${i}]`);
        if (!parsed.ok) {
          addIssue({ message: parsed.error });
          return NEVER;
        }
        out.push(parsed.value);
      }
      return out;
    }
    const single = parseRule(raw, "rule");
    if (!single.ok) {
      addIssue({ message: single.error });
      return NEVER;
    }
    return [single.value];
  }),
);

/** Mutually exclusive `{ include: F[] }` or `{ exclude: F[] }` field projection schema. */
export const fieldProjectionSchema = <const F extends string>(
  allowed: readonly F[],
) => {
  const fields = v.array(v.picklist(allowed));
  return v.union(
    [v.strictObject({ include: fields }), v.strictObject({ exclude: fields })],
    'must specify either "include" or "exclude" (not both)',
  ) as v.GenericSchema<unknown, FieldProjection<F>>;
};

/** Runs a Valibot schema and formats the first validation issue with its dot path. */
export const parseWith = <T>(
  schema: v.GenericSchema<unknown, T>,
  value: unknown,
): Result<T, string> => {
  const result = v.safeParse(schema, value);
  if (result.success) {
    return succeed(result.output);
  }
  const issue = result.issues[0];
  if (issue === undefined) {
    return fail("invalid value");
  }
  const dotPath = v.getDotPath(issue);
  if (dotPath !== null && dotPath !== "") {
    if (issue.received === "undefined") {
      return fail(`missing field ${quote(dotPath)}`);
    }
    if (issue.expected === "never") {
      return fail(`unknown field ${quote(dotPath)}`);
    }
  }
  return fail(
    dotPath === null || dotPath === "" || issue.message.includes(`"${dotPath}"`)
      ? issue.message
      : `field ${quote(dotPath)}: ${issue.message}`,
  );
};
