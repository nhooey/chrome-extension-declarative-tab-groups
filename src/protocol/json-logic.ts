// Pure, zero-dependency, `eval`-free JsonLogic 1.x parser and evaluator.
// Validates rules upfront into `Result<JsonLogicRule, string>` with depth
// and node limits, rejects loose `==`/`!=`, and traverses `var` paths
// strictly through own properties (`Object.hasOwn`).

import type { Result } from "./types.ts";

export const JSON_LOGIC_OPS = [
  "var",
  "missing",
  "missing_some",
  "and",
  "or",
  "!",
  "!!",
  "if",
  "===",
  "!==",
  "<",
  "<=",
  ">",
  ">=",
  "+",
  "-",
  "*",
  "/",
  "%",
  "min",
  "max",
  "in",
  "cat",
  "substr",
  "all",
  "some",
  "none",
] as const;
export type JsonLogicOp = (typeof JSON_LOGIC_OPS)[number];

export const MAX_RULE_DEPTH = 32;
export const MAX_RULE_NODES = 512;

export type JsonPrimitive = string | number | boolean | null;

export type JsonLogicExpr = {
  readonly [K in JsonLogicOp]: { readonly [P in K]: JsonLogicRule };
}[JsonLogicOp];

export type JsonLogicRule =
  JsonPrimitive | readonly JsonLogicRule[] | JsonLogicExpr;

const OP_SET: ReadonlySet<string> = new Set(JSON_LOGIC_OPS);

const isJsonLogicOp = (key: string): key is JsonLogicOp => OP_SET.has(key);

const isPlainObject = (
  value: unknown,
): value is { readonly [key: string]: unknown } =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const isPrimitive = (value: unknown): value is JsonPrimitive =>
  value === null ||
  typeof value === "string" ||
  typeof value === "boolean" ||
  (typeof value === "number" && Number.isFinite(value));

const LOOSE_EQ_HINT: { readonly [key: string]: string } = {
  "==": 'operator "==" is disallowed; use strict "==="',
  "!=": 'operator "!=" is disallowed; use strict "!=="',
};

type ParseBudget = {
  readonly ok: true;
  readonly value: JsonLogicRule;
  readonly remaining: number;
};

type ParseStep = ParseBudget | { readonly ok: false; readonly error: string };

const failStep = (error: string): ParseStep => ({ ok: false, error });

const parseArray = (
  items: readonly unknown[],
  path: string,
  depth: number,
  remaining: number,
):
  | {
      readonly ok: true;
      readonly value: readonly JsonLogicRule[];
      readonly remaining: number;
    }
  | { readonly ok: false; readonly error: string } => {
  const step = (
    index: number,
    acc: readonly JsonLogicRule[],
    budget: number,
  ):
    | {
        readonly ok: true;
        readonly value: readonly JsonLogicRule[];
        readonly remaining: number;
      }
    | { readonly ok: false; readonly error: string } => {
    if (index >= items.length) {
      return { ok: true, value: acc, remaining: budget };
    }
    const parsed = parseNode(
      items[index],
      `${path}[${index}]`,
      depth + 1,
      budget,
    );
    return parsed.ok
      ? step(index + 1, [...acc, parsed.value], parsed.remaining)
      : parsed;
  };
  return step(0, [], remaining);
};

const QUANTIFIER_OPS: ReadonlySet<JsonLogicOp> = new Set([
  "all",
  "some",
  "none",
]);

const validateOpArgs = (
  op: JsonLogicOp,
  arg: JsonLogicRule,
  path: string,
): string | null => {
  if (op === "var") {
    if (
      arg === null ||
      arg === "" ||
      typeof arg === "string" ||
      typeof arg === "number"
    ) {
      return null;
    }
    if (Array.isArray(arg)) {
      if (arg.length === 0 || arg.length > 2) {
        return `field ${JSON.stringify(path)} "var" array must have 1 or 2 elements`;
      }
      const key = arg[0];
      if (key !== null && typeof key !== "string" && typeof key !== "number") {
        return `field ${JSON.stringify(`${path}[0]`)} must be a path string, number, or null`;
      }
      return null;
    }
    return `field ${JSON.stringify(path)} "var" argument must be a path string, number, null, or [path, default]`;
  }
  if (QUANTIFIER_OPS.has(op)) {
    return Array.isArray(arg) && arg.length === 2
      ? null
      : `field ${JSON.stringify(path)} "${op}" requires a 2-element array [collection, predicate]`;
  }
  if (op === "missing_some") {
    return Array.isArray(arg) && arg.length === 2
      ? null
      : `field ${JSON.stringify(path)} "missing_some" requires a 2-element array [minRequired, keys]`;
  }
  return null;
};

