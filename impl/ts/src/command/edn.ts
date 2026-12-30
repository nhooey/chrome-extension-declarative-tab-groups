// Minimal pure EDN parser and formatter for `review-queue` queues and output.
// Supports vectors, lists, sets, maps, keywords, strings, numbers, booleans,
// nil, commas as whitespace, and `;` line comments.

type ParseState = {
  readonly text: string;
  readonly index: number;
};

type ParseOutcome = {
  readonly value: unknown;
  readonly next: ParseState;
};

const WHITESPACE: ReadonlySet<string> = new Set([" ", "\t", "\n", "\r", ","]);

const DELIMITERS: ReadonlySet<string> = new Set([
  ...WHITESPACE,
  "[",
  "]",
  "{",
  "}",
  "(",
  ")",
  '"',
  ";",
]);

const STRING_ESCAPES: ReadonlyMap<string, string> = new Map([
  ['"', '"'],
  ["\\", "\\"],
  ["n", "\n"],
  ["r", "\r"],
  ["t", "\t"],
  ["b", "\b"],
  ["f", "\f"],
]);

const ATOM_LITERALS: ReadonlyMap<string, null | boolean> = new Map([
  ["nil", null],
  ["true", true],
  ["false", false],
]);

const skipTrivia = (state: ParseState): ParseState => {
  let index = state.index;
  const { text } = state;
  while (index < text.length) {
    const ch = text[index] ?? "";
    if (WHITESPACE.has(ch)) {
      index += 1;
    } else if (ch === ";") {
      while (index < text.length && text[index] !== "\n") {
        index += 1;
      }
    } else {
      break;
    }
  }
  return { text, index };
};

const parseString = (state: ParseState): ParseOutcome => {
  const { text } = state;
  let index = state.index + 1;
  let out = "";
  while (index < text.length) {
    const ch = text[index] ?? "";
    if (ch === '"') {
      return { value: out, next: { text, index: index + 1 } };
    }
    if (ch === "\\") {
      index += 1;
      const esc = text[index];
      if (esc === undefined) {
        throw new Error(`unterminated string escape at position ${index}`);
      }
      const mapped = STRING_ESCAPES.get(esc);
      if (mapped !== undefined) {
        out += mapped;
        index += 1;
      } else if (esc === "u") {
        const hex = text.slice(index + 1, index + 5);
        if (!/^[0-9a-fA-F]{4}$/.test(hex)) {
          throw new Error(
            `invalid unicode escape \\u${hex} at position ${index}`,
          );
        }
        out += String.fromCharCode(Number.parseInt(hex, 16));
        index += 5;
      } else {
        throw new Error(`unknown escape \\${esc} at position ${index}`);
      }
    } else {
      out += ch;
      index += 1;
    }
  }
  throw new Error(`unterminated string at position ${state.index}`);
};

const parseSequence = (
  state: ParseState,
  closing: string,
): { readonly items: readonly unknown[]; readonly next: ParseState } => {
  const items: unknown[] = [];
  let cursor = skipTrivia({ text: state.text, index: state.index + 1 });
  while (cursor.index < cursor.text.length) {
    if (cursor.text[cursor.index] === closing) {
      return {
        items,
        next: { text: cursor.text, index: cursor.index + 1 },
      };
    }
    const parsed = parseValue(cursor);
    items.push(parsed.value);
    cursor = skipTrivia(parsed.next);
  }
  throw new Error(`unterminated ${closing} at position ${state.index}`);
};

const parseMap = (state: ParseState): ParseOutcome => {
  const { items, next } = parseSequence(state, "}");
  if (items.length % 2 !== 0) {
    throw new Error(
      `map has an odd number of forms at position ${state.index}`,
    );
  }
  const entries: (readonly [string, unknown])[] = [];
  for (let i = 0; i < items.length; i += 2) {
    const key = items[i];
    if (typeof key !== "string") {
      throw new Error(
        `map key must be a keyword or string at position ${state.index}`,
      );
    }
    entries.push([key, items[i + 1]]);
  }
  return { value: Object.fromEntries(entries), next };
};

