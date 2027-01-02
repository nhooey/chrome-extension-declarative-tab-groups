// Writes the unpacked extension into one folder: manifest.json, the
// bundled service worker (zero UI dependencies), and the toolbar command
// console (HTML, CSS, and Preact + CodeMirror 6 bundle). `npm run build`
// writes it to dist/extension/; a test builds it into a folder of its own.
// `buildPrograms` bundles the command and the host the same way.

import { copyFile, mkdir, rm } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

import { build } from "esbuild";

const fromRepo = (relativePath: string): string =>
  fileURLToPath(new URL(`../${relativePath}`, import.meta.url));

const publicAsset = (name: string): string =>
  fileURLToPath(new URL(`../../../spec/public/${name}`, import.meta.url));

/** The files copied as they are into the unpacked extension (`console.css` is emitted by esbuild). */
const STATIC_FILES = ["manifest.json", "console.html"] as const;

/** Each bundle's name in the output folder, and its repository-relative entry point. */
const BUNDLES = {
  "service-worker": "src/extension/background.ts",
  console: "src/console/main.tsx",
} as const;

/** The oldest Chrome the bundles must run in: manifest.json's `minimum_chrome_version`. */
const TARGET = "chrome126";

export const buildExtension = async (outDir: string): Promise<void> => {
  await rm(outDir, { recursive: true, force: true });
  await mkdir(outDir, { recursive: true });
  await build({
    entryPoints: Object.fromEntries(
      Object.entries(BUNDLES).map(([name, entry]) => [name, fromRepo(entry)]),
    ),
    outdir: outDir,
    bundle: true,
    format: "esm",
    platform: "browser",
    target: TARGET,
    jsx: "automatic",
    jsxImportSource: "preact",
    logLevel: "warning",
  });
  await Promise.all(
    STATIC_FILES.map((name) => copyFile(publicAsset(name), join(outDir, name))),
  );
};

/**
 * The two Node programs, each bundled into one ES module with a `#!` line:
 * Node strips no types from a package installed under `node_modules`.
 */
const PROGRAMS = {
  "declarative-tab-groups": "../src/command/main.ts",
  "declarative-tab-groups-host": "../src/host/main.ts",
} as const;

/** Writes the command and the host into one folder, as `<name>.mjs`. */
export const buildPrograms = async (outDir: string): Promise<void> => {
  await rm(outDir, { recursive: true, force: true });
  await build({
    entryPoints: Object.fromEntries(
      Object.entries(PROGRAMS).map(([name, entry]) => [
        name,
        fileURLToPath(new URL(entry, import.meta.url)),
      ]),
    ),
    outdir: outDir,
    outExtension: { ".js": ".mjs" },
    bundle: true,
    format: "esm",
    platform: "node",
    target: "node26",
    banner: { js: "#!/usr/bin/env node" },
    logLevel: "warning",
  });
};

if (import.meta.main) {
  await buildExtension(process.argv[2] ?? "dist/extension");
  await buildPrograms(process.argv[3] ?? "dist/programs");
}