const parseNode = (
  value: unknown,
  path: string,
  depth: number,
  remaining: number,
): ParseStep => {
  if (depth > MAX_RULE_DEPTH) {
    return failStep(
      `field ${JSON.stringify(path)} exceeds maximum JsonLogic depth of ${MAX_RULE_DEPTH}`,
    );
  }
  if (remaining <= 0) {
    return failStep(
      `field ${JSON.stringify(path)} exceeds maximum JsonLogic node count of ${MAX_RULE_NODES}`,
    );
  }
  const nextRemaining = remaining - 1;
  if (typeof value === "number" && !Number.isFinite(value)) {
    return failStep(`field ${JSON.stringify(path)} must be a finite number`);
  }
  if (isPrimitive(value)) {
    return { ok: true, value, remaining: nextRemaining };
  }
  if (Array.isArray(value)) {
    return parseArray(value, path, depth, nextRemaining);
  }
  if (!isPlainObject(value)) {
    return failStep(
      `field ${JSON.stringify(path)} must be a valid JsonLogic value`,
    );
  }
  const keys = Object.keys(value);
  if (keys.length !== 1) {
    return failStep(
      `field ${JSON.stringify(path)} JsonLogic object must have exactly one operator key`,
    );
  }
  const op = keys[0] ?? "";
  if (Object.hasOwn(LOOSE_EQ_HINT, op)) {
    return failStep(`field ${JSON.stringify(path)}: ${LOOSE_EQ_HINT[op]}`);
  }
  if (!isJsonLogicOp(op)) {
    return failStep(
      `field ${JSON.stringify(path)} has unknown JsonLogic operator ${JSON.stringify(op)}`,
    );
  }
  const childPath = path === "" ? op : `${path}.${op}`;
  const rawArg = Object.hasOwn(value, op) ? value[op] : undefined;
  const parsedArg = parseNode(rawArg, childPath, depth + 1, nextRemaining);
  if (!parsedArg.ok) {
    return parsedArg;
  }
  const argProblem = validateOpArgs(op, parsedArg.value, childPath);
  if (argProblem !== null) {
    return failStep(argProblem);
  }
  return {
    ok: true,
    value: { [op]: parsedArg.value } as JsonLogicExpr,
    remaining: parsedArg.remaining,
  };
};

/** Validates an untrusted JSON value as a strict JsonLogic 1.x rule. */
export const parseRule = (
  value: unknown,
  path = "rule",
): Result<JsonLogicRule, string> => {
  const parsed = parseNode(value, path, 0, MAX_RULE_NODES);
  return parsed.ok
    ? { ok: true, value: parsed.value }
    : { ok: false, error: parsed.error };
};

/** JsonLogic truthiness: empty array `[]` is falsy; otherwise JS truthiness. */
export const isTruthy = (value: unknown): boolean =>
  Array.isArray(value) ? value.length > 0 : Boolean(value);

const FORBIDDEN_KEYS: ReadonlySet<string> = new Set([
  "__proto__",
  "constructor",
  "prototype",
]);

const lookupPath = (data: unknown, rawPath: string): unknown => {
  if (rawPath === "") {
    return data;
  }
  const segments = rawPath.split(".");
  return segments.reduce<unknown>((current, segment) => {
    if (current === null || current === undefined) {
      return undefined;
    }
    if (FORBIDDEN_KEYS.has(segment)) {
      return undefined;
    }
    if (Array.isArray(current)) {
      const idx = Number(segment);
      return Number.isSafeInteger(idx) && idx >= 0 && idx < current.length
        ? current[idx]
        : undefined;
    }
    if (isPlainObject(current) && Object.hasOwn(current, segment)) {
      return current[segment];
    }
    return undefined;
  }, data);
};

const toArgs = (raw: JsonLogicRule): readonly JsonLogicRule[] =>
  Array.isArray(raw) ? raw : [raw];

