import assert from "node:assert/strict";
import { describe, it } from "node:test";

import type { ExecResult } from "../../../src/command/applescript.ts";
import { parseEdn } from "../../../src/command/edn.ts";
import {
  announcement,
  delivered,
  extractNamedGroup,
  githubRef,
  groupItems,
  groupUrls,
  interpretTabGroupResponse,
  needsSet,
  normalize,
  notification,
  ordered,
  page,
  plan,
  problems,
  prRepos,
  type QueueItem,
  report,
  stackInfo,
  withStacks,
} from "../../../src/command/review-queue-core.ts";
import {
  DEFAULT_ANNOUNCE_SOUND,
  DEFAULT_CHUNK_MODE,
  DEFAULT_CHUNK_SIZE,
  DEFAULT_GROUP,
  DEFAULT_SOUND,
  reconcile,
  type ReviewQueueEnv,
  runReviewQueue,
  sendAnnouncement,
  sendNotification,
} from "../../../src/command/review-queue.ts";

const item = (
  url: string,
  kind: string,
  topic = "t",
  more: Readonly<Record<string, unknown>> = {},
): QueueItem => ({ url, kind, topic, ...more });

const pr1 = "https://github.com/o/r/pull/1";
const pr2 = "https://github.com/o/r/pull/2";
const pr3 = "https://github.com/o/r/pull/3";
const issue3 = "https://github.com/o/r/issues/3";
const draft = "https://github.com/o/r/issues/new";

const APPLY_OK: ExecResult = {
  exit: 0,
  stdout: JSON.stringify({
    protocol: 2,
    ok: true,
    command: "apply",
    dryRun: false,
    applied: [{ index: 0, kind: "group", id: 20, detail: "updated group" }],
    unchanged: [],
    skipped: [],
    failed: [],
    loading: 0,
  }),
  stderr: "",
};

const failedJson = (code: string, message: string): string =>
  JSON.stringify({ protocol: 2, ok: false, error: { code, message } });

const EMPTY_QUERY: ExecResult = {
  exit: 0,
  stdout: JSON.stringify({
    protocol: 2,
    ok: true,
    command: "query",
    capturedAt: 1_700_000_000_000,
    extension: "0.2.0",
    browser: { name: "Google Chrome", version: "142.0.7444.176" },
    windows: [],
  }),
  stderr: "",
};

const holding = (urls: readonly string[], groupId = 20): ExecResult => ({
  exit: 0,
  stdout: JSON.stringify({
    protocol: 2,
    ok: true,
    command: "query",
    capturedAt: 1_700_000_000_000,
    extension: "0.2.0",
    browser: { name: "Google Chrome", version: "142.0.7444.176" },
    windows: [
      {
        kind: "window",
        id: 7,
        items: [
          {
            kind: "group",
            id: groupId,
            title: "Review",
            tabs: urls.map((url, idx) => ({
              kind: "tab",
              id: 100 + idx,
              url,
              title: "t",
            })),
          },
        ],
      },
    ],
  }),
  stderr: "",
});

