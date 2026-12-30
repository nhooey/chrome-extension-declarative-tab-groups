// Executes every canonical vector in `spec/vectors/*.json` against the
// TypeScript pure core modules and the `eval-core.ts` NDJSON subprocess.

import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { readdirSync, readFileSync } from "node:fs";
import { describe, it } from "node:test";
import { fileURLToPath } from "node:url";

import { dispatchEvalOp } from "../../../scripts/eval-core.ts";

type VectorCase = {
  readonly name: string;
  readonly op: string;
  readonly input: unknown;
  readonly expected: unknown;
};

type VectorFile = {
  readonly cases: readonly VectorCase[];
};

const vectorsDir = new URL("../../../../../spec/vectors/", import.meta.url);
const evalCoreScript = fileURLToPath(
  new URL("../../../scripts/eval-core.ts", import.meta.url),
);

const vectorFiles = readdirSync(vectorsDir)
  .filter((name) => name.endsWith(".json"))
  .toSorted();

const loadedVectors = vectorFiles.map((file) => ({
  file,
  cases: (
    JSON.parse(readFileSync(new URL(file, vectorsDir), "utf8")) as VectorFile
  ).cases,
}));

describe("spec/vectors conformance", () => {
  for (const { file, cases } of loadedVectors) {
    describe(file, () => {
      for (const vector of cases) {
        it(vector.name, () => {
          const actual = JSON.parse(
            JSON.stringify(dispatchEvalOp(vector.op, vector.input)),
          ) as unknown;
          assert.deepEqual(actual, vector.expected);
        });
      }
    });
  }
});

describe("eval-core.ts NDJSON subprocess", () => {
  it("evaluates every vector case over stdin/stdout", () => {
    const allCases = loadedVectors.flatMap(({ file, cases }) =>
      cases.map((vector) => ({ file, vector })),
    );
    const stdin =
      allCases
        .map(({ vector }) =>
          JSON.stringify({ op: vector.op, input: vector.input }),
        )
        .join("\n") + "\n";
    const child = spawnSync(process.execPath, [evalCoreScript], {
      input: stdin,
      encoding: "utf8",
    });
    assert.equal(child.status, 0, child.stderr);
    const lines = child.stdout
      .split("\n")
      .map((line) => line.trim())
      .filter((line) => line !== "");
    assert.equal(lines.length, allCases.length);
    for (const [index, { file, vector }] of allCases.entries()) {
      const parsed = JSON.parse(lines[index]!) as {
        readonly ok: boolean;
        readonly result?: unknown;
        readonly error?: string;
      };
      assert.equal(
        parsed.ok,
        true,
        `${file} / ${vector.name}: ${parsed.error ?? ""}`,
      );
      assert.deepEqual(
        parsed.result,
        vector.expected,
        `${file} / ${vector.name}`,
      );
    }
  });
});