const toNumber = (value: unknown): number | null => {
  if (typeof value === "number") {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value === "string" && value.trim() !== "") {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  if (typeof value === "boolean") {
    return value ? 1 : 0;
  }
  return null;
};

const comparePair = (
  op: "<" | "<=" | ">" | ">=",
  left: unknown,
  right: unknown,
): boolean => {
  const a = toNumber(left);
  const b = toNumber(right);
  if (a === null || b === null) {
    return false;
  }
  switch (op) {
    case "<":
      return a < b;
    case "<=":
      return a <= b;
    case ">":
      return a > b;
    case ">=":
      return a >= b;
  }
};

const compareOrder =
  (op: "<" | "<=" | ">" | ">=") =>
  (rawArg: JsonLogicRule, data: unknown): boolean => {
    const values = toArgs(rawArg).map((node) => evalRule(node, data));
    if (values.length === 2) {
      return comparePair(op, values[0], values[1]);
    }
    if (values.length === 3) {
      return (
        comparePair(op, values[0], values[1]) &&
        comparePair(op, values[1], values[2])
      );
    }
    return false;
  };

const evalMissing = (
  keys: readonly unknown[],
  data: unknown,
): readonly string[] =>
  keys
    .map((key) => String(key))
    .filter((key) => {
      const found = lookupPath(data, key);
      return found === undefined || found === null || found === "";
    });

type OpEvaluator = (rawArg: JsonLogicRule, data: unknown) => unknown;

const EVALUATORS: Readonly<Record<JsonLogicOp, OpEvaluator>> = {
  var: (rawArg, data) => {
    const args = toArgs(rawArg);
    const key = args[0];
    const fallback = args.length >= 2 ? evalRule(args[1]!, data) : null;
    if (key === null || key === "" || key === undefined) {
      return data === undefined ? fallback : data;
    }
    const found = lookupPath(data, String(key));
    return found === undefined ? fallback : found;
  },
  missing: (rawArg, data) => {
    const keys = toArgs(rawArg).flatMap((node) => {
      const evaluated = evalRule(node, data);
      return Array.isArray(evaluated) ? evaluated : [evaluated];
    });
    return evalMissing(keys, data);
  },
  missing_some: (rawArg, data) => {
    const args = toArgs(rawArg);
    const minRequired = toNumber(evalRule(args[0]!, data)) ?? 0;
    const rawKeys = evalRule(args[1]!, data);
    const keys = Array.isArray(rawKeys) ? rawKeys : [rawKeys];
    const missing = evalMissing(keys, data);
    const present = keys.length - missing.length;
    return present >= minRequired ? [] : missing;
  },
  and: (rawArg, data) => {
    const args = toArgs(rawArg);
    const step = (index: number, last: unknown): unknown => {
      if (index >= args.length) {
        return last;
      }
      const current = evalRule(args[index]!, data);
      return isTruthy(current) ? step(index + 1, current) : current;
    };
    return args.length === 0 ? true : step(0, true);
  },
  or: (rawArg, data) => {
    const args = toArgs(rawArg);
    const step = (index: number, last: unknown): unknown => {
      if (index >= args.length) {
        return last;
      }
      const current = evalRule(args[index]!, data);
      return isTruthy(current) ? current : step(index + 1, current);
    };
    return args.length === 0 ? false : step(0, false);
  },
  "!": (rawArg, data) => {
    const args = toArgs(rawArg);
    return !isTruthy(args.length === 0 ? false : evalRule(args[0]!, data));
  },
  "!!": (rawArg, data) => {
    const args = toArgs(rawArg);
    return isTruthy(args.length === 0 ? false : evalRule(args[0]!, data));
  },
  if: (rawArg, data) => {
    const args = toArgs(rawArg);
    const step = (index: number): unknown => {
      if (index >= args.length) {
        return null;
      }
      if (index === args.length - 1) {
        return evalRule(args[index]!, data);
      }
      return isTruthy(evalRule(args[index]!, data))
        ? evalRule(args[index + 1]!, data)
        : step(index + 2);
    };
    return step(0);
  },
  "===": (rawArg, data) => {
    const args = toArgs(rawArg);
    return args.length === 2
      ? evalRule(args[0]!, data) === evalRule(args[1]!, data)
      : false;
  },
  "!==": (rawArg, data) => {
    const args = toArgs(rawArg);
    return args.length === 2
      ? evalRule(args[0]!, data) !== evalRule(args[1]!, data)
      : false;
  },
  "<": compareOrder("<"),
  "<=": compareOrder("<="),
  ">": compareOrder(">"),
  ">=": compareOrder(">="),
  "+": (rawArg, data) => {
    const nums = toArgs(rawArg).map((node) => toNumber(evalRule(node, data)));
    if (nums.some((n) => n === null)) {
      return null;
    }
    return nums.reduce<number>((sum, n) => sum + (n ?? 0), 0);
  },
  "-": (rawArg, data) => {
    const args = toArgs(rawArg);
    if (args.length === 1) {
      const value = toNumber(evalRule(args[0]!, data));
      return value === null ? null : -value;
    }
    if (args.length === 2) {
      const a = toNumber(evalRule(args[0]!, data));
      const b = toNumber(evalRule(args[1]!, data));
      return a === null || b === null ? null : a - b;
    }
    return null;
  },
  "*": (rawArg, data) => {
    const nums = toArgs(rawArg).map((node) => toNumber(evalRule(node, data)));
    if (nums.length === 0 || nums.some((n) => n === null)) {
      return null;
    }
    return nums.reduce<number>((product, n) => product * (n ?? 1), 1);
  },
  "/": (rawArg, data) => {
    const args = toArgs(rawArg);
    if (args.length !== 2) {
      return null;
    }
    const a = toNumber(evalRule(args[0]!, data));
    const b = toNumber(evalRule(args[1]!, data));
    return a === null || b === null || b === 0 ? null : a / b;
  },
  "%": (rawArg, data) => {
    const args = toArgs(rawArg);
    if (args.length !== 2) {
      return null;
    }
    const a = toNumber(evalRule(args[0]!, data));
    const b = toNumber(evalRule(args[1]!, data));
    return a === null || b === null || b === 0 ? null : a % b;
  },
  min: (rawArg, data) => {
    const nums = toArgs(rawArg).map((node) => toNumber(evalRule(node, data)));
    if (nums.length === 0 || nums.some((n) => n === null)) {
      return null;
    }
    return Math.min(...(nums as readonly number[]));
  },
  max: (rawArg, data) => {
    const nums = toArgs(rawArg).map((node) => toNumber(evalRule(node, data)));
    if (nums.length === 0 || nums.some((n) => n === null)) {
      return null;
    }
    return Math.max(...(nums as readonly number[]));
  },
  in: (rawArg, data) => {
    const args = toArgs(rawArg);
    if (args.length !== 2) {
      return false;
    }
    const needle = evalRule(args[0]!, data);
    const haystack = evalRule(args[1]!, data);
    if (typeof haystack === "string") {
      return typeof needle === "string" && haystack.includes(needle);
    }
    if (Array.isArray(haystack)) {
      return haystack.includes(needle);
    }
    return false;
  },
  cat: (rawArg, data) =>
    toArgs(rawArg)
      .map((node) => {
        const value = evalRule(node, data);
        return value === null || value === undefined ? "" : String(value);
      })
      .join(""),
  substr: (rawArg, data) => {
    const args = toArgs(rawArg);
    if (args.length < 2 || args.length > 3) {
      return "";
    }
    const text = String(evalRule(args[0]!, data) ?? "");
    const start = toNumber(evalRule(args[1]!, data));
    if (start === null) {
      return "";
    }
    const len = args.length === 3 ? toNumber(evalRule(args[2]!, data)) : null;
    const from = start < 0 ? Math.max(0, text.length + start) : start;
    if (len === null) {
      return text.slice(from);
    }
    return len < 0
      ? text.slice(from, Math.max(from, text.length + len))
      : text.slice(from, from + len);
  },
  all: (rawArg, data) => {
    const args = toArgs(rawArg);
    const collection = evalRule(args[0]!, data);
    return (
      Array.isArray(collection) &&
      collection.length > 0 &&
      collection.every((item) => isTruthy(evalRule(args[1]!, item)))
    );
  },
  some: (rawArg, data) => {
    const args = toArgs(rawArg);
    const collection = evalRule(args[0]!, data);
    return (
      Array.isArray(collection) &&
      collection.some((item) => isTruthy(evalRule(args[1]!, item)))
    );
  },
  none: (rawArg, data) => {
    const args = toArgs(rawArg);
    const collection = evalRule(args[0]!, data);
    return (
      !Array.isArray(collection) ||
      collection.every((item) => !isTruthy(evalRule(args[1]!, item)))
    );
  },
};

/** Evaluates a validated JsonLogic rule against `data`. Pure and total. */
export const evalRule = (rule: JsonLogicRule, data: unknown): unknown => {
  if (isPrimitive(rule)) {
    return rule;
  }
  if (Array.isArray(rule)) {
    return rule.map((item) => evalRule(item, data));
  }
  const [op] = Object.keys(rule) as readonly JsonLogicOp[];
  if (op === undefined || !isJsonLogicOp(op)) {
    return null;
  }
  const arg = (rule as { readonly [key: string]: JsonLogicRule })[op];
  return arg === undefined ? null : EVALUATORS[op](arg, data);
};

/** Evaluates a validated JsonLogic rule as a boolean using JsonLogic truthiness. */
export const evalBoolean = (rule: JsonLogicRule, data: unknown): boolean =>
  isTruthy(evalRule(rule, data));
