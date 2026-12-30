import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

import { formatEdn, parseEdn } from "../../../src/command/edn.ts";

describe("edn", () => {
  it("parses vectors, maps, keywords, strings, numbers, booleans, nil and comments", () => {
    const text = readFileSync(
      new URL("../../fixtures/command/sample-queue.edn", import.meta.url),
      "utf8",
    );
    assert.deepEqual(parseEdn(text), [
      {
        url: "https://github.com/o/r/pull/1",
        kind: "merge",
        topic: "kanban",
        stack: 1,
        done: false,
        label: null,
      },
    ]);
  });

  it("handles string escapes and round-trips formatted EDN", () => {
    const data = {
      chunks: [
        {
          chunk: 1,
          topic: "a",
          items: [
            {
              url: "https://github.com/o/r/pull/1",
              kind: "merge",
              topic: "a",
              label: 'say "hi"\nline 2',
            },
          ],
        },
      ],
      finished: [],
      unchanged: true,
    };
    const formatted = formatEdn(data);
    assert.match(formatted, /:kind :merge/);
    assert.deepEqual(parseEdn(formatted), data);
  });

  it("throws on malformed EDN", () => {
    assert.throws(() => parseEdn("{:a 1 :b}"), /odd number/);
    assert.throws(() => parseEdn('["unterminated'), /unterminated string/);
    assert.throws(() => parseEdn("[1 2] extra"), /trailing EDN/);
  });
});
