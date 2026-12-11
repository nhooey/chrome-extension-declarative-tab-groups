// Discovering live native-messaging hosts and resolving a caller's target
// "specific only as necessary": 1 live match is used automatically, 0 is
// `not-connected`, and 2+ is `ambiguous-browser` naming the minimal flag
// needed to pick each live instance.

import { lstat, readdir, unlink } from "node:fs/promises";
import { createConnection } from "node:net";
import { dirname, join } from "node:path";

import type { Browser } from "../host/guard.ts";
import {
  type Environment,
  hostsFolder,
  parseInstanceSocketName,
} from "../host/socket-path.ts";
import type { Result } from "../protocol/index.ts";

/** One live native-messaging host socket found on disk. */
export type HostInstance = {
  readonly browser: Browser;
  /** The host process ID, or null for a legacy `host.sock`. */
  readonly pid: number | null;
  readonly path: string;
};

/** Optional filters the caller gave to narrow the target host. */
export type HostSelector = {
  readonly browser?: Browser;
  readonly pid?: number;
};

export type TargetResolution =
  | { readonly kind: "selected"; readonly host: HostInstance }
  | { readonly kind: "none"; readonly message: string }
  | {
      readonly kind: "ambiguous";
      readonly message: string;
      readonly matches: readonly HostInstance[];
    };

/** Human-readable display name for each supported browser. */
export const BROWSER_DISPLAY: { readonly [B in Browser]: string } = {
  chrome: "Google Chrome",
  brave: "Brave",
};

const compareHosts = (a: HostInstance, b: HostInstance): number =>
  a.browser.localeCompare(b.browser) ||
  (a.pid ?? 0) - (b.pid ?? 0) ||
  a.path.localeCompare(b.path);

const matchesSelector = (host: HostInstance, selector: HostSelector): boolean =>
  (selector.browser === undefined || host.browser === selector.browser) &&
  (selector.pid === undefined || host.pid === selector.pid);

const describeOption = (host: HostInstance, browserCount: number): string => {
  const label = BROWSER_DISPLAY[host.browser];
  if (browserCount === 1) {
    return host.pid === null
      ? `--browser ${host.browser} (${label})`
      : `--browser ${host.browser} (${label}, pid ${host.pid})`;
  }
  return host.pid === null
    ? `--socket ${host.path} (${label})`
    : `--pid ${host.pid} (${label}, ${host.path})`;
};

const describeFilter = (selector: HostSelector): string => {
  const parts: string[] = [];
  if (selector.browser !== undefined) {
    parts.push(BROWSER_DISPLAY[selector.browser]);
  }
  if (selector.pid !== undefined) {
    parts.push(`pid ${selector.pid}`);
  }
  return parts.join(" ");
};

/**
 * Pure progressive disambiguation over the discovered live hosts:
 * - 1 matching host: selected automatically.
 * - 0 matching hosts: `none`, noting any other running hosts when filtered.
 * - 2+ matching hosts: `ambiguous`, listing the minimal flag for each match.
 */
export const resolveTarget = (
  hosts: readonly HostInstance[],
  selector: HostSelector,
): TargetResolution => {
  const sorted = [...hosts].sort(compareHosts);
  const matches = sorted.filter((host) => matchesSelector(host, selector));
  if (matches.length === 1) {
    return { kind: "selected", host: matches[0]! };
  }
  if (matches.length === 0) {
    const filter = describeFilter(selector);
    if (filter === "") {
      return {
        kind: "none",
        message: "no running browser host answered",
      };
    }
    if (sorted.length === 0) {
      return {
        kind: "none",
        message: `no ${filter} host answered`,
      };
    }
    const available = sorted
      .map((host) =>
        host.pid === null
          ? `${BROWSER_DISPLAY[host.browser]} (--browser ${host.browser})`
          : `${BROWSER_DISPLAY[host.browser]} (pid ${host.pid})`,
      )
      .join(", ");
    return {
      kind: "none",
      message: `no ${filter} host answered; running: ${available}`,
    };
  }
  const counts = new Map<Browser, number>();
  for (const host of matches) {
    counts.set(host.browser, (counts.get(host.browser) ?? 0) + 1);
  }
  const distinctBrowsers = [...counts.keys()];
  const heading =
    distinctBrowsers.length === 1
      ? `${matches.length} ${BROWSER_DISPLAY[distinctBrowsers[0]!]} instances are connected`
      : `${matches.length} browser instances are connected`;
  const choices = matches
    .map((host) => describeOption(host, counts.get(host.browser) ?? 1))
    .join(", ");
  return {
    kind: "ambiguous",
    matches,
    message: `${heading}; choose one with: ${choices}`,
  };
};

const PROBE_TIMEOUT_MS = 1_000;

type ProbeResult = "alive" | "refused" | "gone" | "other";

const codeOf = (error: unknown): string | undefined =>
  typeof error === "object" && error !== null && "code" in error
    ? String((error as { readonly code?: unknown }).code)
    : undefined;

/** Probes a Unix socket: alive, refused (stale), gone, or other error. */
const probeSocket = (path: string): Promise<ProbeResult> =>
  new Promise((resolve) => {
    const socket = createConnection(path);
    const timer = setTimeout(() => {
      socket.destroy();
      resolve("other");
    }, PROBE_TIMEOUT_MS);
    socket.once("connect", () => {
      clearTimeout(timer);
      socket.destroy();
      resolve("alive");
    });
    socket.once("error", (error) => {
      clearTimeout(timer);
      const code = codeOf(error);
      resolve(
        code === "ECONNREFUSED"
          ? "refused"
          : code === "ENOENT"
            ? "gone"
            : "other",
      );
    });
  });

const pruneIfSocket = async (path: string): Promise<void> => {
  try {
    const status = await lstat(path);
    if (status.isSocket()) {
      await unlink(path);
    }
  } catch {
    // Already removed or not removable; ignore.
  }
};

/**
 * Discovers live host sockets under `${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/`
 * (plus a legacy `host.sock` in the parent state folder if alive), pruning
 * stale sockets that refuse connections.
 */
export const discoverLiveHosts = async (
  env: Environment,
): Promise<Result<readonly HostInstance[], string>> => {
  const folder = hostsFolder(env);
  if (!folder.ok) {
    return folder;
  }
  const candidates: HostInstance[] = [];
  try {
    const entries = await readdir(folder.value);
    for (const entry of entries) {
      const parsed = parseInstanceSocketName(entry);
      if (parsed !== null) {
        candidates.push({
          browser: parsed.browser,
          pid: parsed.pid,
          path: join(folder.value, entry),
        });
      }
    }
  } catch (error) {
    if (codeOf(error) !== "ENOENT") {
      return {
        ok: false,
        error: `cannot read ${folder.value}: ${error instanceof Error ? error.message : String(error)}`,
      };
    }
  }
  const legacyPath = join(dirname(folder.value), "host.sock");
  const legacyIsSocket = await lstat(legacyPath).then(
    (status) => status.isSocket(),
    () => false,
  );
  if (legacyIsSocket) {
    candidates.push({ browser: "chrome", pid: null, path: legacyPath });
  }

  const probed = await Promise.all(
    candidates.map(async (candidate) => ({
      candidate,
      status: await probeSocket(candidate.path),
    })),
  );
  await Promise.all(
    probed
      .filter(
        ({ status, candidate }) =>
          status === "refused" && candidate.pid !== null,
      )
      .map(({ candidate }) => pruneIfSocket(candidate.path)),
  );
  return {
    ok: true,
    value: probed
      .filter(({ status }) => status === "alive")
      .map(({ candidate }) => candidate),
  };
};