describe("review-queue core: ordering, chunking and stacks", () => {
  it("orders blocking decisions, reports, merges, then the rest, with deferred last", () => {
    const sorted = ordered([
      item("d", "decision", "t", { deferred: true }),
      item("v", "review", "t"),
      item("m", "merge", "t"),
      item("r", "report", "t"),
      item("x", "decision", "t"),
    ]);
    assert.deepEqual(
      sorted.map((it) => it.url),
      ["x", "r", "m", "v", "d"],
    );
  });

  it("splits big topics evenly and combines one-item topics into mixed chunks", () => {
    const big = plan(
      5,
      Array.from({ length: 7 }, (_, i) =>
        item(`https://a.example/${i}`, "review", "t"),
      ),
    );
    assert.deepEqual(
      big.chunks.map((c) => c.items.length),
      [4, 3],
    );

    const mixed = plan(5, [
      item("https://a.example/x", "review", "x"),
      item("https://a.example/a1", "review", "a"),
      item("https://a.example/y", "review", "y"),
      item("https://a.example/a2", "review", "a"),
      item("https://a.example/z", "review", "z"),
    ]);
    assert.deepEqual(
      mixed.chunks.map((c) => ({
        chunk: c.chunk,
        topic: c.topic,
        urls: c.items.map((it) => it.url),
      })),
      [
        {
          chunk: 1,
          topic: "a",
          urls: ["https://a.example/a1", "https://a.example/a2"],
        },
        {
          chunk: 2,
          topic: "mixed",
          urls: [
            "https://a.example/x",
            "https://a.example/y",
            "https://a.example/z",
          ],
        },
      ],
    );
  });

  it("separates finished items (done, MERGED, CLOSED)", () => {
    const planned = plan(5, [
      item("https://a.example/1", "merge", "t", { state: "MERGED" }),
      item("https://a.example/2", "review", "t", { state: "CLOSED" }),
      item("https://a.example/3", "draft", "t", { done: true }),
      item("https://a.example/4", "merge", "t", { state: "OPEN" }),
    ]);
    assert.deepEqual(
      planned.chunks.map((c) => c.items.map((it) => it.url)),
      [["https://a.example/4"]],
    );
    assert.deepEqual(
      planned.finished.map((it) => it.url),
      ["https://a.example/1", "https://a.example/2", "https://a.example/3"],
    );
  });

  it("validates item schema and web URLs", () => {
    assert.deepEqual(
      problems(
        normalize([
          { url: "https://example.com/", kind: "nope", topic: "t" },
          { kind: "review" },
          { url: "file:///tmp/x.html", kind: "report", topic: "t" },
          { url: "https://github.com/o/r/pull/1 ", kind: "merge", topic: "t" },
        ]),
      ),
      [
        "item 1: :kind must be one of decision, draft, merge, report, review",
        "item 2: :url is missing",
        "item 2: :topic is missing",
        "item 3: :url must be an http or https URL with no space",
        "item 4: :url must be an http or https URL with no space",
      ],
    );
  });

  it("extracts GitHub refs, pages, repos and stacks, and pulls in missing stack members", () => {
    assert.deepEqual(githubRef(`${pr1}/files`), { type: "pr", url: pr1 });
    assert.deepEqual(githubRef(`${issue3}#issuecomment-1`), {
      type: "issue",
      url: issue3,
    });
    assert.equal(githubRef(draft), null);
    assert.equal(page("https://example.com/a/?x=1#h"), "https://example.com/a");
    assert.deepEqual(
      prRepos([item(`${pr1}/files`, "merge"), item(issue3, "report")]),
      ["github.com/o/r"],
    );

    const openPrs = [
      { url: pr3, base: "b2", head: "b3" },
      { url: pr1, base: "main", head: "b1" },
      { url: pr2, base: "b1", head: "b2" },
      { url: "https://github.com/o/r/pull/9", base: "main", head: "b9" },
    ];
    const info = stackInfo(openPrs);
    assert.equal(info.size, 3);
    assert.deepEqual(info.get(pr1), { "stack-id": pr1, stack: 1 });
    assert.deepEqual(info.get(pr2), { "stack-id": pr1, stack: 2 });
    assert.deepEqual(info.get(pr3), { "stack-id": pr1, stack: 3 });

    const enriched = withStacks(
      [item(`${pr2}/files`, "merge", "topic-a")],
      openPrs,
    );
    const orderedUrls = ordered(enriched).map((it) => it.url);
    assert.deepEqual(orderedUrls, [pr1, `${pr2}/files`, pr3]);
  });
});

