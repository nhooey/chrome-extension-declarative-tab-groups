// Compiles `impl/cherry/src/` `.cljs` sources via `cherry compile` and bundles
// `declarative-tab-groups.mjs` and `declarative-tab-groups-host.mjs` via
// `esbuild` as single self-contained Node 26 ES modules importing only
// `node:*` built-ins (inlining `spec/applescript/*.applescript` templates).

import { readFile, rm } from "node:fs/promises";
import { join } from "node:path";

import { build } from "esbuild";

import { APPLESCRIPT_FILES } from "../src/dtg/command/applescript_templates_raw.mjs";
import { compileCherryEphemeral, REPO_ROOT } from "./compile-cherry.mjs";

const inlineApplescriptTemplates = {
  name: "inline-applescript-templates",
  setup(pluginBuild) {
    pluginBuild.onLoad(
      { filter: /applescript_templates_raw\.mjs$/ },
      async () => {
        const entries = await Promise.all(
          Object.entries(APPLESCRIPT_FILES).map(async ([name, file]) => {
            const text = await readFile(
              join(REPO_ROOT, "spec", "applescript", file),
              "utf8",
            );
            return [name, text.trimEnd()];
          }),
        );
        const templates = Object.fromEntries(entries);
        return {
          contents: [
            `export const APPLESCRIPT_FILES = ${JSON.stringify(APPLESCRIPT_FILES)};`,
            `export const APPLESCRIPT_TEMPLATES = ${JSON.stringify(templates)};`,
          ].join("\n"),
          loader: "js",
        };
      },
    );
  },
};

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
      plugins: [inlineApplescriptTemplates],
      logLevel: "warning",
    });
  } finally {
    await compiled.dispose();
  }
};

if (import.meta.main) {
  await buildPrograms(process.argv[2]);
}
