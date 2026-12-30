// Test-only native host launcher matching `impl/ts/tests/helpers/launch-host.ts`:
// injects a Google Chrome parent lookup into `dtg.host.host/run` so black-box
// host conformance tests can exercise the protocol without weakening `guard`.

import { endianness } from "node:os";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

import { ensureCherryCompiled } from "./compile-cherry.mjs";

const GOOGLE_CHROME =
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";

const outDir = await ensureCherryCompiled();
const hostUrl = pathToFileURL(join(outDir, "dtg", "host", "host.mjs")).href;
const routerUrl = pathToFileURL(join(outDir, "dtg", "router.mjs")).href;
const { process_io: processIo, run } = await import(hostUrl);
const { request_timeout_ms: REQUEST_TIMEOUT_MS } = await import(routerUrl);

const args = process.argv.slice(2);
const shortened = args[0] === "--request-timeout-ms";
const timeoutMs = shortened ? Number(args[1]) : REQUEST_TIMEOUT_MS;
const hostArgs = shortened ? args.slice(2) : args;
const io = processIo(
  async () => GOOGLE_CHROME,
  endianness(),
  timeoutMs,
  hostArgs,
);

process.exit(await run(io));