describe("review-queue group, notifications and responses", () => {
  it("computes group items, overview URLs, needsSet, announcements, notifications and delivery", () => {
    const p = plan(5, [
      item(`${pr1}/files`, "merge", "a"),
      item(`${pr2}/commits`, "merge", "a"),
      item(`${issue3}#issuecomment-1`, "report", "b"),
      item("https://github.com/o/r/issues/30", "report", "b"),
    ]);
    assert.deepEqual(groupUrls(groupItems(p, "current-only")), [
      issue3,
      "https://github.com/o/r/issues/30",
    ]);
    assert.deepEqual(groupUrls(groupItems(p, "all-open")), [
      issue3,
      "https://github.com/o/r/issues/30",
      pr1,
      pr2,
    ]);

    assert.equal(needsSet([pr1, pr2], [pr1, pr2]), false);
    assert.equal(needsSet(null, []), false);
    assert.equal(needsSet([], []), false);
    assert.equal(needsSet(null, [pr1]), true);
    assert.equal(needsSet([pr1], []), true);
    assert.equal(needsSet([pr2, pr1], [pr1, pr2]), true);

    assert.deepEqual(
      notification([item(pr1, "merge"), item(issue3, "report")]),
      {
        title: "Review ready",
        message: "2 to review: o/r#1",
        url: pr1,
        group: "review",
      },
    );
    assert.equal(notification([]), null);

    assert.deepEqual(announcement("Review", [pr1]), {
      title: "Review queue",
      message: "Loading 1 review item into the Review tab group",
      group: "review-start",
    });
    assert.deepEqual(announcement("Review", [pr1, pr2]), {
      title: "Review queue",
      message: "Loading 2 review items into the Review tab group",
      group: "review-start",
    });
    assert.equal(announcement("Review", []), null);

    const header = "GroupID\tTitle\tSubtitle\tMessage\tDelivered At";
    assert.equal(
      delivered("review", `${header}\nreview\tReview ready\t\tx\t2026`),
      true,
    );
    assert.equal(delivered("review", header), false);
  });

  it("extracts a named group from a protocol 2 query response", () => {
    assert.deepEqual(extractNamedGroup({ windows: [] }, "Review"), {
      groupId: null,
      pages: null,
    });
    assert.deepEqual(
      extractNamedGroup(
        {
          windows: [
            {
              kind: "window",
              id: 7,
              items: [
                {
                  kind: "group",
                  id: 20,
                  title: "Review",
                  tabs: [{ kind: "tab", id: 100, url: pr1 }],
                },
              ],
            },
          ],
        },
        "Review",
      ),
      { groupId: 20, pages: [pr1] },
    );
    assert.deepEqual(
      extractNamedGroup(
        {
          windows: [
            {
              kind: "window",
              id: 7,
              items: [
                { kind: "group", id: 20, title: "Review", tabs: [] },
                { kind: "group", id: 21, title: "Review", tabs: [] },
              ],
            },
          ],
        },
        "Review",
      ),
      { failure: '2 tab groups are titled "Review"' },
    );
  });

  it("interprets declarative-tab-groups responses and formats warnings", () => {
    const ok = interpretTabGroupResponse(APPLY_OK);
    assert.ok("tab-group" in ok);
    assert.deepEqual(report(ok), { warnings: [], exit: 0 });

    const notConnected = interpretTabGroupResponse({
      exit: 4,
      stdout: failedJson("not-connected", "no host listens"),
      stderr: "",
    });
    assert.ok("failure" in notConnected);
    assert.match(notConnected.failure, /not-connected: no host listens/);
    assert.equal(report(notConnected).exit, 1);

    const skippedReport = report({
      "tab-group": {
        skipped: [
          {
            index: 0,
            kind: "tab",
            id: 50,
            reason: "unsubmitted-form",
            message: `tab 50 (${draft}) holds an unsubmitted form`,
          },
        ],
      },
      notification: {
        title: "Review ready",
        message: "1 to review",
        group: "review",
        delivered: false,
      },
    });
    assert.deepEqual(skippedReport, {
      warnings: [
        "the Review ready notification wasn't delivered",
        `left open for its unsubmitted form: tab 50 (${draft}) holds an unsubmitted form`,
      ],
      exit: 0,
    });
  });
});