const parseAtom = (state: ParseState): ParseOutcome => {
  const { text } = state;
  let index = state.index;
  while (index < text.length && !DELIMITERS.has(text[index] ?? "")) {
    index += 1;
  }
  const token = text.slice(state.index, index);
  const next: ParseState = { text, index };
  if (ATOM_LITERALS.has(token)) {
    return { value: ATOM_LITERALS.get(token), next };
  }
  if (token.startsWith(":")) {
    const keyword = token.slice(1);
    if (keyword === "") {
      throw new Error(`empty keyword at position ${state.index}`);
    }
    return { value: keyword, next };
  }
  if (/^[+-]?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(token)) {
    return { value: Number(token), next };
  }
  return { value: token, next };
};

const parseBracketed =
  (closing: string) =>
  (state: ParseState): ParseOutcome => {
    const { items, next } = parseSequence(state, closing);
    return { value: items, next };
  };

const VALUE_PARSERS: ReadonlyMap<string, (state: ParseState) => ParseOutcome> =
  new Map([
    ['"', parseString],
    ["[", parseBracketed("]")],
    ["(", parseBracketed(")")],
    ["{", parseMap],
  ]);

const parseValue = (rawState: ParseState): ParseOutcome => {
  const state = skipTrivia(rawState);
  const ch = state.text[state.index];
  if (ch === undefined) {
    throw new Error(`unexpected end of EDN at position ${state.index}`);
  }
  const parser = VALUE_PARSERS.get(ch);
  if (parser !== undefined) {
    return parser(state);
  }
  if (ch === "#" && state.text[state.index + 1] === "{") {
    return parseBracketed("}")({ text: state.text, index: state.index + 1 });
  }
  return parseAtom(state);
};

/** Parses a single EDN value from `text`. Pure. */
export const parseEdn = (text: string): unknown => {
  const parsed = parseValue({ text, index: 0 });
  const trailing = skipTrivia(parsed.next);
  if (trailing.index < trailing.text.length) {
    throw new Error(`unexpected trailing EDN at position ${trailing.index}`);
  }
  return parsed.value;
};

const KEYWORD_VALUE_KEYS: ReadonlySet<string> = new Set(["kind"]);

const formatValue = (
  value: unknown,
  indent: number,
  asKeyword: boolean,
): string => {
  if (value === null || value === undefined) {
    return "nil";
  }
  if (typeof value === "boolean" || typeof value === "number") {
    return String(value);
  }
  if (typeof value === "string") {
    return asKeyword ? `:${value}` : JSON.stringify(value);
  }
  if (Array.isArray(value)) {
    if (value.length === 0) {
      return "[]";
    }
    const pad = " ".repeat(indent + 1);
    const items = value.map((item) => formatValue(item, indent + 1, false));
    if (
      items.every((item) => !item.includes("\n")) &&
      items.join(" ").length < 60
    ) {
      return `[${items.join(" ")}]`;
    }
    return `[${items.join(`\n${pad}`)}]`;
  }
  if (typeof value === "object") {
    const entries = Object.entries(
      value as Readonly<Record<string, unknown>>,
    ).filter(([, entryValue]) => entryValue !== undefined);
    if (entries.length === 0) {
      return "{}";
    }
    const pad = " ".repeat(indent + 1);
    const pairs = entries.map(
      ([key, entryValue]) =>
        `:${key} ${formatValue(entryValue, indent + key.length + 3, KEYWORD_VALUE_KEYS.has(key))}`,
    );
    if (
      pairs.every((pair) => !pair.includes("\n")) &&
      pairs.join(", ").length < 60
    ) {
      return `{${pairs.join(", ")}}`;
    }
    return `{${pairs.join(`,\n${pad}`)}}`;
  }
  return JSON.stringify(String(value));
};

/** Formats a JS data structure as readable EDN. Pure. */
export const formatEdn = (value: unknown): string =>
  formatValue(value, 0, false);
