// Dev-only NDJSON harness exposing Cherry pure core modules over
// `stdin`/`stdout` for cross-track conformance and differential fuzzing.

import { join } from "node:path";
import { createInterface } from "node:readline/promises";
import { pathToFileURL } from "node:url";

import { compileCherryEphemeral } from "./compile-cherry.mjs";

const runStdio = async () => {
  const compiled = await compileCherryEphemeral();
  try {
    const modUrl = pathToFileURL(
      join(compiled.outDir, "dtg", "eval_core.mjs"),
    ).href;
    const { eval_line: evalLine } = await import(modUrl);
    const rl = createInterface({
      input: process.stdin,
      crlfDelay: Infinity,
    });
    for await (const rawLine of rl) {
      const line = rawLine.trim();
      if (line === "") {
        continue;
      }
      process.stdout.write(`${evalLine(line)}\n`);
    }
  } finally {
    await compiled.dispose();
  }
};

if (import.meta.main) {
  await runStdio();
}
