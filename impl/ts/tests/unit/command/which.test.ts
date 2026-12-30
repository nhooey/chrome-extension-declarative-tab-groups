import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

import {
  type ExecResult,
  parseXmlBundleId,
  type RunProcess,
} from "../../../src/command/applescript.ts";
import {
  APPS,
  type BrowserIo,
  listLines,
  markerLines,
  neverToUse,
  parseWindows,
  resolveApp,
  runWake,
  runWhich,
  STOPPED,
  wakeApp,
} from "../../../src/command/which.ts";

const makeIo = (overrides: Partial<BrowserIo> = {}): BrowserIo => ({
  platform: "darwin",
  home: "/Users/tester",
  runProcess: async () => null,
  readBundleId: async () => null,
  sleepSeconds: async () => {},
  clockSeconds: () => 0,
  ...overrides,
});

describe("which pure helpers", () => {
  it("parses AppleScript window output and handles missing fields", () => {
    const out =
      "42\tWork\tGitHub - Chrome\thttps://github.com/a\thttps://example.com/\n\n7\t\tBlank\n";
    assert.deepEqual(parseWindows(out), [
      {
        id: "42",
        givenName: "Work",
        title: "GitHub - Chrome",
        urls: ["https://github.com/a", "https://example.com/"],
      },
      { id: "7", givenName: "", title: "Blank", urls: [] },
    ]);
  });

  it("formats listLines with and without URLs and finds markerLines", () => {
    const found = [
      {
        app: "Google Chrome",
        windows: [
          {
            id: "10",
            givenName: "Dev",
            title: "PR",
            urls: ["https://github.com/o/r/pull/1#marker-abc"],
          },
        ],
      },
      {
        app: "Brave Browser",
        windows: [
          {
            id: "20",
            givenName: "",
            title: "Docs",
            urls: ["https://example.com/"],
          },
        ],
      },
    ];
    assert.deepEqual(listLines(found, false), [
      "Google Chrome\t10\tDev\tPR",
      "Brave Browser\t20\t\tDocs",
    ]);
    assert.deepEqual(listLines(found, true), [
      "Google Chrome\t10\tDev\tPR",
      "\thttps://github.com/o/r/pull/1#marker-abc",
      "Brave Browser\t20\t\tDocs",
      "\thttps://example.com/",
    ]);
    assert.deepEqual(markerLines(found, "marker-abc"), [
      "Google Chrome\t10\tDev\tPR",
    ]);
    assert.deepEqual(markerLines(found, "absent"), []);
  });

  it("extracts CFBundleIdentifier from XML Info.plist", () => {
    const xml = readFileSync(
      new URL("../../fixtures/command/Info.plist", import.meta.url),
      "utf8",
    );
    assert.equal(parseXmlBundleId(xml), "com.google.Chrome");
    assert.equal(parseXmlBundleId("<dict></dict>"), null);
  });
});

