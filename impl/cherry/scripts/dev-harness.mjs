// Worktree-local `http://127.0.0.1` dev server for the Reagami command console
// (`repl-cherry`), enabling `dtg.console.dev-fake` outside Chrome MV3 CSP and
// rebuilding automatically whenever Cherry sources change.

import { readFile, stat } from "node:fs/promises";
import { createServer } from "node:http";
import { extname, join, resolve } from "node:path";

import { build } from "esbuild";

import { stageStaticAssets } from "./build.mjs";
import {
  compileCherryTo,
  latestCherrySourceMtimeMs,
  REPO_ROOT,
} from "./compile-cherry.mjs";

const DEV_ESM_DIR = join(REPO_ROOT, "dist", "cherry", "dev-esm");
const DEV_WWW_DIR = resolve(
  process.env.DTG_CHERRY_DEV_WWW ?? join(REPO_ROOT, "dist", "cherry", "dev-www"),
);
const CSS_SRC = join(
  REPO_ROOT,
  "impl",
  "cherry",
  "src",
  "dtg",
  "console",
  "console.css",
);

const MIME_TYPES = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
};

const enableDevHarnessPlugin = {
  name: "enable-dev-harness",
  setup(pluginBuild) {
    pluginBuild.onLoad({ filter: /dev_mode\.mjs$/ }, () => ({
      contents: "export const devHarness = true;\n",
      loader: "js",
    }));
  },
};

let lastBuiltMtimeMs = 0;
let activeBuild = null;

const latestUiMtimeMs = async () => {
  const [srcMtime, cssStat] = await Promise.all([
    latestCherrySourceMtimeMs(),
    stat(CSS_SRC),
  ]);
  return Math.max(srcMtime, cssStat.mtimeMs);
};

export const ensureDevHarnessBuilt = async () => {
  const latest = await latestUiMtimeMs();
  if (lastBuiltMtimeMs >= latest) {
    return DEV_WWW_DIR;
  }
  if (activeBuild !== null) {
    return activeBuild;
  }
  activeBuild = (async () => {
    await compileCherryTo(DEV_ESM_DIR);
    await stageStaticAssets(DEV_WWW_DIR);
    await build({
      entryPoints: {
        console: join(DEV_ESM_DIR, "dtg", "console", "main.mjs"),
      },
      outdir: DEV_WWW_DIR,
      absWorkingDir: REPO_ROOT,
      bundle: true,
      format: "esm",
      platform: "browser",
      target: "chrome126",
      plugins: [enableDevHarnessPlugin],
      logLevel: "warning",
    });
    lastBuiltMtimeMs = Date.now();
    return DEV_WWW_DIR;
  })().finally(() => {
    activeBuild = null;
  });
  return activeBuild;
};

const ALLOWED_FILES = new Set([
  "console.html",
  "console.css",
  "console.js",
  "manifest.json",
]);

const startServer = async () => {
  await ensureDevHarnessBuilt();
  if (process.argv.includes("--once")) {
    return;
  }

  const requestedPort = Number(process.env.DTG_CHERRY_HTTP_PORT || "0");
  const server = createServer(async (req, res) => {
    try {
      const url = new URL(req.url ?? "/", "http://127.0.0.1");
      const rawName =
        url.pathname === "/" ? "console.html" : url.pathname.slice(1);
      if (!ALLOWED_FILES.has(rawName)) {
        res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
        res.end("Not found\n");
        return;
      }
      await ensureDevHarnessBuilt();
      const body = await readFile(join(DEV_WWW_DIR, rawName));
      const contentType =
        MIME_TYPES[extname(rawName)] ?? "application/octet-stream";
      res.writeHead(200, {
        "Cache-Control": "no-store",
        "Content-Type": contentType,
      });
      res.end(body);
    } catch (error) {
      res.writeHead(500, { "Content-Type": "text/plain; charset=utf-8" });
      res.end(error instanceof Error ? error.stack : String(error));
    }
  });

  await new Promise((resolveListen, rejectListen) => {
    server.once("error", rejectListen);
    server.listen(requestedPort, "127.0.0.1", () => resolveListen(undefined));
  });

  const addr = server.address();
  const actualPort =
    typeof addr === "object" && addr !== null ? addr.port : requestedPort;
  process.stdout.write(
    `Reagami console workbench harness: http://127.0.0.1:${actualPort}/console.html\n`,
  );

  const shutdown = () => {
    server.close(() => process.exit(0));
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
};

if (import.meta.main) {
  await startServer();
}