describe("review-queue edge: notify, announce, reconcile and runReviewQueue", () => {
  it("sends notifications via terminal-notifier or falls back to osascript", async () => {
    const calls: (readonly [string, readonly string[] | number])[] = [];
    const header = "GroupID\tTitle\tSubtitle\tMessage\tDelivered At";
    const envWithNotifier: ReviewQueueEnv = {
      runProcess: async (argv) => {
        calls.push(["run", argv]);
        if (argv[1] === "-list") {
          return {
            exit: 0,
            stdout: `${header}\nreview-start\tReview queue\t\tx\t2026`,
            stderr: "",
          };
        }
        return { exit: 0, stdout: "", stderr: "" };
      },
      spawnProcess: (argv) => calls.push(["spawn", argv]),
      which: async (name) => name === "terminal-notifier",
      sleepMs: async (ms) => {
        calls.push(["sleep", ms]);
      },
      runTabGroup: async () => APPLY_OK,
    };

    const note = announcement("Review", [pr1, pr2]);
    assert.ok(note !== null);
    assert.deepEqual(
      await sendAnnouncement(note, "/x/Slide.caf", envWithNotifier),
      { delivered: true },
    );
    assert.deepEqual(calls, [
      ["spawn", ["afplay", "/x/Slide.caf"]],
      [
        "run",
        [
          "terminal-notifier",
          "-title",
          "Review queue",
          "-message",
          "Loading 2 review items into the Review tab group",
          "-group",
          "review-start",
        ],
      ],
      ["run", ["terminal-notifier", "-list", "review-start"]],
      ["sleep", 1000],
    ]);

    const fallbackCalls: (readonly string[])[] = [];
    const fallbackOutcome = await sendNotification(
      {
        title: "Review ready",
        message: '1 to review: say "hi"',
        url: pr1,
        group: "review",
      },
      "/x/Handoff.caf",
      {
        runProcess: async (argv) => {
          fallbackCalls.push(argv);
          return { exit: 0, stdout: "", stderr: "" };
        },
        spawnProcess: () => {},
        which: async () => false,
      },
    );
    assert.deepEqual(fallbackOutcome, {});
    assert.deepEqual(fallbackCalls, [
      [
        "osascript",
        "-e",
        'display notification "1 to review: say \\"hi\\"" with title "Review ready"',
      ],
    ]);
  });

  it("skips apply when group already matches and reconciles end-to-end in EDN and JSON", async () => {
    const tabCalls: (readonly [readonly string[], string | undefined])[] = [];
    const unchanged = await reconcile(
      {
        group: DEFAULT_GROUP,
        announce: true,
        announceSound: DEFAULT_ANNOUNCE_SOUND,
        notify: true,
        sound: DEFAULT_SOUND,
      },
      [item(pr1, "merge")],
      {
        runProcess: async () => ({ exit: 0, stdout: "", stderr: "" }),
        spawnProcess: () => {},
        which: async () => false,
        sleepMs: async () => {},
        runTabGroup: async (args, stdinText) => {
          tabCalls.push([args, stdinText]);
          return holding([pr1]);
        },
      },
    );
    assert.deepEqual(unchanged, { unchanged: true });
    assert.deepEqual(tabCalls, [
      [
        [
          "query",
          "--where",
          '{"group":{"===":[{"var":"group.title"},"Review"]}}',
          "--caller",
          "review-queue",
          "--reason",
          "Read group Review",
          "--json",
        ],
        undefined,
      ],
    ]);

    const applyCalls: (readonly [readonly string[], string | undefined])[] = [];
    const ednResult = await runReviewQueue(
      {
        chunkSize: DEFAULT_CHUNK_SIZE,
        noFetch: true,
        chunkMode: DEFAULT_CHUNK_MODE,
        group: DEFAULT_GROUP,
        sound: DEFAULT_SOUND,
        announceSound: DEFAULT_ANNOUNCE_SOUND,
        announce: false,
        notify: false,
      },
      {
        runProcess: async () => ({ exit: 0, stdout: "", stderr: "" }),
        spawnProcess: () => {},
        which: async () => false,
        sleepMs: async () => {},
        readQueueText: async () =>
          `[{:url "${pr1}" :kind :merge :topic "kanban"}]`,
        runTabGroup: async (args, stdinText) => {
          applyCalls.push([args, stdinText]);
          return args[0] === "query" ? EMPTY_QUERY : APPLY_OK;
        },
      },
    );
    assert.equal(ednResult.status, 0);
    assert.equal(ednResult.stderr, "");
    const parsedOut = parseEdn(ednResult.stdout) as Record<string, unknown>;
    assert.ok(Array.isArray(parsedOut.chunks));
    assert.ok(parsedOut["tab-group"] !== undefined);
    assert.equal(applyCalls.length, 2);
    assert.deepEqual(applyCalls[1]?.[0], ["apply", "--from", "-", "--json"]);
    assert.deepEqual(JSON.parse(applyCalls[1]?.[1] ?? "{}"), {
      protocol: 2,
      command: "apply",
      meta: {
        caller: "review-queue",
        reason: "Reconcile Review (1 tab)",
      },
      waitForLoad: true,
      changes: [
        {
          kind: "group",
          to: {
            createWindow: true,
            title: "Review",
            tabs: [{ url: pr1 }],
          },
        },
      ],
    });
  });
});