describe("resolveApp and neverToUse", () => {
  it("resolves a direct path and tilde path", async () => {
    const io = makeIo({
      readBundleId: async (path) =>
        path === "/Applications/Google Chrome.app" ||
        path === "/Users/tester/Apps/Brave Browser.app"
          ? path.includes("Brave")
            ? "com.brave.Browser"
            : "com.google.Chrome"
          : null,
    });
    assert.deepEqual(await resolveApp("/Applications/Google Chrome.app", io), {
      ok: true,
      app: {
        name: "Google Chrome",
        bundleId: "com.google.Chrome",
        path: "/Applications/Google Chrome.app",
      },
    });
    assert.deepEqual(await resolveApp("~/Apps/Brave Browser.app", io), {
      ok: true,
      app: {
        name: "Brave Browser",
        bundleId: "com.brave.Browser",
        path: "/Users/tester/Apps/Brave Browser.app",
      },
    });
  });

  it("resolves via Spotlight and rejects missing, ambiguous, or unsupported apps", async () => {
    const runSpotlight =
      (stdout: string, exit = 0): RunProcess =>
      async () => ({ exit, stdout, stderr: "" });
    const chromePlist = async () => "com.google.Chrome";

    assert.deepEqual(
      await resolveApp(
        "Google Chrome.app",
        makeIo({
          runProcess: runSpotlight("/Applications/Google Chrome.app\n"),
          readBundleId: chromePlist,
        }),
      ),
      {
        ok: true,
        app: {
          name: "Google Chrome",
          bundleId: "com.google.Chrome",
          path: "/Applications/Google Chrome.app",
        },
      },
    );

    const none = await resolveApp(
      "Google Chrome",
      makeIo({ runProcess: runSpotlight("") }),
    );
    assert.equal(none.ok, false);
    assert.match(none.ok ? "" : none.reason, /no app named Google Chrome\.app/);

    const two = await resolveApp(
      "Google Chrome",
      makeIo({
        runProcess: runSpotlight(
          "/Applications/Google Chrome.app\n/Users/tester/Applications/Google Chrome.app\n",
        ),
      }),
    );
    assert.equal(two.ok, false);
    assert.match(two.ok ? "" : two.reason, /2 apps named Google Chrome\.app/);

    const unsupported = await resolveApp(
      "/Applications/Safari.app",
      makeIo({ readBundleId: async () => "com.apple.Safari" }),
    );
    assert.equal(unsupported.ok, false);
    assert.match(
      unsupported.ok ? "" : unsupported.reason,
      new RegExp(APPS[0] ?? "Google Chrome"),
    );
  });

  it("matches --never-use by name, bundle id, path, or bundle id at path", async () => {
    const chrome = {
      name: "Google Chrome",
      bundleId: "com.google.Chrome",
      path: "/Applications/Google Chrome.app",
    };
    const readBundleId = async (path: string) =>
      path === "/Custom/MyChrome.app" ? "com.google.Chrome" : null;

    assert.equal(
      await neverToUse(chrome, ["google chrome.app"], readBundleId, "/Users/t"),
      "google chrome.app",
    );
    assert.equal(
      await neverToUse(chrome, ["COM.GOOGLE.CHROME"], readBundleId, "/Users/t"),
      "COM.GOOGLE.CHROME",
    );
    assert.equal(
      await neverToUse(
        chrome,
        ["/Custom/MyChrome.app"],
        readBundleId,
        "/Users/t",
      ),
      "/Custom/MyChrome.app",
    );
    assert.equal(
      await neverToUse(chrome, ["Brave Browser"], readBundleId, "/Users/t"),
      null,
    );
  });
});

