// Compiles `impl/cherry/src/` `.cljs` sources and `.mjs` resource bridges
// into `dist/cherry/` via `cherry compile`, keeping `stdout` clean for
// NDJSON/native-messaging harnesses.

import { execFile } from "node:child_process";
import { rmSync } from "node:fs";
import { mkdir, readdir, rename, rm, stat, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

export const REPO_ROOT = fileURLToPath(new URL("../../..", import.meta.url));
export const CHERRY_SRC_DIR = join(REPO_ROOT, "impl", "cherry", "src");
export const SHARED_ESM_DIR = join(REPO_ROOT, "dist", "cherry", "esm");
const CHERRY_CLI = join(REPO_ROOT, "node_modules", "cherry-cljs", "node_cli.js");

const latestMtimeMs = async (dir) => {
  const entries = await readdir(dir, { withFileTypes: true });
  let latest = 0;
  for (const entry of entries) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      const childLatest = await latestMtimeMs(full);
      if (childLatest > latest) {
        latest = childLatest;
      }
    } else {
      const st = await stat(full);
      if (st.mtimeMs > latest) {
        latest = st.mtimeMs;
      }
    }
  }
  return latest;
};

export const compileCherryTo = async (outDir) => {
  await rm(outDir, { recursive: true, force: true });
  await mkdir(outDir, { recursive: true });
  await new Promise((resolve, reject) => {
    execFile(
      process.execPath,
      [
        CHERRY_CLI,
        "compile",
        "--paths",
        CHERRY_SRC_DIR,
        "--output-dir",
        outDir,
        "--copy-resources",
        ":mjs",
      ],
      { cwd: REPO_ROOT, encoding: "utf8", maxBuffer: 16 * 1024 * 1024 },
      (error, stdout, stderr) => {
        if (error !== null) {
          reject(
            new Error(
              `cherry compile failed:\n${stdout}${stderr}${error.message}`,
            ),
          );
          return;
        }
        resolve(undefined);
      },
    );
  });
  return outDir;
};

export const ensureCherryCompiled = async () => {
  const stampPath = join(SHARED_ESM_DIR, ".stamp");
  const srcLatest = await latestMtimeMs(CHERRY_SRC_DIR);
  const stampStat = await stat(stampPath).catch(() => null);
  if (stampStat !== null && stampStat.mtimeMs >= srcLatest) {
    return SHARED_ESM_DIR;
  }
  const staging = join(
    REPO_ROOT,
    "dist",
    "cherry",
    `staging-${process.pid}-${Date.now()}`,
  );
  await compileCherryTo(staging);
  await writeFile(join(staging, ".stamp"), `${Date.now()}\n`);
  try {
    await rm(SHARED_ESM_DIR, { recursive: true, force: true });
    await rename(staging, SHARED_ESM_DIR);
  } catch {
    await rm(staging, { recursive: true, force: true });
  }
  return SHARED_ESM_DIR;
};

export const compileCherryEphemeral = async () => {
  const outDir = join(
    REPO_ROOT,
    "dist",
    "cherry",
    `esm-${process.pid}-${Date.now()}`,
  );
  const cleanup = () => {
    try {
      rmSync(outDir, { recursive: true, force: true });
    } catch {
      // Ignore cleanup races on process exit.
    }
  };
  process.once("exit", cleanup);
  await compileCherryTo(outDir);
  return {
    outDir,
    dispose: async () => {
      process.off("exit", cleanup);
      await rm(outDir, { recursive: true, force: true });
    },
  };
};
