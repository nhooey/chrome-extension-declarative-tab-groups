// Compiles `impl/cherry/src/` `.cljs` sources via `cherry compile` and bundles
// `declarative-tab-groups.mjs` and `declarative-tab-groups-host.mjs` via
// `esbuild` as single self-contained Node 26 ES modules importing only
// `node:*` built-ins.

import { rm } from "node:fs/promises";
import { join } from "node:path";

import { build } from "esbuild";

import { compileCherryEphemeral, REPO_ROOT } from "./compile-cherry.mjs";

export const buildPrograms = async (
  outDir = join(REPO_ROOT, "dist", "cherry", "programs"),
) => {
  const compiled = await compileCherryEphemeral();
  try {
    await rm(outDir, { recursive: true, force: true });
    await build({
      entryPoints: {
        "declarative-tab-groups": join(
          compiled.outDir,
          "dtg",
          "command",
          "main.mjs",
        ),
        "declarative-tab-groups-host": join(
          compiled.outDir,
          "dtg",
          "host",
          "main.mjs",
        ),
      },
      outdir: outDir,
      absWorkingDir: REPO_ROOT,
      outExtension: { ".js": ".mjs" },
      bundle: true,
      format: "esm",
      platform: "node",
      target: "node26",
      banner: { js: "#!/usr/bin/env node" },
      logLevel: "warning",
    });
  } finally {
    await compiled.dispose();
  }
};

if (import.meta.main) {
  await buildPrograms(process.argv[2]);
}