describe("runWhich and runWake", () => {
  it("refuses non-macOS with exit 2", async () => {
    const whichRes = await runWhich(
      { mode: "list", urls: false },
      makeIo({ platform: "linux" }),
    );
    assert.equal(whichRes.status, 2);
    const wakeRes = await runWake(
      { app: "Google Chrome", mode: "window", settle: 0, neverUse: [] },
      makeIo({ platform: "linux" }),
    );
    assert.equal(wakeRes.status, 2);
  });

  it("runs marker search and list against running browsers", async () => {
    const runProcess: RunProcess = async (argv) => {
      const script = argv[2] ?? "";
      if (script === 'application "Google Chrome" is running') {
        return { exit: 0, stdout: "true\n", stderr: "" };
      }
      if (script.includes('tell application "Google Chrome"')) {
        return {
          exit: 0,
          stdout: "55\tMain\tTab\thttps://example.com/#tok-1\n",
          stderr: "",
        };
      }
      return { exit: 0, stdout: "false\n", stderr: "" };
    };
    const hit = await runWhich(
      { mode: "marker", marker: "tok-1" },
      makeIo({ runProcess }),
    );
    assert.equal(hit.status, 0);
    assert.equal(hit.stdout, "Google Chrome\t55\tMain\tTab\n");

    const miss = await runWhich(
      { mode: "marker", marker: "tok-2" },
      makeIo({ runProcess }),
    );
    assert.equal(miss.status, 1);
    assert.equal(miss.stdout, "");
  });

  it("wakes an app (already-open, opened, launched) and refuses --never-use", async () => {
    const chrome = {
      name: "Google Chrome",
      bundleId: "com.google.Chrome",
      path: "/Applications/Google Chrome.app",
    };

    // already-open: no sleep
    const sleeps: number[] = [];
    const alreadyOpen = await wakeApp(chrome, "window", 15, {
      runProcess: async (argv): Promise<ExecResult> => {
        const script = argv[2] ?? "";
        if (script.endsWith("is running")) {
          return { exit: 0, stdout: "true\n", stderr: "" };
        }
        if (script.includes("count windows")) {
          return { exit: 0, stdout: "2\n", stderr: "" };
        }
        return { exit: 0, stdout: "99\n", stderr: "" };
      },
      sleepSeconds: async (s) => {
        sleeps.push(s);
      },
      clockSeconds: () => 0,
    });
    assert.deepEqual(alreadyOpen, {
      status: 0,
      line: "Google Chrome\t99\talready-open",
    });
    assert.deepEqual(sleeps, []);

    // opened (0 windows -> make new window -> sleep settle)
    const openedSleeps: number[] = [];
    const opened = await wakeApp(chrome, "window", 3, {
      runProcess: async (argv): Promise<ExecResult> => {
        const script = argv[2] ?? "";
        if (script.endsWith("is running")) {
          return { exit: 0, stdout: "true\n", stderr: "" };
        }
        if (script.includes("count windows")) {
          return { exit: 0, stdout: "0\n", stderr: "" };
        }
        return { exit: 0, stdout: "101\n", stderr: "" };
      },
      sleepSeconds: async (s) => {
        openedSleeps.push(s);
      },
      clockSeconds: () => 0,
    });
    assert.deepEqual(opened, {
      status: 0,
      line: "Google Chrome\t101\topened",
    });
    assert.deepEqual(openedSleeps, [3]);

    // launched under --mode launch
    let pollCount = 0;
    const launchedCalls: (readonly string[])[] = [];
    const launchedSleeps: number[] = [];
    const launched = await wakeApp(chrome, "launch", 2, {
      runProcess: async (argv): Promise<ExecResult> => {
        launchedCalls.push(argv);
        if (argv[0] === "open") {
          return { exit: 0, stdout: "", stderr: "" };
        }
        const script = argv[2] ?? "";
        if (script.endsWith("is running")) {
          return { exit: 0, stdout: "false\n", stderr: "" };
        }
        if (script.includes("count windows")) {
          pollCount += 1;
          return {
            exit: 0,
            stdout: pollCount === 1 ? `${STOPPED}\n` : "1\n",
            stderr: "",
          };
        }
        return { exit: 0, stdout: "202\n", stderr: "" };
      },
      sleepSeconds: async (s) => {
        launchedSleeps.push(s);
      },
      clockSeconds: () => 0,
    });
    assert.deepEqual(launched, {
      status: 0,
      line: "Google Chrome\t202\tlaunched",
    });
    assert.deepEqual(launchedSleeps, [0.5, 2]);
    assert.deepEqual(launchedCalls[1], [
      "open",
      "-g",
      "/Applications/Google Chrome.app",
    ]);

    // --never-use refuses with exit 2 before running osascript
    let ranOsascript = false;
    const refused = await runWake(
      {
        app: "/Applications/Google Chrome.app",
        mode: "window",
        settle: 0,
        neverUse: ["Google Chrome"],
      },
      makeIo({
        readBundleId: async () => "com.google.Chrome",
        runProcess: async () => {
          ranOsascript = true;
          return { exit: 0, stdout: "", stderr: "" };
        },
      }),
    );
    assert.equal(refused.status, 2);
    assert.equal(ranOsascript, false);
    assert.match(refused.stderr, /refusing to wake Google Chrome/);

    // --mode off exits 1 immediately
    const off = await runWake(
      { app: "Google Chrome", mode: "off", settle: 0, neverUse: [] },
      makeIo(),
    );
    assert.equal(off.status, 1);
    assert.match(off.stderr, /wake is off/);
  });
});
